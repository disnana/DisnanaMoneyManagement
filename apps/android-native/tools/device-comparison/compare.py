"""Capture ADB timings for two installed Android apps using an operator-verified synthetic fixture."""

import argparse
import csv
from datetime import datetime, timezone
from hashlib import sha256
import json
from pathlib import Path
import re
import shlex
from statistics import median
import subprocess
import time
from uuid import uuid4


COMPONENT = re.compile(r"([a-zA-Z][a-zA-Z0-9_.]*)/([a-zA-Z_.][a-zA-Z0-9_.]*)")
DISPLAY_MARKER_TAG = "ManeLaunchBenchmark"
DISPLAY_LOG_TAGS = ("ActivityTaskManager", "ActivityManager")
DISPLAY_LOG_LINE = re.compile(r"\s*(\d+)\.(\d{3,6})\s+\d+\s+\d+\s+I\s+(\w+)\s*:\s*(.*)")
DISPLAY_MESSAGE = re.compile(r"Displayed (\S+?)(?: for user \d+)?: (\+\S+|0)(?:\s.*)?")
DISPLAY_DURATION = re.compile(r"\+(?:(\d+)d)?(?:(\d+)h)?(?:(\d+)m)?(?:(\d+)s)?(?:(\d+)ms)?")
DISPLAY_LOG_LIMIT = 1024
DISPLAY_READ_TIMEOUT = 5
DISPLAY_WINDOW_US = 60_000_000
COUNTERS = {
    "total_time_ms": r"^TotalTime:\s*(\d+)\s*$",
    "wait_time_ms": r"^WaitTime:\s*(\d+)\s*$",
    "pss_kib": r"^\s*TOTAL PSS:\s*(\d+)",
    "rss_kib": r"\bTOTAL RSS:\s*(\d+)",
    "frames": r"^Total frames rendered:\s*(\d+)",
    "janky_frames": r"^Janky frames:\s*(\d+)",
}


def measured(pattern, source):
    match = re.search(pattern, source, re.MULTILINE)
    return int(match[1]) if match else None


def idle_cpu_percent(top, pids):
    """Use only the second top frame, which covers the explicit one-second interval."""
    headers = tuple(re.finditer(r"^\s*PID\s+%CPU\s+.*$", top, re.MULTILINE))
    if len(headers) < 2:
        return None
    readings = {}
    for line in top[headers[-1].end():].splitlines():
        fields = line.split(maxsplit=2)
        if len(fields) >= 2 and fields[0] in pids:
            try:
                readings[fields[0]] = float(fields[1].removesuffix("%"))
            except ValueError:
                return None
    return sum(readings.values()) if readings.keys() == set(pids) else None


def full_component(component):
    package, activity = COMPONENT.fullmatch(component).groups()
    return f"{package}/{package + activity if activity.startswith('.') else activity}"


def display_timing(log, marker, component):
    """Return only numbers and status from a matching Displayed event after this run's marker."""
    target = full_component(component)
    marked_at = None
    for line in log.splitlines():
        match = DISPLAY_LOG_LINE.fullmatch(line)
        if match is None:
            continue
        seconds, fraction, tag, message = match.groups()
        timestamp = int(seconds) * 1_000_000 + int(fraction.ljust(6, "0"))
        if tag == DISPLAY_MARKER_TAG and message == marker:
            marked_at = timestamp
            continue
        if marked_at is None or not 0 <= timestamp - marked_at <= DISPLAY_WINDOW_US or tag not in DISPLAY_LOG_TAGS:
            continue
        match = DISPLAY_MESSAGE.fullmatch(message)
        if match is None or not COMPONENT.fullmatch(match[1]) or full_component(match[1]) != target:
            continue
        if match[2] == "0":
            displayed = 0
        else:
            duration = DISPLAY_DURATION.fullmatch(match[2])
            if duration is None or not any(duration.groups()):
                continue
            displayed = sum(int(value or 0) * unit for value, unit in zip(
                duration.groups(), (86_400_000, 3_600_000, 60_000, 1000, 1),
            ))
        return "ok", (timestamp - marked_at) / 1000, displayed
    return ("marker_missing" if marked_at is None else "displayed_missing"), None, None


