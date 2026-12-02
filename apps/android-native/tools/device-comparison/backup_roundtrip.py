"""Exercise the two installed release builds' JSON backup screens on the offline paired API 29 guest."""

import argparse
from contextlib import closing, contextmanager
from datetime import date
from hashlib import sha256
import json
from pathlib import Path
import re
import sqlite3
import subprocess
from tempfile import TemporaryDirectory
import time
import xml.etree.ElementTree as ET

from compare import Android
from paired_api29 import BOUNDS, EXPO, NATIVE, launch_and_check, wait_for_label


EXPO_PACKAGE = EXPO.split("/", 1)[0]
NATIVE_PACKAGE = NATIVE.split("/", 1)[0]
DOCUMENT_PICKERS = ("com.android.documentsui", "com.google.android.documentsui")
DOWNLOAD = "/sdcard/Download"
BACKUP_NAME = re.compile(r"dmm-backup-\d+(?: \(\d+\))?\.json")
EXPORT = "バックアップを書き出す"
EXPORT_ERROR = "バックアップを保存できませんでした。"
RESTORE = "バックアップから復元"
CONFIRM = "バックアップから復元しますか？"
RESTORED = "バックアップから復元しました。"
UI_DUMP = "/data/local/tmp/mane-backup-roundtrip.xml"


def synthetic_backup(day, direction, amounts):
    initial, income, expense = amounts
    prefix = f"mane-backup-qa-{direction}"
    account = {"id": f"{prefix}-account", "name": f"合成口座 {direction}", "type": "bank",
               "initialBalance": initial, "ledgerId": "personal"}
    rows = [
        {"id": f"{prefix}-{kind}", "title": f"合成往復 {direction} {label}", "date": day.isoformat(),
         "type": kind, "categoryId": category, "accountId": account["id"], "ledgerId": "personal",
         "amount": amount, "memo": f"合成メモ {direction}"}
        for kind, label, category, amount in (("expense", "支出", "food", expense), ("income", "収入", "salary", income))
    ]
    return {"format": "dmm-finance-backup", "version": 1, "createdAt": f"{day}T00:00:00.000Z",
            "state": {"accounts": [account], "transactions": rows, "budgets": [], "recurringItems": [],
                      "savingsGoals": []}}


def totals(document):
    state = document["state"]
    income = sum(row["amount"] for row in state["transactions"] if row["type"] == "income")
    expense = sum(row["amount"] for row in state["transactions"] if row["type"] == "expense")
    initial = sum(account["initialBalance"] for account in state["accounts"])
    return initial + income - expense, income, expense, income - expense


def assert_state(observed, expected):
    for collection in ("accounts", "transactions"):
        actual_rows = {row["id"]: row for row in observed[collection]}
        expected_rows = expected[collection]
        if len(observed[collection]) != len(expected_rows) or set(actual_rows) != {row["id"] for row in expected_rows}:
            raise AssertionError(f"Unexpected {collection} IDs or row count in the restored state")
        for row in expected_rows:
            if any(actual_rows[row["id"]].get(key) != value for key, value in row.items()):
                raise AssertionError(f"A synthetic {collection} field was lost from {row['id']}")
    for collection in ("budgets", "recurringItems", "savingsGoals"):
        if observed[collection] != expected[collection]:
            raise AssertionError(f"Unexpected {collection} in the restored state")


def read_export(path, expected):
    data = path.read_bytes()
    observed = json.loads(data)
    if observed.get("format") != "dmm-finance-backup" or observed.get("version") != 1:
        raise AssertionError("Expected an exported finance backup v1")
    assert_state(observed["state"], expected["state"])
    return {"bytes": len(data), "sha256": sha256(data).hexdigest()}


