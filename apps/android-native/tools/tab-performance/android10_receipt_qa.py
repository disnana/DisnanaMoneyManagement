"""Exercise the receipt flow with a generated image on an offline API 29 emulator."""

import argparse
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import shlex
import struct
import subprocess
from tempfile import TemporaryDirectory
import time
import xml.etree.ElementTree as ET
import zlib

from android10_navigation import Android, has, rect


PACKAGE = "com.disnana.mane_chan.native.receiptqa"
DOCUMENT_PICKERS = {"com.android.documentsui", "com.google.android.documentsui"}
IMAGE_NAME = "mane-synthetic-receipt-qa.png"
IMAGE_PATH = f"/sdcard/Download/{IMAGE_NAME}"
UI_DUMP = "/data/local/tmp/mane-receipt-qa.xml"
MERCHANT = "端末内QAの合成書類 1"
TRANSACTION_DATE = "2026-11-24"
AMOUNT = "120"


def check_apk(aapt, apk):
    badging = subprocess.check_output([aapt, "dump", "badging", apk], text=True, timeout=20)
    package = re.search(r"^package: name='([^']+)'", badging, re.MULTILINE)
    if not package or package[1] != PACKAGE or "application-debuggable" not in badging.splitlines():
        raise RuntimeError(f"Expected a debuggable {PACKAGE} APK")
    if "'android.permission.INTERNET'" in badging:
        raise RuntimeError("Receipt QA APK declares INTERNET permission")


def check_offline(android):
    expected = (("ro.kernel.qemu", "1"), ("ro.build.version.sdk", "29"))
    if any(android.shell("getprop", key) != value for key, value in expected):
        raise RuntimeError("Expected an Android 10 emulator")
    airplane = android.shell("settings", "get", "global", "airplane_mode_on")
    network = [android.shell("settings", "get", "global", key) for key in ("wifi_on", "mobile_data")]
    if airplane != "1" or any(value not in ("0", "null") for value in network):
        raise RuntimeError("Expected airplane mode with Wi-Fi and mobile data disabled")


def make_fixture(path):
    # Grayscale paper and printed-looking bars with no real receipt or account data.
    width, height = 320, 480
    pixels = bytearray([190]) * (width * height)

    def fill(left, top, right, bottom, value):
        for y in range(top, bottom):
            pixels[y * width + left:y * width + right] = bytes([value]) * (right - left)

    fill(28, 16, 292, 464, 255)
    fill(78, 55, 242, 70, 60)
    for n, y in enumerate(range(110, 394, 24)):
        fill(56, y, 148 + (n % 3) * 24, y + 7, 90)
        fill(222, y, 264, y + 7, 90)
    fill(56, 412, 264, 415, 60)
    fill(195, 430, 264, 440, 60)

    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))

    rows = b"".join(b"\0" + pixels[y * width:(y + 1) * width] for y in range(height))
    header = struct.pack(">IIBBBBB", width, height, 8, 0, 0, 0, 0)
    path.write_bytes(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b""))


def wait_for(android, description, predicate, *, packages=(PACKAGE,), timeout=25.0):
    deadline = time.monotonic() + timeout
    visible_packages, labels, last_error = [], [], ""
    removal = shlex.join(("rm", "-f", UI_DUMP))
    dump = shlex.join(("uiautomator", "dump", UI_DUMP))
    read = shlex.join(("cat", UI_DUMP))
    while (remaining := deadline - time.monotonic()) > 0:
        try:
            raw = android.run("exec-out", f"{removal} && {dump} >/dev/null && {read}", timeout=min(10, remaining))
            visible = [node.attrib for node in ET.fromstring(raw).iter("node")]
            visible_packages = sorted({node.get("package", "") for node in visible})
            nodes = [node for node in visible if node.get("package") in packages and rect(node)]
            labels = [node.get("text") or node.get("content-desc") for node in nodes]
            last_error = ""
        except (ET.ParseError, subprocess.CalledProcessError, subprocess.TimeoutExpired) as error:
            last_error = str(error)
        else:
            if predicate(nodes):
                return nodes
        time.sleep(min(0.35, max(0, deadline - time.monotonic())))
    raise AssertionError(f"Expected {description}; packages={visible_packages}, "
                         f"labels={[label for label in labels if label][:40]}, dump error={last_error}")


