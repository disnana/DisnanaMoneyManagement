"""Provision and measure two release builds on the workflow's disposable API 29 guest."""

import argparse
import csv
from hashlib import sha256
import json
from pathlib import Path
import re
import sqlite3
import struct
import subprocess
import sys
import time
import unicodedata
import xml.etree.ElementTree as ET

from compare import Android, TAB_ORDER


BASELINE = "f5aeeab7cd826ea83df28b011c8ef2b92d1c9834"
EXPO = "com.disnana.mane_chan/com.disnana.mane_chan.MainActivity"
NATIVE = "com.disnana.mane_chan.native/com.disnana.manechan.nativeapp.MainActivity"
NATIVE_CONTENT = "com.disnana.mane_chan.native/com.disnana.manechan.nativeapp.ManeContentActivity"
LABELS = ("取引", "分析", "口座", "ホーム")
TAB_IMAGES = ("transactions", "analytics", "accounts", "home")
TAB_PAGES = ("カレンダー表示", "支出内訳", "口座残高の合計", "現在の総資産")
BOUNDS = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")


def seed_equal_stores(android, folder, fixture):
    database = folder / "ExpoSQLiteStorage"
    with sqlite3.connect(database) as db:
        db.execute("CREATE TABLE storage (key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)")
        db.execute("INSERT INTO storage (key, value) VALUES (?, ?)",
                   ("kakeibo_finance_state_v3", json.dumps(fixture["state"], ensure_ascii=False)))
    expected = sha256(database.read_bytes()).hexdigest()
    staging = "/data/local/tmp/mane-synthetic-storage"
    android.run("root")
    android.run("wait-for-device", timeout=25)
    if android.shell("id", "-u").strip() != "0":
        raise RuntimeError("Disposable guest must support root for release-build fixture setup")
    try:
        android.run("push", str(database), staging)
        for name in (EXPO.split("/")[0], NATIVE.split("/")[0]):
            android.shell("am", "force-stop", name)
            app_folder = f"/data/user/0/{name}"
            folder_on_guest = f"{app_folder}/files/SQLite"
            target = f"{folder_on_guest}/ExpoSQLiteStorage"
            for existing in (f"{folder_on_guest}/dmm-finance.db", target):
                android.shell("test", "!", "-e", existing)
            owner = android.shell("stat", "-c", "%u:%g", app_folder).strip()
            if not re.fullmatch(r"\d+:\d+", owner):
                raise RuntimeError(f"Cannot identify the app sandbox owner for {name}")
            android.shell("mkdir", "-p", folder_on_guest)
            android.shell("cp", staging, target)
            android.shell("chown", owner, f"{app_folder}/files", folder_on_guest, target)
            android.shell("chmod", "700", f"{app_folder}/files", folder_on_guest)
            android.shell("chmod", "600", target)
            android.shell("restorecon", "-RF", f"{app_folder}/files")
            if android.shell("sha256sum", target).split()[0] != expected:
                raise RuntimeError(f"Fixture checksum mismatch in {name}")
    finally:
        android.shell("rm", "-f", staging)
        android.run("unroot")
        android.run("wait-for-device", timeout=25)
    if android.shell("id", "-u").strip() != "2000":
        raise RuntimeError("ADB must be back to the shell user for measurement")


def app_nodes(android, package):
    remote = "/data/local/tmp/mane-paired.xml"
    android.shell("rm", "-f", remote)
    android.shell("uiautomator", "dump", remote, timeout=12)
    root = ET.fromstring(android.run("exec-out", "cat", remote, timeout=5))
    return [node for node in root.iter("node") if node.get("package") == package]