class Android:
    def __init__(self, adb, serial):
        self.base = [adb, "-s", serial]

    def run(self, *args, optional=False, timeout=60):
        result = subprocess.run(self.base + list(args), capture_output=True, text=True, timeout=timeout)
        if result.returncode and not optional:
            raise RuntimeError(f"ADB failed ({result.returncode}): {result.stderr.strip() or result.stdout.strip()}")
        return result.stdout

    def shell(self, *args, optional=False, timeout=60):
        return self.run("shell", shlex.join(args), optional=optional, timeout=timeout)

    def start(self, component, marker=None):
        command = ("am", "start", "-W", "-n", component)
        if marker is None:
            return self.shell(*command)
        mark = shlex.join(("log", "-p", "i", "-t", DISPLAY_MARKER_TAG, marker))
        return self.run("shell", mark + " >/dev/null 2>&1; " + shlex.join(command))

    def content_display(self, marker, component):
        package, activity = full_component(component).split("/")
        forms = [f"{package}/{activity}"]
        if activity.startswith(package + "."):
            forms.append(f"{package}/{activity[len(package):]}")
        targets = "|".join(re.escape(form) for form in forms)
        messages = f"^({marker}$|Displayed ({targets})( for user [0-9]+)?: )"
        try:
            log = self.shell("logcat", "-b", "main", "-b", "system", "-t", str(DISPLAY_LOG_LIMIT),
                             "-v", "threadtime", "-v", "monotonic", "-v", "usec", "-e", messages,
                             *[f"{tag}:I" for tag in (DISPLAY_MARKER_TAG, *DISPLAY_LOG_TAGS)], "*:S",
                             timeout=DISPLAY_READ_TIMEOUT)
        except subprocess.TimeoutExpired:
            return "logcat_timeout", None, None
        except RuntimeError:
            return "logcat_unavailable", None, None
        return display_timing(log, marker, component)

    def pids(self, package):
        text = self.shell("pidof", package, optional=True)
        return tuple(sorted(text.split()))

    def package_info(self, package):
        paths = [line.removeprefix("package:") for line in self.shell("pm", "path", package).splitlines()
                 if line.startswith("package:") and line.endswith(".apk")]
        if not paths:
            raise RuntimeError(f"No installed APKs for {package}")
        sizes = {}
        for path in paths:
            raw = self.shell("stat", "-c", "%s", path, optional=True).strip()
            sizes[Path(path).name] = int(raw) if raw.isdecimal() else None
        details = self.shell("dumpsys", "package", package)
        version = re.findall(r"^\s*(versionName|versionCode)=([^\n]+)", details, re.MULTILINE)
        return {
            "version": dict(version), "apk_bytes": sizes,
            "installed_apk_total_bytes": sum(sizes.values()) if all(size is not None for size in sizes.values()) else None,
        }