def find_label(nodes, label):
    def matches(node):
        return has(node, label) or any(
            value.startswith((f"{label}, ", f"{label}\n"))
            for value in (node.get("text", ""), node.get("content-desc", ""))
        )
    return next((node for node in nodes if node.get("enabled") == "true" and matches(node)), None)


def expect(android, *labels, timeout=25.0):
    return wait_for(android, ", ".join(labels), lambda nodes: all(find_label(nodes, label) for label in labels), timeout=timeout)


def center(node):
    left, top, right, bottom = rect(node)
    return (left + right) // 2, (top + bottom) // 2


def tap(android, nodes, label):
    node = find_label(nodes, label)
    if node is None:
        raise AssertionError(f"No enabled target for {label}")
    android.shell("input", "tap", *map(str, center(node)))


def launch(android, apk):
    if f"package:{PACKAGE}" in android.shell("pm", "list", "packages", PACKAGE).splitlines():
        raise RuntimeError("Receipt QA requires a fresh installation of its app ID")
    android.run("install", str(apk), timeout=90)
    start_activity(android)


def start_activity(android):
    intent = ("-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-p", PACKAGE)
    activity = android.shell("cmd", "package", "resolve-activity", "--brief", *intent).splitlines()
    if not activity or not activity[-1].startswith(f"{PACKAGE}/"):
        raise RuntimeError("Receipt QA launcher did not resolve inside its app ID")
    if "Status: ok" not in android.shell("am", "start", "-W", "-n", activity[-1]):
        raise RuntimeError("Receipt QA launcher did not start")


def select_fixture(android):
    roots = ("Show roots", "Open navigation drawer", "ルートを表示", "ルートを表示する")
    downloads = ("Downloads", "ダウンロード")
    labels = (IMAGE_NAME, *roots, *downloads)
    nodes = wait_for(android, "the Android document picker", lambda rows: any(find_label(rows, label) for label in labels),
                     packages=DOCUMENT_PICKERS)
    if not find_label(nodes, IMAGE_NAME):
        root = next((label for label in roots if find_label(nodes, label)), None)
        if root:
            tap(android, nodes, root)
        nodes = wait_for(android, "the Downloads root", lambda rows: any(find_label(rows, label) for label in downloads),
                         packages=DOCUMENT_PICKERS)
        location = next(label for label in downloads if find_label(nodes, label))
        tap(android, nodes, location)
        nodes = wait_for(android, IMAGE_NAME, lambda rows: find_label(rows, IMAGE_NAME), packages=DOCUMENT_PICKERS)
    tap(android, nodes, IMAGE_NAME)
    open_actions = ("Open", "開く")
    nodes = wait_for(android, "the crop editor or the document picker’s open action", lambda rows:
                     find_label(rows, "画像の範囲を調整") or any(find_label(rows, label) for label in open_actions),
                     packages=(*DOCUMENT_PICKERS, PACKAGE))
    if not find_label(nodes, "画像の範囲を調整"):
        picker_nodes = [node for node in nodes if node.get("package") in DOCUMENT_PICKERS]
        open_action = next(label for label in open_actions if find_label(picker_nodes, label))
        tap(android, picker_nodes, open_action)


