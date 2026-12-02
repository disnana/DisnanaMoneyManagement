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
TAB_ORDER = ("transactions", "analytics", "accounts", "home")
TAB_COUNTERS = {
    "frames": r"^Total frames rendered:\s*(\d+)",
    "janky_frames": r"^Janky frames:\s*(\d+)",
    "p50_ms": r"^50th percentile:\s*(\d+)ms\s*$",
    "p95_ms": r"^95th percentile:\s*(\d+)ms\s*$",
}
COUNTERS = {
    "total_time_ms": r"^TotalTime:\s*(\d+)\s*$",
    "wait_time_ms": r"^WaitTime:\s*(\d+)\s*$",
    "pss_kib": r"^[ \t]*TOTAL(?: PSS:[ \t]*|:[ \t]*)(\d+)(?=[ \t]+TOTAL SWAP PSS:|[ \t]*$|[ \t]+TOTAL RSS:)",
    "rss_kib": r"\bTOTAL RSS:\s*(\d+)",
    "frames": r"^Total frames rendered:\s*(\d+)",
    "janky_frames": r"^Janky frames:\s*(\d+)",
}


def measured(pattern, source):
    match = re.search(pattern, source, re.MULTILINE)
    return int(match[1]) if match else None


def idle_cpu_percent(top, pids):
    """Use only the second top frame, which covers the explicit one-second interval."""
    lines = top.splitlines()
    headers = []
    for index, line in enumerate(lines):
        # API 29 toybox replaces the spaces around the sorted column with brackets.
        columns = re.split(r"[\s\[\]]+", line.strip().upper())
        if columns[:1] != ["PID"]:
            continue
        cpu = next((offset for offset, column in enumerate(columns) if column in ("%CPU", "CPU%")), None)
        if cpu is not None:
            headers.append((index, cpu))
    if len(headers) < 2:
        return None
    index, cpu = headers[-1]
    readings = {}
    for line in lines[index + 1:]:
        fields = line.split()
        if len(fields) > cpu and fields[0] in pids:
            try:
                readings[fields[0]] = float(fields[cpu].removesuffix("%"))
            except ValueError:
                return None
    return sum(readings.values()) if readings.keys() == set(pids) else None


def full_component(component):
    package, activity = COMPONENT.fullmatch(component).groups()
    return f"{package}/{package + activity if activity.startswith('.') else activity}"


def tab_coordinates(value):
    fields = value.split(":")
    if len(fields) != len(TAB_ORDER) or any(re.fullmatch(r"[0-9]{1,5},[0-9]{1,5}", field) is None for field in fields):
        raise argparse.ArgumentTypeError("Use four x,y pairs in transactions:analytics:accounts:home order")
    points = {tab: tuple(map(int, field.split(","))) for tab, field in zip(TAB_ORDER, fields)}
    if len(set(points.values())) != len(TAB_ORDER):
        raise argparse.ArgumentTypeError("Each tab requires a distinct tap position")
    return points


def activity_window(stats, component):
    target = full_component(component)
    windows = re.split(r"^Window:\s*(\S+)\s*$", stats, flags=re.MULTILINE)
    matches = [body for name, body in zip(windows[1::2], windows[2::2])
               if COMPONENT.fullmatch(name) and full_component(name) == target]
    return matches[0] if len(matches) == 1 else ""


def window_counters(source):
    counts = {key: measured(pattern, source) for key, pattern in TAB_COUNTERS.items()}
    if not source:
        status = "window_missing_or_ambiguous"
    elif counts["frames"] is None or counts["janky_frames"] is None or counts["janky_frames"] > counts["frames"]:
        status = "invalid_counters"
    else:
        status = "ok" if counts["frames"] else "no_frames"
    if status != "ok":
        counts["p50_ms"] = counts["p95_ms"] = None
    return status, counts


def frame_breakdown(source):
    stages = ("IntendedVsync", "HandleInputStart", "PerformTraversalsStart", "DrawStart", "SyncQueued", "FrameCompleted")
    fields = ("sampled_frames", "slow_frame_total_ms", "slow_frame_before_input_ms",
              "slow_frame_input_to_traversal_ms", "slow_frame_traversal_to_draw_ms",
              "slow_frame_draw_to_sync_ms", "slow_frame_after_sync_ms")
    indexes = None
    sampled = []
    for line in source.splitlines():
        columns = line.strip().split(",")
        if columns[0] == "Flags":
            indexes = [columns.index(stage) for stage in stages] if all(stage in columns for stage in stages) else None
            continue
        if line.strip() == "---PROFILEDATA---":
            indexes = None
        if indexes is None or columns[0] != "0" or len(columns) <= max(indexes):
            continue
        try:
            times = [int(columns[index]) for index in indexes]
        except ValueError:
            continue
        if times[0] > 0 and times == sorted(times) and 0 < times[-1] - times[0] < 10_000_000_000:
            sampled.append(times)
    if not sampled:
        return dict.fromkeys(fields)
    worst = max(sampled, key=lambda times: times[-1] - times[0])
    intervals = [(end - start) / 1_000_000 for start, end in zip(worst, worst[1:])]
    return dict(zip(fields, (len(sampled), sum(intervals), *intervals), strict=True))