def verify_guest(android, fixture):
    props = tuple(android.shell(*command).strip() for command in (
        ("getprop", "ro.kernel.qemu"), ("getprop", "ro.build.version.sdk"), ("getprop", "ro.product.cpu.abi"),
    ))
    if props != ("1", "29", "x86_64") or android.shell("id", "-u").strip() != "2000":
        raise RuntimeError("Expected a paired API 29 x86_64 emulator running ADB as shell")
    airplane, wifi, mobile = [android.shell("settings", "get", "global", key).strip() for key in
                              ("airplane_mode_on", "wifi_on", "mobile_data")]
    # Android 10 uses 3 when airplane mode disabled previously enabled Wi-Fi.
    if airplane != "1" or wifi not in ("0", "3", "null") or mobile not in ("0", "null"):
        values = (airplane, wifi, mobile)
        safe_values = [value if value in ("0", "1", "2", "3", "null") else "unexpected" for value in values]
        raise RuntimeError("Expected airplane mode with Wi-Fi and mobile data disabled "
                           "(airplane_mode_on={}, wifi_on={}, mobile_data={})".format(*safe_values))
    if set(android.shell("pm", "list", "packages", "-3").split()) != {f"package:{EXPO_PACKAGE}", f"package:{NATIVE_PACKAGE}"}:
        raise RuntimeError("Expected only the Expo and Native comparison APKs on the disposable emulator")
    state = fixture["state"]
    if (fixture.get("format") != "dmm-finance-backup" or fixture.get("version") != 1 or
            [row["id"] for row in state["accounts"]] != ["bench-bank"] or not state["transactions"] or
            any(row["id"] != f"bench-tx-{index}" for index, row in enumerate(state["transactions"]))):
        raise RuntimeError("Expected the synthetic fixture generated by paired_api29.py")


@contextmanager
def root_emulator(android):
    try:
        android.set_adbd_root(True)
        yield
    finally:
        android.set_adbd_root(False)