def wait_for_label(android, package, label, scroll=False):
    for _ in range(5):
        try:
            nodes = app_nodes(android, package)
        except (ET.ParseError, RuntimeError, subprocess.TimeoutExpired):
            continue
        for node in nodes:
            if label not in (node.get("text"), node.get("content-desc")):
                continue
            bounds = BOUNDS.fullmatch(node.get("bounds", ""))
            if bounds:
                left, top, right, bottom = map(int, bounds.groups())
                if left < right and top < bottom:
                    return str((left + right) // 2), str((top + bottom) // 2)
        if scroll:
            android.shell("input", "swipe", "360", "1230", "360", "540", "320")
    raise RuntimeError(f"Could not see {label!r} in {package}")


def verify_tab_routes(android, package, points, screenshots=None):
    for point, expected, image in zip(points, TAB_PAGES, TAB_IMAGES, strict=True):
        android.shell("input", "tap", *point.split(","))
        wait_for_label(android, package, expected)
        if screenshots is not None:
            capture_screen(android, screenshots / f"{image}.png")


def capture_screen(android, output):
    png = subprocess.check_output(android.base + ["exec-out", "screencap", "-p"], timeout=10)
    if len(png) < 24 or png[:16] != b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR":
        raise RuntimeError("Expected PNG output from Android screencap")
    if struct.unpack(">II", png[16:24]) != (720, 1600):
        raise RuntimeError("Expected a 720×1600 PNG from the comparison emulator")
    output.write_bytes(png)


def open_settings(android, package):
    android.shell("input", "tap", *wait_for_label(android, package, "設定"))
    wait_for_label(android, package, "Googleアカウント")


def open_guide(android, package):
    android.shell("input", "tap", *wait_for_label(android, package, "使い方", scroll=True))
    wait_for_label(android, package, "取引を記録")


def capture_screens(android, launcher, points, folder, include_guide=True):
    package = launcher.split("/")[0]
    folder.mkdir(parents=True)
    android.shell("am", "force-stop", package)
    android.start(launcher)
    wait_for_label(android, package, "現在の総資産")
    verify_tab_routes(android, package, points.split(":"), folder)
    open_settings(android, package)
    capture_screen(android, folder / "settings.png")
    if not include_guide:
        return
    open_guide(android, package)
    capture_screen(android, folder / "guide.png")
    android.shell("input", "tap", *wait_for_label(android, package, "振動をオフ", scroll=True))
    preview_label = "画面を拡大：ホームの右上にある歯車を押す"
    preview = wait_for_label(android, package, preview_label)
    capture_screen(android, folder / "guide-vibration.png")
    android.shell("input", "tap", *preview)
    wait_for_label(android, package, "手順へ戻る")
    capture_screen(android, folder / "guide-preview.png")


def capture_large_text(android, folder):
    previous = android.shell("settings", "get", "system", "font_scale").strip()
    if previous != "null" and not re.fullmatch(r"\d+(?:\.\d+)?", previous):
        raise RuntimeError(f"Unexpected Android font scale: {previous!r}")
    try:
        android.shell("settings", "put", "system", "font_scale", "1.3")
        if android.shell("settings", "get", "system", "font_scale").strip() != "1.3":
            raise RuntimeError("Could not apply the same large-text setting to both apps")
        for launcher, variant in ((EXPO, "expo"), (NATIVE, "native")):
            package = launcher.split("/", 1)[0]
            target = folder / variant
            target.mkdir(parents=True)
            android.shell("am", "force-stop", package)
            android.start(launcher)
            wait_for_label(android, package, "現在の総資産")
            open_settings(android, package)
            capture_screen(android, target / "settings.png")
            open_guide(android, package)
            capture_screen(android, target / "guide.png")
    finally:
        if previous == "null":
            android.shell("settings", "delete", "system", "font_scale")
        else:
            android.shell("settings", "put", "system", "font_scale", previous)


def launch_and_check(android, launcher, totals):
    package = launcher.split("/")[0]
    result = android.start(launcher)
    if not re.search(r"^Status:\s*ok\s*$", result, re.MULTILINE):
        raise RuntimeError(f"Setup launch failed for {package}: {result}")
    last_labels = []
    last_error = ""
    for _ in range(8):
        try:
            nodes = app_nodes(android, package)
        except (ET.ParseError, RuntimeError, subprocess.TimeoutExpired) as error:
            last_error = str(error)
            time.sleep(0.25)
            continue
        last_labels = [value for node in nodes for value in (node.get("text", ""), node.get("content-desc", "")) if value]
        observed = [re.sub(r"[\s,¥円]", "", unicodedata.normalize("NFKC", value)).replace("−", "-") for value in last_labels]
        if all(any(re.search(rf"(?<!\d){number}(?!\d)", value) for value in observed) for number in totals):
            points = []
            for label in LABELS:
                bounds = [tuple(map(int, match.groups())) for node in nodes
                          if label in (node.get("text"), node.get("content-desc"))
                          and (match := BOUNDS.fullmatch(node.get("bounds", "")))]
                if not bounds:
                    break
                left, top, right, bottom = max(bounds, key=lambda box: box[3])
                points.append(f"{(left + right) // 2},{(top + bottom) // 2}")
            if len(set(points)) == len(TAB_ORDER):
                verify_tab_routes(android, package, points)
                print(f"Verified synthetic Home and all four tab targets in {package}", flush=True)
                return ":".join(points)
        time.sleep(0.25)
    raise RuntimeError(f"Could not verify fixture and tab targets in {package}: {last_labels[:50]} ({last_error})")


def set_night_mode(android, mode):
    expected = f"Night mode: {mode}"
    android.shell("cmd", "uimode", "night", mode)
    if android.shell("cmd", "uimode", "night").strip() == expected:
        return

    # On API 29, the default lock rejects the shell's request and the service also
    # ignores requests until user setup completes. This harness owns a disposable guest.
    android.run("root")
    try:
        android.run("wait-for-device", timeout=25)
        if android.shell("id", "-u").strip() != "0":
            raise RuntimeError("Disposable guest must support root to switch the Android 10 theme")
        setup = android.shell("settings", "--user", "current", "get", "secure", "user_setup_complete").strip()
        if setup != "1":
            android.shell("settings", "--user", "current", "put", "secure", "user_setup_complete", "1")
        for _ in range(12):
            android.shell("cmd", "uimode", "night", mode)
            actual = android.shell("cmd", "uimode", "night").strip()
            if actual == expected:
                break
            time.sleep(0.25)
        else:
            detail = android.shell("dumpsys", "uimode").strip()
            raise RuntimeError(f"Expected {expected}, got {actual!r} (initial user setup: {setup!r})\n{detail}")
    finally:
        android.run("unroot")
        android.run("wait-for-device", timeout=25)
    if android.shell("id", "-u").strip() != "2000":
        raise RuntimeError("ADB must be back to the shell user before capturing a screen")
    if android.shell("cmd", "uimode", "night").strip() != expected:
        raise RuntimeError(f"Android did not retain {expected} after reconnecting ADB")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--native-sha", required=True)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial) or not re.fullmatch(r"[0-9a-f]{40}", args.native_sha):
        parser.error("A disposable emulator serial and a full source commit are required")
    android = Android("adb", args.serial)
    expected = ("1", "29", "1")
    observed = (android.shell("getprop", "ro.kernel.qemu").strip(),
                android.shell("getprop", "ro.build.version.sdk").strip(),
                android.shell("settings", "get", "global", "airplane_mode_on").strip())
    if observed != expected:
        raise RuntimeError("Expected a disposable offline API 29 emulator")
    set_night_mode(android, "no")
    args.output.mkdir(parents=True, exist_ok=False)
    tools = Path(__file__).parent
    fixture = args.output / "fixture.json"
    year_month, day = android.shell("date", "+%Y-%m,%d").strip().split(",")
    generation = json.loads(subprocess.check_output([sys.executable, str(tools / "fixture.py"), str(fixture),
                                                    "--month", year_month, "--through-day", str(min(int(day), 28))], text=True))
    seed_equal_stores(android, args.output, json.loads(fixture.read_text()))
    totals = tuple(generation[key] for key in ("account_balance_all_dates", "income", "expense", "net"))
    expo_points = launch_and_check(android, EXPO, totals)
    native_points = launch_and_check(android, NATIVE, totals)
    evidence = args.output / "evidence"
    subprocess.run([sys.executable, str(tools / "compare.py"), "--serial", args.serial,
                    "--expo", EXPO, "--native", NATIVE, "--expo-content", EXPO, "--native-content", NATIVE_CONTENT,
                    "--mode", "release-comparison", "--expo-build", BASELINE + " release x86_64",
                    "--native-build", args.native_sha + " release x86_64", "--fixture", str(fixture),
                    "--verified-setup", "Verified both Home totals and tab targets on the same KVM API 29 guest",
                    "--output", str(evidence), "--pairs", "6", "--settle", "1", "--expo-tabs", expo_points,
                    "--native-tabs", native_points], check=True)
    (evidence / "measurement-complete").touch()
    for name in ("manifest.json", "samples.csv", "tabs.csv"):
        print(name, flush=True)
        print((evidence / name).read_text(), flush=True)
    with (evidence / "samples.csv").open(newline="") as file:
        missing_cpu = {}
        for row in csv.DictReader(file):
            if row["status"] == "ok" and not row["idle_cpu_percent"]:
                missing_cpu.setdefault(row["variant"], row["capture"])
    for variant, capture in missing_cpu.items():
        raw = (evidence / f"{capture}-idle-cpu.txt").read_text()
        print(f"CPU diagnostic for {variant}: {raw[:1600] or '(empty top output)'}", flush=True)
    screenshots = args.output / "screenshots"
    capture_screens(android, EXPO, expo_points, screenshots / "expo")
    capture_screens(android, NATIVE, native_points, screenshots / "native")
    try:
        set_night_mode(android, "yes")
        capture_screens(android, EXPO, expo_points, screenshots / "dark" / "expo", include_guide=False)
        capture_screens(android, NATIVE, native_points, screenshots / "dark" / "native", include_guide=False)
    finally:
        set_night_mode(android, "no")
    (screenshots / "builds.json").write_text(
        json.dumps({"expo": BASELINE, "native": args.native_sha}, indent=2) + "\n"
    )
    large_text = screenshots / "large-text"
    capture_large_text(android, large_text)
    (large_text / "font-scale.json").write_text(json.dumps({"font_scale": 1.3}) + "\n")


if __name__ == "__main__":
    main()