def capture_tabs(android, output, stem, variant, pair, slot, package, component, coordinates, settle, pids, visits):
    previous = "home"
    for visit in range(1, visits + 1):
        for tab, (x, y) in coordinates.items():
            android.shell("dumpsys", "gfxinfo", package, "reset")
            android.shell("input", "tap", str(x), str(y))
            time.sleep(settle)
            stats = android.shell("dumpsys", "gfxinfo", package, "framestats")
            capture = f"{stem}-tabs-{visit:02}-{previous}-to-{tab}"
            output.joinpath(capture + "-framestats.txt").write_text(stats, encoding="utf-8")
            source = activity_window(stats, component)
            status, counts = window_counters(source)
            breakdown = frame_breakdown(source)
            if android.pids(package) != pids:
                status = "process_changed"
            yield {"variant": variant, "pair": pair, "slot": slot, "visit": visit, "from_tab": previous,
                   "to_tab": tab, "status": status, **counts, **breakdown, "capture": capture}
            if status == "process_changed":
                return
            previous = tab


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

    def set_adbd_root(self, enabled):
        """Wait for adbd to reconnect and confirm the requested UID."""
        command, expected = ("root", "0") if enabled else ("unroot", "2000")
        deadline = time.monotonic() + 30
        last_error = None
        while time.monotonic() < deadline:
            try:
                self.run("wait-for-device", timeout=5)
                if self.shell("id", "-u", timeout=5).strip() == expected:
                    return
                self.run(command, timeout=5)
            except (RuntimeError, subprocess.TimeoutExpired) as error:
                # The transport may close while adbd processes the restart request.
                last_error = error
            time.sleep(0.25)
        raise RuntimeError(f"ADB did not reconnect as UID {expected} after {command}") from last_error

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
    cpu = android.shell("top", "-b", "-n", "2", "-d", "1", "-p", ",".join(active), optional=True) if active else ""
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
    parser.add_argument("--expo-tabs", type=tab_coordinates, help="Optional x,y positions, transactions:analytics:accounts:home")
    parser.add_argument("--native-tabs", type=tab_coordinates, help="Optional x,y positions, transactions:analytics:accounts:home")
    parser.add_argument("--tab-visits", type=int, default=2, help="Number of tab circuits after each launch pair")
    args = parser.parse_args()
    matches = [COMPONENT.fullmatch(component) for component in (args.expo, args.native)]
    if any(match is None for match in matches) or not 1 <= args.pairs <= 50 or not 0.25 <= args.settle <= 30:
        parser.error("Use PACKAGE/ACTIVITY components, 1–50 pairs and a 0.25–30 second settle")
    expo_package, native_package = (match[1] for match in matches)
    content = {"expo": args.expo_content, "native": args.native_content}
    tabs = {"expo": args.expo_tabs, "native": args.native_tabs}
    if any(tabs.values()) and (not all(tabs.values()) or not all(content.values())):
        parser.error("Tab measurement needs coordinates and the content activity for both apps")
    if not 2 <= args.tab_visits <= 5:
        parser.error("Use 2–5 tab visits to include both first visits and revisits")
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
    if all(tabs.values()):
        sizes = re.findall(r"^(?:Physical|Override) size:\s*(\d+)x(\d+)\s*$", manifest["display"]["size"], re.MULTILINE)
        if not sizes:
            parser.error("Cannot determine the input bounds from Android wm size")
        width, height = map(int, sizes[-1])
        if any(x >= width or y >= height for points in tabs.values() for x, y in points.values()):
            parser.error("Tab coordinates must be inside the current portrait display")
        manifest["tabs"] = {"order": TAB_ORDER, "visits": args.tab_visits, "coordinates": tabs}
    args.output.mkdir(parents=True, exist_ok=False)
    args.output.joinpath("manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    for _, package, _ in apps.values():
        android.shell("am", "force-stop", package)

    rows = []
    tab_rows = []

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
                resumed = capture(android, args.output, stem + "-same-process", variant, pair, slot, "same_process",
                                  component, package, args.settle, prior, tuple(cold["observed_pids"].split()),
                                  content_component=content[variant])
                record(resumed)
                if tabs[variant] and cold["status"] == resumed["status"] == "ok":
                    for row in capture_tabs(android, args.output, stem, variant, pair, slot, package, content[variant],
                                            tabs[variant], args.settle, prior, args.tab_visits):
                        with args.output.joinpath("tabs.csv").open("a", encoding="utf-8", newline="") as file:
                            writer = csv.DictWriter(file, fieldnames=row.keys())
                            if not tab_rows:
                                writer.writeheader()
                            writer.writerow(row)
                        tab_rows.append(row)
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
