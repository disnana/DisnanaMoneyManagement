"""Exercise the isolated Expo Rust APK with synthetic data on a disposable Android emulator."""

import argparse
from datetime import date, timedelta
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import sqlite3
import subprocess
from tempfile import TemporaryDirectory
import time
from uuid import uuid4
import xml.etree.ElementTree as ET

PACKAGE = "com.disnana.mane_chan.rustdev"
DATABASE = f"/data/user/0/{PACKAGE}/files/SQLite/dmm-finance.db"
DIAGNOSTICS = "パフォーマンス診断"
RUST_SWITCH = "取引検索にRustを使う"
FIRST = "QAQUERY Alpha"
SECOND = "QAQUERYALT Beta"
NO_RESULT = "条件に一致する取引はありません"
BOUNDS = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")
TIMING = re.compile(r"(索引作成・Rust|検索・Rust|検索・TypeScript)（(\d+)件）\s+(\d+\.\d+) ms")

SCHEMA = """
PRAGMA user_version = 1;
CREATE TABLE finance_snapshot (
  singleton INTEGER PRIMARY KEY CHECK (singleton = 1), data TEXT NOT NULL
);
CREATE TABLE finance_transactions (
  id TEXT PRIMARY KEY, date TEXT NOT NULL, ledger_id TEXT NOT NULL,
  account_id TEXT NOT NULL, destination_id TEXT, position REAL NOT NULL, data TEXT NOT NULL
);
CREATE INDEX finance_tx_date ON finance_transactions(date DESC, position);
CREATE INDEX finance_tx_ledger ON finance_transactions(ledger_id, date DESC, position);
CREATE INDEX finance_tx_source ON finance_transactions(account_id, date DESC, position);
CREATE INDEX finance_tx_destination ON finance_transactions(destination_id, date DESC, position);
"""


def run(*args, timeout=30):
    process = subprocess.run(args, check=False, capture_output=True, timeout=timeout)
    result = process.stdout.decode("utf-8", errors="replace").strip()
    if process.returncode:
        detail = process.stderr.decode("utf-8", errors="replace").strip()
        raise RuntimeError(f"{args[:4]} failed ({process.returncode}): {detail or result}")
    return result


def locate_aapt2():
    if executable := shutil.which("aapt2"):
        return executable
    home = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if home:
        matches = sorted((Path(home) / "build-tools").glob("*/aapt2"), reverse=True)
        if matches:
            return str(matches[0])
    raise RuntimeError("Set ANDROID_HOME or put Android build-tools/aapt2 on PATH.")