def capture(android, output, stem, variant, pair, slot, phase, component, package, settle, prior=(), cold_pids=(),
            content_component=None):
    marker = uuid4().hex if content_component else None
    startup = android.start(component, marker)
    output.joinpath(stem + "-start.txt").write_text(startup, encoding="utf-8")
    time.sleep(settle)
    active = android.pids(package)
    meminfo = android.shell("dumpsys", "meminfo", "-s", package, optional=True)
    render = android.shell("dumpsys", "gfxinfo", package, "framestats", optional=True)
    cpu = android.shell("top", "-b", "-n", "2", "-d", "1", "-p", ",".join(active),
                        "-o", "PID,%CPU,ARGS", optional=True) if active else ""
    output.joinpath(stem + "-meminfo.txt").write_text(meminfo, encoding="utf-8")
    output.joinpath(stem + "-framestats.txt").write_text(render, encoding="utf-8")
    output.joinpath(stem + "-idle-cpu.txt").write_text(cpu, encoding="utf-8")
    reported = re.search(r"^LaunchState:\s*(\S+)", startup, re.MULTILINE)
    status = "ok"
    if not active or not re.search(r"^Status:\s*ok\s*$", startup, re.MULTILINE):
        status = "launch_failed"
    elif phase == "same_process" and active != prior:
        status = "process_recreated" if prior else "background_process_missing"
    elif phase == "same_process" and prior != cold_pids:
        status = "process_recreated_before_relaunch"
    elif phase == "cold" and reported and reported[1] != "COLD":
        status = "non_cold_reported"
    sources = {
        "total_time_ms": startup, "wait_time_ms": startup, "pss_kib": meminfo, "rss_kib": meminfo,
        "frames": render, "janky_frames": render,
    }
    display_status, first_frame, os_displayed = (
        android.content_display(marker, content_component) if marker else ("not_requested", None, None)
    )
    return {
        "variant": variant, "pair": pair, "slot": slot, "phase": phase, "status": status,
        "reported_launch_state": reported[1] if reported else "", "start_pids": " ".join(prior),
        "observed_pids": " ".join(active), "capture": stem,
        "idle_cpu_percent": idle_cpu_percent(cpu, active),
        **{key: measured(pattern, sources[key]) for key, pattern in COUNTERS.items()},
        "content_display_status": display_status, "content_first_frame_ms": first_frame,
        "content_os_displayed_ms": os_displayed,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="Explicit ADB serial of the authorized synthetic test device")
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--expo", required=True, help="Installed Expo Android PACKAGE/ACTIVITY")
    parser.add_argument("--native", required=True, help="Installed native Android PACKAGE/ACTIVITY")
    parser.add_argument("--expo-content", help="Expo content PACKAGE/ACTIVITY for optional Displayed measurement")
    parser.add_argument("--native-content", help="Native content PACKAGE/ACTIVITY for optional Displayed measurement")
    parser.add_argument("--mode", choices=("release-comparison", "diagnostic"), required=True)
    parser.add_argument("--expo-build", required=True, help="Source revision and build variant")
    parser.add_argument("--native-build", required=True, help="Source revision and build variant")
    parser.add_argument("--fixture", required=True, type=Path)
    parser.add_argument("--verified-setup", required=True, help="Manual receipt: row count, monthly totals, home visual, device/build conditions")
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--pairs", type=int, default=6)
    parser.add_argument("--settle", type=float, default=2.0, help="Delay after each launch before memory/frame capture")
    args = parser.parse_args()
    matches = [COMPONENT.fullmatch(component) for component in (args.expo, args.native)]
    if any(match is None for match in matches) or not 1 <= args.pairs <= 50 or not 0.25 <= args.settle <= 30:
        parser.error("Use PACKAGE/ACTIVITY components, 1–50 pairs and a 0.25–30 second settle")
    expo_package, native_package = (match[1] for match in matches)
    content = {"expo": args.expo_content, "native": args.native_content}
    for variant, package in (("expo", expo_package), ("native", native_package)):
        component = content[variant]
        match = COMPONENT.fullmatch(component) if component else None
        if component is not None and (match is None or match[1] != package):
            parser.error(f"--{variant}-content must be a PACKAGE/ACTIVITY in its installed app package")
    if expo_package == native_package:
        parser.error("Two independently installed app packages are required")
    if args.mode == "release-comparison" and "host.exp.exponent" in (expo_package, native_package):
        parser.error("Expo Go is diagnostic only")
    data = args.fixture.read_bytes()
    parsed = json.loads(data)
    if parsed.get("format") != "dmm-finance-backup" or parsed.get("version") != 1:
        parser.error("Use a synthetic version 1 finance backup")
    if not args.verified_setup.strip():
        parser.error("Enter the manually verified setup as a short record")

    android = Android(args.adb, args.serial)
    if android.run("get-state").strip() != "device":
        raise RuntimeError("The selected ADB device is unavailable")
    apps = {"expo": (args.expo, expo_package, args.expo_build),
            "native": (args.native, native_package, args.native_build)}
    manifest = {
        "utc": datetime.now(timezone.utc).isoformat(),
        "verified_setup_from_operator": args.verified_setup,
        "mode": args.mode, "settle_seconds": args.settle, "pairs": args.pairs,
        "fixture": {"sha256": sha256(data).hexdigest(), "rows": len(parsed["state"]["transactions"])},
        "device": {key: android.shell("getprop", key).strip() for key in
                   ("ro.product.model", "ro.build.version.sdk", "ro.build.fingerprint", "ro.kernel.qemu")},
        "display": {key: android.shell("wm", key).strip() for key in ("size", "density")},
        "apps": {variant: {"component": component, "content_component": content[variant], "build": build,
                           **android.package_info(package)}
                 for variant, (component, package, build) in apps.items()},
    }
    args.output.mkdir(parents=True, exist_ok=False)
    args.output.joinpath("manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    for _, package, _ in apps.values():
        android.shell("am", "force-stop", package)

    rows = []

    def record(row):
        with args.output.joinpath("samples.csv").open("a", encoding="utf-8", newline="") as file:
            writer = csv.DictWriter(file, fieldnames=row.keys())
            if not rows:
                writer.writeheader()
            writer.writerow(row)
        rows.append(row)

    for pair in range(1, args.pairs + 1):
        order = ("expo", "native") if pair % 2 else ("native", "expo")
        for slot, variant in enumerate(order, 1):
            component, package, _ = apps[variant]
            stem = f"{pair:02}-{slot}-{variant}"
            android.shell("am", "force-stop", package)
            if android.pids(package):
                raise RuntimeError(f"{package} remains active after force-stop")
            try:
                cold = capture(android, args.output, stem + "-cold", variant, pair, slot, "cold",
                               component, package, args.settle, content_component=content[variant])
                record(cold)
                android.shell("input", "keyevent", "KEYCODE_HOME")
                time.sleep(0.5)
                prior = android.pids(package)
                android.shell("dumpsys", "gfxinfo", package, "reset", optional=True)
                record(capture(android, args.output, stem + "-same-process", variant, pair, slot, "same_process",
                                    component, package, args.settle, prior, tuple(cold["observed_pids"].split()),
                                    content_component=content[variant]))
            finally:
                android.shell("am", "force-stop", package)
    for variant in apps:
        valid = [row for row in rows if row["variant"] == variant and row["status"] == "ok"]
        for phase, state in sorted({(row["phase"], row["reported_launch_state"]) for row in valid}):
            sample = [row for row in valid if row["phase"] == phase and row["reported_launch_state"] == state]
            timings = [row["total_time_ms"] for row in sample if row["total_time_ms"] is not None]
            if timings:
                print(f"{variant} {phase} LaunchState={state or 'unreported'} TotalTime median={median(timings)} ms n={len(timings)}")
            frames = [row["content_first_frame_ms"] for row in sample if row["content_display_status"] == "ok"]
            if frames:
                print(f"{variant} {phase} LaunchState={state or 'unreported'} Content first frame median={median(frames):.3f} ms n={len(frames)}/{len(sample)}")


if __name__ == "__main__":
    main()