def wait_for(android, packages, labels, *, prefix=False, scroll=False):
    observed = []
    last_error = ""
    for _ in range(9):
        try:
            android.shell("rm", "-f", UI_DUMP)
            android.shell("uiautomator", "dump", UI_DUMP, timeout=12)
            root = ET.fromstring(android.run("exec-out", "cat", UI_DUMP, timeout=5))
        except (ET.ParseError, RuntimeError, subprocess.TimeoutExpired) as error:
            last_error = str(error)
            time.sleep(0.25)
            continue
        observed = []
        targets = {}
        for node in root.iter("node"):
            if node.get("package") not in packages or node.get("enabled") == "false":
                continue
            values = tuple(node.get(key, "") for key in ("text", "content-desc"))
            observed.extend(filter(None, values))
            if not (bounds := BOUNDS.fullmatch(node.get("bounds", ""))):
                continue
            left, top, right, bottom = map(int, bounds.groups())
            if left >= right or top >= bottom:
                continue
            for label in labels:
                if any(value.startswith(label) if prefix else value == label for value in values):
                    targets.setdefault(label, (label, str((left + right) // 2), str((top + bottom) // 2)))
        for label in labels:
            if label in targets:
                return targets[label]
        if scroll:
            android.shell("input", "swipe", "360", "1230", "360", "690", "350")
        else:
            time.sleep(0.25)
    raise AssertionError(f"Missing {labels} in {packages}. Visible labels: {observed[:40]}. Dump error: {last_error}")


def tap(android, target):
    android.shell("input", "tap", *target[1:])


def backup_settings(android, launcher):
    package = launcher.split("/", 1)[0]
    android.shell("am", "force-stop", package)
    android.start(launcher)
    wait_for_label(android, package, "現在の総資産")
    tap(android, wait_for(android, (package,), ("設定",)))
    tap(android, wait_for(android, (package,), ("データ管理",), prefix=True, scroll=True))
    wait_for(android, (package,), (EXPORT, RESTORE), prefix=True)
    return package


def download_picker(android, expected_filename=None):
    roots = ("Show roots", "Open navigation drawer", "ルートを表示", "ルートを表示する")
    downloads = ("Downloads", "ダウンロード")
    choices = (*roots, *downloads)
    if expected_filename is not None:
        choices = (expected_filename, *choices)
    target = wait_for(android, DOCUMENT_PICKERS, choices)
    if target[0] == expected_filename:
        return target
    if target[0] in roots:
        tap(android, target)
        target = wait_for(android, DOCUMENT_PICKERS, downloads)
    tap(android, target)
    if expected_filename is not None:
        return wait_for(android, DOCUMENT_PICKERS, (expected_filename,))
    return None


def restore(android, launcher, filename, expected):
    package = backup_settings(android, launcher)
    tap(android, wait_for(android, (package,), (RESTORE,), prefix=True))
    tap(android, download_picker(android, filename))
    # OpenDocument usually returns immediately for one file. Allow a DocumentsUI confirmation as well.
    transition = wait_for(android, (*DOCUMENT_PICKERS, package), (CONFIRM, "OPEN", "Open", "開く"))
    if transition[0] != CONFIRM:
        tap(android, transition)
        wait_for(android, (package,), (CONFIRM,))
    state = expected["state"]
    count = f"口座 {len(state['accounts'])}件 · 取引 {len(state['transactions'])}件"
    wait_for(android, (package,), (count,), prefix=True)
    tap(android, wait_for(android, (package,), ("復元する",)))
    wait_for(android, (package,), (RESTORED,))
    android.shell("am", "force-stop", package)
    launch_and_check(android, launcher, totals(expected))


def available_exports(android, directory):
    entries = android.shell("ls", "-1", directory, timeout=8).splitlines()
    return {f"{directory}/{entry}" for entry in entries if BACKUP_NAME.fullmatch(entry)}


def pull_new_export(android, directory, previous, pathname, expected):
    last_error = ""
    for _ in range(12):
        new = available_exports(android, directory) - previous
        if len(new) > 1:
            raise RuntimeError("More than one backup file was unexpectedly created")
        if new:
            remote = next(iter(new))
            try:
                android.run("pull", remote, str(pathname), timeout=12)
                return remote, read_export(pathname, expected)
            except (OSError, RuntimeError, json.JSONDecodeError) as error:
                last_error = str(error)
        time.sleep(0.4)
    entries = android.shell("ls", "-1", directory, timeout=8).splitlines()
    backups = [name for name in entries if name.startswith(("dmm-backup-", "mane-"))]
    raise AssertionError(f"No complete generated JSON export in {directory}. Backup files: {backups}. {last_error}")


def export_expo(android, destination, expected):
    backup_settings(android, EXPO)
    cache = f"/data/user/0/{EXPO_PACKAGE}/cache"
    with root_emulator(android):
        before = available_exports(android, cache)
        tap(android, wait_for(android, (EXPO_PACKAGE,), (EXPORT,), prefix=True))
        # Expo opens ACTION_SEND. Copy its generated bytes without tapping a share recipient.
        _, evidence = pull_new_export(android, cache, before, destination, expected)
        android.shell("input", "keyevent", "KEYCODE_BACK")
    return evidence


def export_native(android, destination, expected):
    backup_settings(android, NATIVE)
    before = available_exports(android, DOWNLOAD)
    tap(android, wait_for(android, (NATIVE_PACKAGE,), (EXPORT,), prefix=True))
    download_picker(android)
    tap(android, wait_for(android, DOCUMENT_PICKERS, ("SAVE", "Save", "保存")))
    returned = wait_for(android, (NATIVE_PACKAGE,), (EXPORT_ERROR, EXPORT), prefix=True)
    if returned[0] == EXPORT_ERROR:
        raise AssertionError("Native displayed the backup write error after returning from DocumentsUI")
    print("Native returned from DocumentsUI to backup settings", flush=True)
    remote, evidence = pull_new_export(android, DOWNLOAD, before, destination, expected)
    return Path(remote).name, evidence


def verify_sqlite(android, directory, package, expected):
    if package not in (EXPO_PACKAGE, NATIVE_PACKAGE):
        raise ValueError("Unknown comparison package")
    remote = f"/data/user/0/{package}/files/SQLite/dmm-finance.db"
    local = directory / package / "dmm-finance.db"
    local.parent.mkdir()
    android.run("pull", remote, str(local), timeout=12)
    for suffix in ("-wal", "-shm", "-journal"):
        if android.shell("ls", remote + suffix, optional=True).strip() == remote + suffix:
            android.run("pull", remote + suffix, str(local) + suffix, timeout=12)
    with closing(sqlite3.connect(local.as_uri() + "?mode=ro", uri=True)) as database:
        if database.execute("PRAGMA quick_check").fetchone() != ("ok",):
            raise AssertionError("Restored SQLite failed quick_check")
        state = json.loads(database.execute("SELECT data FROM finance_snapshot WHERE singleton = 1").fetchone()[0])
        state["transactions"] = [json.loads(data) for (data,) in database.execute("SELECT data FROM finance_transactions")]
        assert_state(state, expected["state"])


def check_backup_roundtrip(android, paired_fixture, output):
    """Run after measurements, with only the installed and already seeded comparison pair."""
    fixture = json.loads(paired_fixture.read_text(encoding="utf-8"))
    verify_guest(android, fixture)
    today = date.fromisoformat(android.shell("date", "+%Y-%m-%d").strip())
    expo_seed = synthetic_backup(today, "Expo", (123_456, 381, 47))
    native_seed = synthetic_backup(today, "Native", (654_321, 291, 149))
    if output.exists():
        raise RuntimeError("Use a new evidence directory")
    with TemporaryDirectory(prefix="mane-api29-backup-") as temporary:
        directory = Path(temporary)
        paired = directory / "paired"
        paired.mkdir()
        for launcher in (EXPO, NATIVE):
            package = launcher.split("/", 1)[0]
            # The preceding screenshot run leaves its final settings/guide route in the app task.
            android.shell("am", "force-stop", package)
            launch_and_check(android, launcher, totals(fixture))
            android.shell("am", "force-stop", package)
        with root_emulator(android):
            verify_sqlite(android, paired, EXPO_PACKAGE, fixture)
            verify_sqlite(android, paired, NATIVE_PACKAGE, fixture)

        for launcher, direction, seed in ((EXPO, "expo", expo_seed), (NATIVE, "native", native_seed)):
            pathname = directory / f"mane-{direction}-backup-qa-seed.json"
            pathname.write_text(json.dumps(seed, ensure_ascii=False), encoding="utf-8")
            remote = f"{DOWNLOAD}/{pathname.name}"
            android.shell("test", "!", "-e", remote)
            android.run("push", str(pathname), remote)
            restore(android, launcher, pathname.name, seed)
            print(f"Verified {direction} seed restore and home totals", flush=True)

        native_name, native_evidence = export_native(android, directory / "native-export.json", native_seed)
        print("Verified Native JSON export through DocumentsUI", flush=True)
        expo_path = directory / "mane-expo-to-native-qa.json"
        expo_evidence = export_expo(android, expo_path, expo_seed)
        print("Verified Expo JSON export through the share action", flush=True)
        remote = f"{DOWNLOAD}/{expo_path.name}"
        android.shell("test", "!", "-e", remote)
        android.run("push", str(expo_path), remote)
        if android.shell("sha256sum", remote).split()[0] != expo_evidence["sha256"]:
            raise AssertionError("Expo share file changed during the transfer into Downloads")
        restore(android, NATIVE, expo_path.name, expo_seed)
        print("Verified Expo → Native restore and home totals", flush=True)
        restore(android, EXPO, native_name, native_seed)
        print("Verified Native → Expo restore and home totals", flush=True)

        for launcher in (EXPO, NATIVE):
            android.shell("am", "force-stop", launcher.split("/", 1)[0])
        with root_emulator(android):
            verify_sqlite(android, directory, EXPO_PACKAGE, native_seed)
            verify_sqlite(android, directory, NATIVE_PACKAGE, expo_seed)

    evidence = {"api": 29, "fixture": "synthetic", "expo_to_native": expo_evidence,
                "native_to_expo": native_evidence, "verified": ["recipient SAF", "home totals after relaunch", "SQLite rows"]}
    output.mkdir(parents=True, exist_ok=False)
    (output / "backup-roundtrip.json").write_text(json.dumps(evidence, indent=2) + "\n", encoding="utf-8")
    print("PASS both release builds restored the other build's exported file through Android DocumentsUI", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--paired-fixture", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("Use the disposable paired emulator serial")
    check_backup_roundtrip(Android("adb", args.serial), args.paired_fixture, args.output)


if __name__ == "__main__":
    main()