def prepare_fixture(path, day, count):
    def data(value):
        return json.dumps(value, ensure_ascii=False, separators=(",", ":"))

    account = {"id": "qa-wallet", "name": "合成テスト口座", "type": "cash", "initialBalance": 0,
               "ledgerId": "personal"}
    metadata = {
        "accounts": [account], "budgets": [], "recurringItems": [], "savingsGoals": [],
        "ledgers": [{"id": "personal", "name": "個人", "kind": "personal"}],
    }

    def entries():
        month_start = date.fromisoformat(day).replace(day=1)
        for i in range(count):
            entry_date = day if i < 2 else (month_start - timedelta(days=32 + i // 5)).isoformat()
            transaction = {
                "id": f"rust-qa-{i}", "title": [FIRST, SECOND][i] if i < 2 else f"合成取引 {i}",
                "date": entry_date, "type": "expense", "amount": i % 3000 + 1,
                "categoryId": "food", "accountId": account["id"], "ledgerId": "personal",
            }
            yield transaction["id"], entry_date, "personal", account["id"], None, i, data(transaction)

    with sqlite3.connect(path) as connection:
        connection.executescript(SCHEMA)
        connection.execute("INSERT INTO finance_snapshot VALUES (1, ?)", (data(metadata),))
        connection.executemany("INSERT INTO finance_transactions VALUES (?, ?, ?, ?, ?, ?, ?)", entries())
        assert connection.execute("SELECT COUNT(*) FROM finance_transactions").fetchone() == (count,)
        assert connection.execute("PRAGMA quick_check").fetchone() == ("ok",)


class Guest:
    def __init__(self, serial):
        self.serial = serial
        self.dump_path = f"/data/local/tmp/mane-rust-ui-{uuid4().hex}.xml"

    def adb(self, *args, **kwargs):
        return run("adb", "-s", self.serial, *args, **kwargs)

    def shell(self, *args, **kwargs):
        return self.adb("shell", shlex.join(tuple(map(str, args))), **kwargs)

    def preflight(self, apk):
        if self.shell("getprop", "ro.kernel.qemu") != "1":
            raise RuntimeError("This smoke test requires a disposable emulator.")
        if self.shell("pm", "list", "packages", PACKAGE):
            raise RuntimeError(f"{PACKAGE} is already installed. Use a fresh emulator.")
        badging = run(locate_aapt2(), "dump", "badging", str(apk))
        if not badging.startswith(f"package: name='{PACKAGE}' "):
            raise RuntimeError(f"The APK must be the isolated {PACKAGE} build.")

        self.shell("cmd", "connectivity", "airplane-mode", "enable")
        self.shell("svc", "wifi", "disable")
        self.shell("svc", "data", "disable")
        self.shell("settings", "put", "global", "mobile_data", "0")
        airplane, wifi, mobile = (self.shell("settings", "get", "global", key) for key in
                                  ("airplane_mode_on", "wifi_on", "mobile_data"))
        if airplane != "1" or wifi not in ("0", "3", "null") or mobile not in ("0", "null"):
            raise RuntimeError("The emulator must be offline before installing the APK.")
        self.shell("settings", "put", "secure", "show_ime_with_hard_keyboard", "1")
        self.adb("install", "-t", str(apk), timeout=180)
        sizes = re.findall(r"(\d+)x(\d+)", self.shell("wm", "size"))
        if not sizes:
            raise RuntimeError("Cannot resolve the emulator screen size.")
        self.width, self.height = map(int, sizes[-1])
        candidates = self.shell("cmd", "package", "resolve-activity", "--brief", PACKAGE).splitlines()
        self.component = next((value for value in reversed(candidates) if value.startswith(PACKAGE + "/")), "")
        if not self.component:
            raise RuntimeError("Cannot resolve the isolated app's launcher.")

    def start(self):
        self.shell("am", "start", "-W", "-n", self.component, timeout=45)

    def seed(self, path):
        self.shell("am", "force-stop", PACKAGE)
        remote = "/data/local/tmp/" + path.name
        self.adb("push", str(path), remote)
        try:
            self.adb("root")
            self.adb("wait-for-device")
            if self.shell("id", "-u") != "0":
                raise RuntimeError("The emulator image must support adb root.")
            script = f'test -f "{DATABASE}" && rm -f "{DATABASE}-wal" "{DATABASE}-shm" "{DATABASE}-journal" && cat "{remote}" > "{DATABASE}"'
            self.shell("sh", "-c", script)
        finally:
            try:
                self.adb("unroot")
                self.adb("wait-for-device")
            finally:
                self.shell("rm", "-f", remote)

    def tree(self):
        self.shell("rm", "-f", self.dump_path)
        result = self.shell("uiautomator", "dump", "--compressed", self.dump_path, timeout=12)
        try:
            xml = self.shell("cat", self.dump_path)
        except RuntimeError as error:
            raise RuntimeError(f"Could not read UI hierarchy: {result}") from error
        root = ET.fromstring(xml)
        return [node for node in root.iter("node") if node.get("package") == PACKAGE]

    def node_values(self, node):
        return [value for name in ("text", "content-desc") if (value := node.get(name))]

    def position(self, node):
        bounds = BOUNDS.fullmatch(node.get("bounds", ""))
        if not bounds or node.get("enabled") == "false":
            return None
        left, top, right, bottom = map(int, bounds.groups())
        x, y = (left + right) // 2, (top + bottom) // 2
        return (x, y) if left < right and top < bottom and 0 < x < self.width and 0 < y < self.height else None

    def wait(self, predicate, description, timeout=45, scroll=False):
        deadline = time.monotonic() + timeout
        labels = []
        last_error = None
        while time.monotonic() < deadline:
            try:
                nodes = self.tree()
            except (ET.ParseError, RuntimeError, subprocess.TimeoutExpired) as error:
                last_error = error
                time.sleep(0.25)
                continue
            matched = predicate(nodes)
            if matched:
                return matched
            labels = [value[:160] for node in nodes for value in self.node_values(node)]
            if scroll:
                self.shell("input", "swipe", self.width // 2, self.height * 3 // 4,
                           self.width // 2, self.height * 3 // 8, "330")
            else:
                time.sleep(0.25)
        raise AssertionError(f"Missing {description}. Visible labels: {labels[:25]}. Dump error: {last_error}")

    def find(self, labels, *, prefix=False, scroll=False, checked=None):
        def predicate(nodes):
            for label in labels:
                for node in nodes:
                    if checked is not None and node.get("checked") != str(checked).lower():
                        continue
                    if any(value.startswith(label) if prefix else label == value for value in self.node_values(node)):
                        if point := self.position(node):
                            return label, point
            return None
        return self.wait(predicate, labels, scroll=scroll)

    def tap(self, labels, **kwargs):
        _, position = self.find(labels, **kwargs)
        self.shell("input", "tap", *position)

    def home(self):
        label, point = self.find(("現在の総資産", "スキップ", "はじめる"))
        if label != "現在の総資産":
            self.shell("input", "tap", *point)
        self.find(("現在の総資産",))

    def tap_tab(self, label):
        def bottom_tab(nodes):
            for node in nodes:
                point = self.position(node)
                if point and point[1] > self.height * 0.8 and label in self.node_values(node):
                    return point
            return None
        self.shell("input", "tap", *self.wait(bottom_tab, f"{label} bottom tab"))

    def check_tab_content(self):
        # Check body content as well as the tab buttons on both visits.
        for _ in range(2):
            self.tap_tab("口座")
            self.find(("口座残高の合計",))
            self.find(("カードを追加",), scroll=True)
            self.tap_tab("分析")
            self.find(("カテゴリ別", "予算・計画"), scroll=True)
            self.tap_tab("取引")
            self.find(("取引を検索",))
            self.find((FIRST, SECOND), prefix=True, scroll=True)
            self.tap_tab("ホーム")
            self.find(("現在の総資産",))
            self.find(("最近の取引",), scroll=True)

    def developer(self):
        self.tap(("設定",))
        self.tap(("開発者設定",), scroll=True)
        self.find((DIAGNOSTICS,))

    def back(self):
        self.shell("input", "keyevent", "KEYCODE_BACK")

    def back_to_home(self):
        self.back()  # Developer settings -> Settings
        self.find(("データ管理", "公式情報", "バージョン", "戻る"), prefix=True)
        self.back()  # Settings -> Home
        self.find(("現在の総資産",))

    def set_switch(self, label, checked):
        def switch(nodes):
            for node in nodes:
                if label in self.node_values(node) and node.get("checkable") == "true":
                    if point := self.position(node):
                        return node.get("checked") == "true", point
            return None
        state, point = self.wait(switch, f"{label} switch")
        if state != checked:
            self.shell("input", "tap", *point)
        self.find((label,), checked=checked)

    def hide_keyboard(self):
        method = self.shell("dumpsys", "input_method")
        if re.search(r"\bmInputShown\s*=\s*true\b|\bmIsInputViewShown\s*=\s*true\b", method):
            self.back()

    def query_sequence(self):
        self.tap_tab("取引")
        self.tap(("取引を検索",))
        self.find(("検索キーワード",))
        for suffix, required, absent in (
            ("QAQUERY", (FIRST, SECOND), (NO_RESULT,)),
            ("ALT", (SECOND,), (FIRST,)),
            ("NONE", (NO_RESULT,), (FIRST, SECOND)),
        ):
            self.tap(("検索キーワード",))
            self.shell("input", "keyevent", "KEYCODE_MOVE_END")
            self.shell("input", "text", suffix)
            self.hide_keyboard()
            # Allow the debounced first index build and the follow-up search to settle.
            time.sleep(1.0)

            def shows_expected(nodes):
                visible = [value for node in nodes for value in self.node_values(node)]
                return all(any(label in value for value in visible) for label in required) and not any(
                    any(label in value for value in visible) for label in absent)
            self.wait(shows_expected, f"results {required}, excluding {absent}")
        self.back()  # Search -> Transactions
        self.find(("取引を検索",))
        self.tap_tab("ホーム")
        self.find(("現在の総資産",))

    def timing_samples(self, row_count, require_rust):
        def parse(nodes):
            # Text and the corresponding accessibility label can expose the same block twice.
            by_counts = []
            for label in {value for node in nodes for value in self.node_values(node)}:
                matches = [(stage, float(ms)) for stage, rows, ms in TIMING.findall(label) if int(rows) == row_count]
                if matches:
                    by_counts.append(matches)
            matches = max(by_counts, key=len, default=[])
            types = [stage for stage, _ in matches]
            if require_rust:
                return matches if types.count("索引作成・Rust") == 1 and types.count("検索・Rust") >= 2 else None
            if any("Rust" in stage for stage in types):
                raise AssertionError("Rust work was logged after disabling Rust search.")
            return matches if types.count("検索・TypeScript") >= 2 else None
        return self.wait(parse, f"{'Rust and index' if require_rust else 'TypeScript only'} timings for {row_count} rows", scroll=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--apk", required=True, type=Path)
    args = parser.parse_args()
    if not args.apk.is_file():
        parser.error("APK file not found")
    count = 6000
    guest = Guest(args.serial)
    guest.preflight(args.apk)
    try:
        guest.start()
        guest.home()
        with TemporaryDirectory(prefix="mane-rust-smoke-") as temp:
            fixture = Path(temp) / f"synthetic-{uuid4().hex}.db"
            day = date.fromisoformat(guest.shell("date", "+%Y-%m-%d")).isoformat()
            prepare_fixture(fixture, day, count)
            guest.seed(fixture)
        guest.start()
        guest.home()

        guest.check_tab_content()
        guest.developer()
        guest.find((DIAGNOSTICS,), checked=False)
        guest.set_switch(DIAGNOSTICS, True)
        guest.set_switch(RUST_SWITCH, True)
        guest.back_to_home()
        guest.query_sequence()
        guest.developer()
        native = guest.timing_samples(count, require_rust=True)

        # Return to the top before using the switches again.
        guest.shell("input", "swipe", guest.width // 2, guest.height // 3,
                    guest.width // 2, guest.height * 4 // 5, "300")
        guest.set_switch(RUST_SWITCH, False)
        guest.tap(("計測値を消去",), scroll=True)
        guest.back_to_home()
        guest.query_sequence()
        guest.developer()
        fallback = guest.timing_samples(count, require_rust=False)
        print(json.dumps({
            "app": PACKAGE, "syntheticRows": count, "casesPerEngine": 3,
            "rustEnabledSamples": native, "typescriptOnlySamples": fallback,
        }, ensure_ascii=False, indent=2))
    finally:
        guest.shell("rm", "-f", guest.dump_path)


if __name__ == "__main__":
    main()