def cancel_crop_replacement(android, adjusted, corner):
    replacement = "選び直す"
    image = "書類の画像"
    use_crop = "この範囲を使う"

    def corner_fraction(nodes):
        x, y = center(find_label(nodes, corner))
        left, top, right, bottom = rect(find_label(nodes, image))
        return (x - left) / (right - left), (y - top) / (bottom - top)

    before = corner_fraction(adjusted)
    tap(android, adjusted, replacement)
    wait_for(android, "the replacement document picker", bool, packages=DOCUMENT_PICKERS)
    android.back()
    restored = expect(android, "画像の範囲を調整", image, corner, replacement, use_crop)
    after = corner_fraction(restored)
    if any(abs(original - current) > 0.01 for original, current in zip(before, after)):
        raise AssertionError(f"Cancelling the replacement changed the crop corner from {before} to {after}")
    print("PASS receipt QA: cancelling the replacement picker preserves the edited crop", flush=True)
    return restored


def reveal(android, screen, label, *, towards_top=False):
    sizes = re.findall(r"(\d+)x(\d+)", android.shell("wm", "size"))
    if not sizes:
        raise AssertionError("Could not read the emulator screen size")
    width, height = map(int, sizes[-1])
    lower, upper = height * 4 // 5, height * 2 // 5
    start, end = (upper, lower) if towards_top else (lower, upper)
    for _ in range(5):
        nodes = expect(android, screen, timeout=12.0)
        if find_label(nodes, label):
            return nodes
        android.shell("input", "swipe", str(width // 2), str(start), str(width // 2), str(end), "400")
    return expect(android, screen, label, timeout=12.0)


def post_expense(android):
    detail = "書類の読み取り結果"
    expect(android, detail, MERCHANT, TRANSACTION_DATE)
    item = "合成の品目"
    edit = f"{item}を修正"
    review = reveal(android, detail, edit)
    if find_label(review, "商品名") or find_label(review, "商品金額（円）"):
        raise AssertionError("The item should open its fields only after selecting Edit")
    tap(android, review, edit)
    editing = reveal(android, detail, "商品金額（円）")
    if not find_label(editing, "商品名"):
        raise AssertionError("Expected the item name next to the amount editor")
    android.capture("receipt-qa-expense-edit")
    close = f"{item}を閉じる"
    tap(android, reveal(android, detail, close, towards_top=True), close)
    exclude = f"{item}を除外"
    tap(android, reveal(android, detail, exclude), exclude)
    restore = f"{item}を戻す"
    excluded = reveal(android, detail, restore)
    if not find_label(excluded, "登録から除外"):
        raise AssertionError("Expected the item to be marked as excluded")
    tap(android, excluded, restore)
    preview = f"登録予定 {AMOUNT} 円"
    confirm = "登録内容を確認"
    review = reveal(android, detail, confirm)
    if not find_label(review, preview):
        raise AssertionError(f"Expected {preview} next to the confirmation button")
    android.capture("receipt-qa-expense-preview")
    tap(android, review, confirm)

    reveal(android, detail, "支出の登録", towards_top=True)
    reveal(android, detail, AMOUNT)
    save = "支出を登録"
    form = reveal(android, detail, save)
    tap(android, form, save)
    expect(android, detail, "登録済みです。")


def verify_expense_in_ledger(android):
    from datetime import date

    # Restart before reading the ledger to verify the stored expense, not UI state from the receipt.
    android.shell("am", "force-stop", PACKAGE)
    pending, archived = seed_foreground_recovery(android)
    start_activity(android)
    home = expect(android, "現在の総資産", "取引")
    deadline = time.monotonic() + 20
    while not receipt_archived(android, pending, archived):
        if time.monotonic() >= deadline:
            raise AssertionError("The receipt must be archived while the app stays on Home")
        time.sleep(0.25)
    print("PASS receipt QA: an existing pending receipt is archived from Home", flush=True)
    tap(android, home, "取引")
    search = "取引を検索"
    transactions = expect(android, "レシートを読み取る", search)
    tap(android, transactions, search)
    filters = expect(android, search, "内容・メモ・カテゴリ・口座", "支出")
    tap(android, filters, "支出")

    transaction_date = date.fromisoformat(TRANSACTION_DATE)
    weekday = "月火水木金土日"[transaction_date.weekday()]
    day = f"{transaction_date.month}月{transaction_date.day}日"
    matching_headings = {f"{day}({weekday})", f"{day}{weekday}曜日"}
    heading_pattern = re.compile(r"[0-9]{1,2}月[0-9]{1,2}日(?:\([月火水木金土日]\)|[月火水木金土日]曜日)")
    currency_pattern = re.compile(r"[+-]?¥[0-9,]+(?:\.[0-9]+)?")
    characters = str.maketrans({"￥": "¥", "−": "-", "（": "(", "）": ")"})

    def labels(node):
        return {re.sub(r"\s+", "", token.translate(characters)) for prop in ("text", "content-desc")
                for token in re.split(r",\s+|\n+", node.get(prop, "")) if token}

    def contains(outer, inner):
        return outer[0] <= inner[0] and outer[1] <= inner[1] and inner[2] <= outer[2] and inner[3] <= outer[3]

    def posted(nodes):
        expense = find_label(nodes, "支出")
        merchant = find_label(nodes, MERCHANT)
        if not expense or not merchant or not any(expense.get(key) == "true" for key in ("selected", "checked")):
            return False

        merchant_bounds = rect(merchant)
        containers = [bounds for node in nodes if node.get("clickable") == "true"
                      and (bounds := rect(node)) and contains(bounds, merchant_bounds)]
        row = min(containers, key=lambda b: (b[2] - b[0]) * (b[3] - b[1]), default=merchant_bounds)
        texts = {text for node in nodes if (bounds := rect(node)) and contains(row, bounds) for text in labels(node)}
        amounts = {text for text in texts if currency_pattern.fullmatch(text)}
        if "収入" in texts:
            return False
        if amounts == {f"¥{AMOUNT}"}:
            # The old search renders the date and the unsigned amount inside the expense row.
            return TRANSACTION_DATE in texts
        if amounts != {f"-¥{AMOUNT}"}:
            return False

        # Grouped search uses the nearest preceding date heading for the signed expense row.
        headings = [(bounds[3], text) for node in nodes if (bounds := rect(node)) and bounds[3] <= row[1]
                    for text in labels(node) if heading_pattern.fullmatch(text)]
        return bool(headings and max(headings)[1] in matching_headings)

    wait_for(android, "the stored synthetic expense for 120 yen", posted)
    android.capture("receipt-qa-expense-in-ledger")
    print("PASS receipt QA: 120 yen preview and expense persisted in the ledger after app restart", flush=True)


def seed_foreground_recovery(android):
    # The installed test-only transport already wrote its completed synthetic response.
    # Give it a fresh ID so recovery must retrieve it from the synthetic server, not a saved result.
    owner = sha256(b"synthetic-receipt-qa").hexdigest()
    job_id = "synthetic-foreground-recovery"
    server = "no_backup/synthetic-receipt-server-v1.json"
    pending = f"no_backup/receipt-pending/{owner}"
    archived = f"no_backup/receipt-results-v2/{owner}/{job_id}.result"
    if android.shell("run-as", PACKAGE, "sh", "-c", f"test ! -e {pending} && test ! -e {archived} && echo fresh") != "fresh":
        raise AssertionError("Foreground recovery requires an unused synthetic receipt")
    response = json.loads(android.shell("run-as", PACKAGE, "cat", server))
    if (response.get("state") != "COMPLETED" or response.get("settled") is not True or
            response["groups"][0]["result"]["documents"][0].get("merchant") != MERCHANT):
        raise AssertionError("Expected the completed synthetic fixture from the receipt QA transport")
    response["id"] = job_id
    android.shell("run-as", PACKAGE, "mkdir", "-p", "no_backup/receipt-pending")

    def write(path, contents):
        command = shlex.join(("run-as", PACKAGE, "sh", "-c", f"cat > {path}"))
        android.run("exec-in", command, data=contents, timeout=10)

    write(server, json.dumps(response, ensure_ascii=False).encode("utf-8"))
    write(pending, f"1\n{owner}\n{job_id}\n{int(time.time() * 1000)}".encode("ascii"))
    return pending, archived


def receipt_archived(android, pending, archived):
    return android.shell("run-as", PACKAGE, "sh", "-c",
                         f"if test ! -e {pending} && test -s {archived}; then echo archived; fi") == "archived"


def check_flow(android):
    guide = expect(android, "スキップ")
    tap(android, guide, "スキップ")
    home = expect(android, "現在の総資産", "取引")
    tap(android, home, "取引")
    transactions = expect(android, "レシートを読み取る")
    tap(android, transactions, "レシートを読み取る")
    intake = expect(android, "AIレシート", "ファイルから選ぶ")
    tap(android, intake, "ファイルから選ぶ")
    select_fixture(android)

    corner = "切り取り枠の左上"
    crop = expect(android, "画像の範囲を調整", "画像全体を使う", "書類の画像", corner)
    x, y = center(find_label(crop, corner))
    left, top, right, bottom = rect(find_label(crop, "書類の画像"))
    end_x, end_y = x + (right - left) // 12, y + (bottom - top) // 12
    android.shell("input", "swipe", str(x), str(y), str(end_x), str(end_y), "500")
    adjusted = expect(android, "画像の範囲を調整", "この範囲を使う", "書類の画像", corner, "選び直す")
    adjusted = cancel_crop_replacement(android, adjusted, corner)
    android.capture("receipt-qa-crop-adjusted")
    tap(android, adjusted, "この範囲を使う")

    confirm = "送信内容を確認"
    count = "書類 1件 · 画像 1枚"
    draft = expect(android, "AIレシート", count, confirm)
    tap(android, draft, confirm)
    submit = "最大 1 CR で送信"
    confirmation = expect(android, confirm, count, "送信時の最大CR", submit)
    android.capture("receipt-qa-confirmation")
    tap(android, confirmation, submit)

    summary = expect(android, "解析状況", "端末に保存済み", MERCHANT, timeout=40.0)
    android.capture("receipt-qa-local-result")
    tap(android, summary, MERCHANT)
    post_expense(android)
    android.back()
    summary = expect(android, "解析状況", "端末に保存済み", MERCHANT, "戻る")
    tap(android, summary, "戻る")
    expect(android, "端末に保存した結果", MERCHANT)
    android.back()
    expect(android, "AIレシート", "ファイルから選ぶ")
    android.back()
    expect(android, "レシートを読み取る")
    print("PASS receipt QA: file picker, crop, 1 CR confirmation, saved result, and Android/header Back", flush=True)
    verify_expense_in_ledger(android)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--aapt", type=Path, required=True)
    parser.add_argument("--screenshots", type=Path, required=True)
    parser.add_argument("apk", type=Path)
    args = parser.parse_args()
    if os.environ.get("MANE_RUN_RECEIPT_QA") != "1" or not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("Enable MANE_RUN_RECEIPT_QA=1 with a fresh local Android 10 emulator")
    check_apk(args.aapt, args.apk)
    android = Android(args.serial, args.screenshots)
    check_offline(android)
    launch(android, args.apk)
    args.screenshots.mkdir(parents=True, exist_ok=False)
    android.shell("mkdir", "-p", "/sdcard/Download")
    if android.shell("sh", "-c", f"[ ! -e {shlex.quote(IMAGE_PATH)} ] && echo fresh") != "fresh":
        raise RuntimeError("The synthetic fixture path is already occupied")
    with TemporaryDirectory(prefix="mane-receipt-qa-") as directory:
        fixture = Path(directory) / IMAGE_NAME
        make_fixture(fixture)
        try:
            android.run("push", str(fixture), IMAGE_PATH, timeout=20)
            check_flow(android)
        except Exception:
            try:
                android.capture("receipt-qa-failure")
            except (RuntimeError, subprocess.SubprocessError):
                pass
            raise
        finally:
            android.shell("rm", "-f", IMAGE_PATH, UI_DUMP)


if __name__ == "__main__":
    main()
