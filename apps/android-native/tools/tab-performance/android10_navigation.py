"""Exercise the debug app on a fresh, offline Android 10 emulator with synthetic data."""

import argparse
from datetime import date, timedelta
from pathlib import Path
import re
import shlex
import struct
import subprocess
import sys
from tempfile import TemporaryDirectory
import time
import xml.etree.ElementTree as ET

from android10_analytics_order import check_analytics_order, seed_analytics_categories
from android10_attachments import check_attachments
from android10_categories import check_categories
from android10_credit_detail import check_credit_detail, seed_credit_detail
from android10_income_tax import check_income_tax_entry
from android10_ledgers import check_ledger_order, check_ledger_swipe_cancel


PACKAGE = "com.disnana.mane_chan.native"
BOUNDS = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")
ROW = re.compile(r"(?:合成取引|コーヒー領収書) (\d+)")


class Android:
    def __init__(self, serial, screenshots=None):
        self.base = ["adb", "-s", serial]
        self.screenshots = screenshots

    def run(self, *args, data=None, timeout=30):
        result = subprocess.run(self.base + list(args), input=data, capture_output=True, check=True, timeout=timeout)
        return result.stdout.decode("utf-8").strip()

    def shell(self, *args):
        return self.run("shell", shlex.join(args))

    def wait_for(self, label, predicate):
        nodes = []
        packages = set()
        dump_error = ""
        for _ in range(8):
            try:
                self.shell("rm", "-f", "/data/local/tmp/mane-nav.xml")
                self.shell("uiautomator", "dump", "/data/local/tmp/mane-nav.xml")
                raw = self.run("exec-out", "cat", "/data/local/tmp/mane-nav.xml", timeout=12)
                visible = [node.attrib for node in ET.fromstring(raw).iter("node")]
                packages = {node.get("package", "") for node in visible}
                nodes = [node for node in visible if node.get("package") == PACKAGE]
                dump_error = ""
            except (ET.ParseError, subprocess.TimeoutExpired, subprocess.CalledProcessError) as error:
                dump_error = str(error)
            else:
                if predicate(nodes):
                    return nodes
            time.sleep(0.5)
        labels = [node["text"] or node["content-desc"] for node in nodes if node.get("text") or node.get("content-desc")]
        raise AssertionError(f"Expected {label}. Visible labels: {labels[:40]}. UI packages: {sorted(packages)}. Dump error: {dump_error}")

    def tap(self, nodes, label, *, bottom=False, prefix=False):
        choices = [rect(node) for node in nodes if has(node, label, prefix) and rect(node)]
        if not choices:
            raise AssertionError(f"Tap target not visible: {label}")
        left, top, right, bottom_edge = (max if bottom else min)(choices, key=lambda box: box[1])
        self.shell("input", "tap", str((left + right) // 2), str((top + bottom_edge) // 2))

    def back(self):
        self.shell("input", "keyevent", "KEYCODE_BACK")

    def capture(self, name):
        if self.screenshots is not None:
            png = subprocess.check_output(self.base + ["exec-out", "screencap", "-p"], timeout=12)
            if not png.startswith(b"\x89PNG\r\n\x1a\n"):
                raise RuntimeError("ADB did not return a PNG screenshot")
            (self.screenshots / f"{name}.png").write_bytes(png)


def rect(node):
    bounds = BOUNDS.fullmatch(node.get("bounds", ""))
    if bounds:
        left, top, right, bottom = map(int, bounds.groups())
        if right > left and bottom > top:
            return left, top, right, bottom
    return None


def has(node, label, prefix=False):
    return any(value.startswith(label) if prefix else value == label for value in
               (node.get("text", ""), node.get("content-desc", "")))


def shown(nodes, label):
    return any(has(node, label) and rect(node) for node in nodes)


def visible_rows(nodes):
    return {node["text"]: (int(match[1]), bounds[1]) for node in nodes
            if (match := ROW.fullmatch(node.get("text", ""))) and (bounds := rect(node))}


def seeded_app(android, apk, today):
    if PACKAGE in {line.removeprefix("package:") for line in android.shell("pm", "list", "packages", PACKAGE).splitlines()}:
        raise RuntimeError("Use a fresh emulator without this app installed")
    android.run("install", str(apk), timeout=90)
    with TemporaryDirectory(prefix="mane-nav-") as directory:
        database = Path(directory) / "finance.db"
        subprocess.run([sys.executable, str(Path(__file__).with_name("fixture.py")), str(database),
                        "--sqlite", "--month", today.strftime("%Y-%m"), "--rows", "100", "--through-day", "1", "--second-account"], check=True)
        seed_analytics_categories(database)
        seed_credit_detail(database)
        android.shell("run-as", PACKAGE, "mkdir", "-p", "files/SQLite")
        android.run("exec-in", f"run-as {PACKAGE} sh -c 'cat > files/SQLite/dmm-finance.db'", data=database.read_bytes())
    launch_installed_app(android)


def launch_installed_app(android):
    launch = ("-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-p", PACKAGE)
    resolved = android.shell("cmd", "package", "resolve-activity", "--brief", *launch).splitlines()
    if not resolved or not resolved[-1].startswith(PACKAGE + "/"):
        raise RuntimeError(f"Launcher entry missing: {resolved}")
    result = android.shell("am", "start", "-W", "-n", resolved[-1])
    print(result, flush=True)
    if "Status: ok" not in result:
        raise RuntimeError("The launcher entry did not start")


def check_navigation(android, today):
    def expect(label, extra=lambda _: True):
        return android.wait_for(label, lambda nodes: shown(nodes, label) and extra(nodes))

    home = expect("現在の総資産")
    android.capture("home")
    android.tap(home, "取引", bottom=True)
    transactions = expect("カレンダー表示", lambda nodes: shown(nodes, "すべて"))
    android.capture("transactions")
    current = f"{today.year}年{today.month}月"
    prior = today.replace(day=1) - timedelta(days=1)
    android.tap(transactions, "前月")
    prior_month = expect(f"年月を選ぶ {prior.year}年{prior.month}月")
    android.tap(prior_month, "分析", bottom=True)
    modes = ("支出内訳", "収入内訳", "支出推移", "収入推移")
    analytics = expect("支出内訳", lambda nodes: shown(nodes, f"年月を選ぶ {current}") and
                       all(shown(nodes, label) for label in modes))
    if not any(has(node, "分析") and (bounds := rect(node)) and bounds[1] < 160 for node in analytics):
        raise AssertionError("Expected a visible analytics header above its tab bar")
    positions = [min(bounds[1] for node in analytics if has(node, label) and (bounds := rect(node)))
                 for label in modes]
    if max(positions) - min(positions) > 2:
        raise AssertionError(f"Expected analytics modes in one row, got {positions}")
    android.capture("analytics")
    android.tap(analytics, "収入推移")
    trend = android.wait_for("Income trend", lambda nodes:
                             any(has(node, "過去12か月の収入", True) and rect(node) for node in nodes))
    android.tap(trend, "支出内訳")
    analytics = expect("色のついた部分をタップすると内訳を表示します")
    print("PASS analytics modes share a row and switch between trend and breakdown", flush=True)
    android.tap(analytics, "口座", bottom=True)
    accounts = expect("口座残高の合計")
    android.capture("accounts")
    accounts = check_account_order(android)
    accounts = check_account_detail(android, today, accounts)
    accounts = check_account_starting_balance_input(android, accounts)
    android.tap(accounts, "ホーム", bottom=True)
    home = expect("現在の総資産")
    print("PASS four tabs and direct selection resets the month", flush=True)

    android.tap(home, "取引", bottom=True)
    transactions = expect("すべて", lambda nodes: bool(visible_rows(nodes)))
    android.tap(transactions, "支出")
    expense = expect("すべて", lambda nodes: bool(visible_rows(nodes)) and all(i % 3 for i, _ in visible_rows(nodes).values()))
    rows_before = visible_rows(expense)
    android.shell("input", "swipe", "360", "1140", "360", "550", "500")
    scrolled = expect("カレンダー表示", lambda nodes: any(title not in rows_before for title in visible_rows(nodes)))
    rows_scrolled = visible_rows(scrolled)
    android.tap(scrolled, "分析", bottom=True)
    expect("支出内訳")
    android.back()
    expect("カレンダー表示", lambda nodes: bool(visible_rows(nodes)) and
           all(i % 3 for i, _ in visible_rows(nodes).values()) and
           any(title in rows_scrolled and abs(y - rows_scrolled[title][1]) <= 3 for title, (_, y) in visible_rows(nodes).items()))
    print("PASS expense filter and list scroll survive Android Back from another tab", flush=True)

    android.shell("input", "swipe", "360", "450", "360", "1320", "500")
    transactions = expect("すべて")
    android.tap(transactions, "カレンダー表示")
    target = f"{current}{2 if today.day == 1 else 1}日"
    calendar = android.wait_for(target, lambda nodes: any(has(node, target, True) and rect(node) for node in nodes))
    android.tap(calendar, target, prefix=True)

    def selected_day(nodes):
        # API 29 can expose Compose selection as checked. The selected date also appears
        # as the heading above its transactions, separate from the grid cell description.
        return any(rect(node) and (
            node.get("text", "").startswith(target) or
            has(node, target, True) and (node.get("selected") == "true" or node.get("checked") == "true")
        ) for node in nodes)

    calendar = android.wait_for("selected calendar date", selected_day)
    android.tap(calendar, "収支を記録")
    expect("取引を登録")
    android.back()
    calendar = android.wait_for("selected calendar date after closing editor", selected_day)
    android.tap(calendar, "口座", bottom=True)
    expect("口座残高の合計")
    android.back()
    calendar = android.wait_for("selected calendar date after Android Back", selected_day)
    android.tap(calendar, "口座", bottom=True)
    accounts = expect("口座残高の合計")
    android.tap(accounts, "取引", bottom=True)
    expect("すべて", lambda nodes: bool(visible_rows(nodes)) and all(i % 3 for i, _ in visible_rows(nodes).values()))
    print("PASS selected calendar date survives Back, direct tab selection resets calendar and keeps filter", flush=True)


def check_account_order(android):
    bank, cash = "合成銀行", "合成財布"

    def account_y(nodes, title):
        return next(((bounds[1] + bounds[3]) // 2 for node in nodes
                     if has(node, title) and (bounds := rect(node))), None)

    def order(nodes, first, second):
        top, bottom = account_y(nodes, first), account_y(nodes, second)
        return top is not None and bottom is not None and top < bottom

    def listed(first, second):
        return android.wait_for(f"Accounts in order {first}, {second}", lambda nodes:
                                shown(nodes, "口座残高の合計") and order(nodes, first, second))

    def drag(nodes):
        assert order(nodes, bank, cash)
        # Android 10 counts the long-press timeout as part of the drag duration.
        android.shell("input", "draganddrop", "640", str(account_y(nodes, bank)),
                      "640", str(account_y(nodes, cash)), "1100")
        return android.wait_for("Reordered accounts", lambda rows:
                                shown(rows, "完了") and order(rows, cash, bank))

    def start(nodes):
        android.tap(nodes, "並べ替え")
        return android.wait_for("Account order editor", lambda rows:
                                shown(rows, "キャンセル") and shown(rows, "完了") and order(rows, bank, cash))

    sorting = start(listed(bank, cash))
    android.capture("accounts-reorder")
    moved = drag(sorting)
    android.capture("accounts-reordered-preview")
    android.tap(moved, "キャンセル")
    restored = listed(bank, cash)
    android.tap(drag(start(restored)), "完了")
    listed(cash, bank)
    android.shell("am", "force-stop", PACKAGE)
    launch_installed_app(android)
    home = android.wait_for("Home after account reordering", lambda nodes: shown(nodes, "現在の総資産"))
    android.tap(home, "口座", bottom=True)
    persisted = listed(cash, bank)
    android.capture("accounts-order-persisted")
    print("PASS account drag order is restored by Cancel and persisted by Done across a cold relaunch", flush=True)
    return persisted


def check_account_detail(android, today, accounts):
    bank = "合成銀行"
    current = f"年月を選ぶ {today.year}年{today.month}月"
    prior = today.replace(day=1) - timedelta(days=1)
    previous = f"年月を選ぶ {prior.year}年{prior.month}月"

    def listed():
        return android.wait_for("Accounts after returning from detail", lambda nodes:
                                shown(nodes, "口座残高の合計") and shown(nodes, bank))

    def detail(group):
        return android.wait_for(f"Account detail in {group}", lambda nodes:
                                shown(nodes, "現在の残高") and shown(nodes, "家計グループ") and
                                shown(nodes, group) and not shown(nodes, "事業"))

    def select_group(nodes, group):
        android.tap(nodes, "家計グループ")
        picker = android.wait_for("Account house ledger picker", lambda rows:
                                  all(shown(rows, name) for name in ("個人", "家庭", "事業")))
        android.tap(picker, group)
        return detail(group)

    android.tap(accounts, bank)
    personal = detail("個人")
    android.capture("account-detail")
    android.tap(personal, "前月")
    earlier = android.wait_for("Previous account month without transactions", lambda nodes:
                               shown(nodes, previous) and shown(nodes, "この月の取引はありません"))
    android.tap(earlier, previous)
    month_name = f"{today.month}月"
    picker = android.wait_for("Account month picker", lambda nodes:
                              all(shown(nodes, label) for label in ("年月を選ぶ", "適用", month_name)))
    if prior.year != today.year:
        android.tap(picker, "翌年")
        picker = android.wait_for("Current year in account month picker", lambda nodes:
                                  shown(nodes, f"{today.year}年。年を変更") and shown(nodes, month_name))
    android.tap(picker, month_name)
    picker = android.wait_for("Current account month selected", lambda nodes:
                              shown(nodes, f"{today.year}年{today.month}月") and shown(nodes, "適用"))
    android.tap(picker, "適用")
    personal = android.wait_for("Applied account month", lambda nodes:
                                shown(nodes, "現在の残高") and shown(nodes, current))

    household = select_group(personal, "家庭")
    android.capture("account-detail-household")
    android.tap(household, "戻る")
    listed()
    android.shell("am", "force-stop", PACKAGE)
    launch_installed_app(android)
    home = android.wait_for("Home after saving account ledger", lambda nodes:
                            shown(nodes, "現在の総資産"))
    android.tap(home, "口座", bottom=True)
    android.tap(listed(), bank)
    personal = select_group(detail("家庭"), "個人")
    android.tap(personal, "戻る")
    result = listed()
    print("PASS account detail changes month, returns to Accounts and persists the selected ledger across a cold relaunch", flush=True)
    return result


def check_account_starting_balance_input(android, accounts):
    title = "開始残高"

    def save_visible(nodes):
        return any(has(node, "保存") and (bounds := rect(node)) and bounds[1] < 160 for node in nodes)

    def input_type():
        dump = android.shell("dumpsys", "-t", "5", "input_method")
        for block in re.split(r"(?m)^[ \t]*mCurrentTextBoxAttribute:[ \t]*\n", dump)[1:]:
            attributes = "\n".join(block.splitlines()[:5])
            input_value = re.search(r"\binputType=0x([\da-f]+)\b", attributes, re.IGNORECASE)
            package = re.search(r"\bpackageName=(\S+)", attributes)
            if input_value and package and package[1] == PACKAGE:
                return int(input_value[1], 16)
        return None

    android.tap(accounts, "口座を追加")
    editor = android.wait_for("Account editor starting balance", lambda nodes:
                              save_visible(nodes) and shown(nodes, title))
    # Compose may expose both the caption and the field under the same label on API 29.
    android.tap(editor, title, bottom=True)
    focused = android.wait_for("Signed integer EditorInfo (0x1002)", lambda nodes:
                               save_visible(nodes) and input_type() == 0x1002)
    android.capture("account-editor-starting-balance")
    android.tap(focused, "戻る")
    result = android.wait_for("Accounts after closing the balance editor", lambda nodes:
                               shown(nodes, "口座残高の合計"))
    print("PASS account starting balance uses signed numeric EditorInfo 0x1002 and keeps Save in the header", flush=True)
    return result


def check_guide(android):
    def expect(label):
        return android.wait_for(label, lambda nodes: shown(nodes, label))

    def tap_back(nodes, label):
        bounds = next((rect(node) for node in nodes if has(node, label) and rect(node)), None)
        if bounds is None or bounds[2] - bounds[0] != 96 or bounds[3] - bounds[1] != 96:
            raise AssertionError(f"Expected a 48dp back target at 320dpi for {label}, got {bounds}")
        android.tap(nodes, label)

    android.tap(expect("現在の総資産"), "設定")
    android.tap(expect("使い方"), "使い方")
    guide = expect("設定へ戻る")
    android.capture("guide")
    android.tap(guide, "振動をオフ")
    instruction = "ホームの右上にある歯車を押す"
    second_instruction = "設定の「操作」で「操作時の振動」をオフにする"
    for index, step in enumerate((instruction, second_instruction)):
        label = f"画面を拡大：{step}"
        steps = expect(label)
        if index == 0:
            android.capture("guide-steps")
        android.tap(steps, label)
        preview = expect("手順へ戻る")
        if not shown(preview, step):
            raise AssertionError(f"Wrong guide preview: {step}")
        android.capture("guide-preview" if index == 0 else "guide-preview-vibration")
        tap_back(preview, "手順へ戻る")
    android.tap(expect("一覧へ戻る"), "一覧へ戻る")
    tap_back(expect("設定へ戻る"), "設定へ戻る")
    tap_back(expect("戻る"), "戻る")
    expect("現在の総資産")
    print("PASS guide steps open their full-size previews and compact back buttons return through Settings", flush=True)


def check_appearance(android):
    def back_buttons(nodes):
        return [bounds for node in nodes if has(node, "戻る") and (bounds := rect(node))]

    def open_appearance(theme):
        home = android.wait_for("Home", lambda nodes: shown(nodes, "現在の総資産"))
        android.tap(home, "設定")
        settings = android.wait_for("Settings with back button",
                                    lambda nodes: shown(nodes, "使い方") and bool(back_buttons(nodes)))
        before = back_buttons(settings)
        android.capture(f"settings-{theme}")
        android.shell("input", "swipe", "360", "1240", "360", "510", "500")
        appearance = android.wait_for("Appearance", lambda nodes: all(shown(nodes, label) for label in ("自動", "ライト", "ダーク")))
        after = back_buttons(appearance)
        android.capture(f"settings-{theme}-scrolled")
        if not set(before).intersection(after):
            details = [(node.get("text"), node.get("content-desc"), node.get("bounds"))
                       for node in appearance if rect(node) and rect(node)[1] < 180]
            raise AssertionError(f"Settings back bounds before scroll {before}, after {after}. Header nodes: {details}")
        return appearance

    def stored_appearance():
        xml = android.shell("run-as", PACKAGE, "cat", "shared_prefs/mane-native-preferences.xml")
        return ET.fromstring(xml).findtext("./string[@name='appearance']")

    def check_dark_margin():
        raw = subprocess.check_output(android.base + ["exec-out", "screencap"], timeout=12)
        width, height, pixel_format = struct.unpack_from("<III", raw)
        stride = {1: 4, 2: 4, 3: 3}[pixel_format]
        header = len(raw) - width * height * stride
        if header not in (12, 16):
            raise AssertionError("Unexpected API 29 screenshot format")
        offsets = [header + (width * (height * y // 10) + x) * stride
                   for x in (8, width - 9) for y in (2, 4, 6, 8)]
        if sum(raw[offset:offset + 3] == bytes.fromhex("0e1413") for offset in offsets) < 4:
            raise AssertionError("Expected the dark app background at the screen margins")

    android.tap(open_appearance("initial"), "ダーク")
    android.wait_for("Dark saved", lambda nodes: shown(nodes, "ダーク") and stored_appearance() == "dark")
    check_dark_margin()
    android.back()
    android.wait_for("Home after Android Back", lambda nodes: shown(nodes, "現在の総資産"))
    check_dark_margin()
    appearance = open_appearance("dark")
    if stored_appearance() != "dark":
        raise AssertionError("Dark selection was lost after Android Back")
    check_dark_margin()
    android.tap(appearance, "自動")
    automatic = android.wait_for("Automatic saved",
                                 lambda nodes: shown(nodes, "自動") and stored_appearance() == "system")
    left, top, right, bottom = back_buttons(automatic)[0]
    if right - left != 96 or bottom - top != 96:
        raise AssertionError(f"Expected 48dp Settings back hit target, got {back_buttons(automatic)}")
    android.shell("input", "tap", str((left + right) // 2), str(bottom - 6))
    android.wait_for("Home after Settings back button", lambda nodes: shown(nodes, "現在の総資産"))
    print("PASS Settings appearance survived Android Back and the full toolbar back target works after scroll", flush=True)


def check_settings_toggle(android):
    home = android.wait_for("Home", lambda nodes: shown(nodes, "現在の総資産"))
    android.tap(home, "設定")
    title = "操作時の振動"

    def stored(value):
        xml = android.shell("run-as", PACKAGE, "cat", "shared_prefs/mane-native-preferences.xml")
        toggle = ET.fromstring(xml).find("./boolean[@name='haptics']")
        return toggle is not None and toggle.get("value") == value

    def tap_label(nodes):
        bounds = next((rect(node) for node in nodes if has(node, title) and rect(node)), None)
        if bounds is None:
            raise AssertionError(f"Missing {title} switch")
        android.shell("input", "tap", "110", str((bounds[1] + bounds[3]) // 2))

    tap_label(android.wait_for(title, lambda nodes: shown(nodes, title)))
    after = android.wait_for("Haptics off", lambda nodes: shown(nodes, title) and stored("false"))
    tap_label(after)
    android.wait_for("Haptics on", lambda nodes: shown(nodes, title) and stored("true"))
    android.back()
    print("PASS Settings switch toggles and persists when tapped on the label side", flush=True)


def check_planning_modes(android, today):
    home = android.wait_for("Home", lambda nodes: shown(nodes, "現在の総資産"))
    android.tap(home, "予算・計画")
    month = f"{today.year}年{today.month}月"
    budget = android.wait_for("Planning budget", lambda nodes: all(shown(nodes, label) for label in
                              ("予算", "貯金", "買い物試算", month)))
    android.tap(budget, "貯金")
    savings = android.wait_for("Savings without month selector", lambda nodes:
                               shown(nodes, "貯金目標を追加") and not shown(nodes, month))
    android.tap(savings, "買い物試算")
    android.wait_for("Purchase planning with month selector", lambda nodes:
                     shown(nodes, "購入候補を追加") and shown(nodes, month))
    android.back()
    android.wait_for("Home after planning", lambda nodes: shown(nodes, "現在の総資産"))
    print("PASS planning uses the Expo mode labels and shows month only for budget and purchase", flush=True)


def check_first_run_guide(android):
    # seeded_app only installs into a fresh offline emulator. Clear its synthetic test state.
    if android.shell("pm", "clear", PACKAGE) != "Success":
        raise RuntimeError("Could not reset the synthetic test app")
    launch_installed_app(android)
    instruction = "どのタブからでも、画面下の中央にある＋を押します。"
    expand = f"画面を拡大：{instruction}"
    first_step = android.wait_for("Initial guide first step with image", lambda nodes:
                                  shown(nodes, "1 / 5") and shown(nodes, expand))
    android.capture("guide-first-launch")
    android.tap(first_step, expand)
    preview = android.wait_for("Initial guide image preview", lambda nodes:
                               shown(nodes, instruction) and shown(nodes, "手順へ戻る"))
    android.capture("guide-first-launch-preview")
    android.tap(preview, "手順へ戻る")
    android.wait_for("Initial guide first step after image preview", lambda nodes:
                     shown(nodes, "1 / 5") and shown(nodes, expand) and shown(nodes, "次へ"))
    print("PASS initial guide image opens and the back action restores the same step", flush=True)
    for index in range(1, 5):
        guide = android.wait_for(f"Initial guide step {index}", lambda nodes:
                                 shown(nodes, f"{index} / 5") and shown(nodes, "次へ"))
        android.tap(guide, "次へ")
    final_step = android.wait_for("Initial guide final step", lambda nodes:
                                  shown(nodes, "5 / 5") and shown(nodes, "はじめる"))
    android.tap(final_step, "はじめる")
    android.wait_for("Home after initial guide", lambda nodes: shown(nodes, "現在の総資産"))
    android.shell("am", "force-stop", PACKAGE)
    launch_installed_app(android)
    android.wait_for("Home after restarting without repeating the initial guide", lambda nodes:
                     shown(nodes, "現在の総資産") and not shown(nodes, "スキップ"))
    print("PASS the five-step initial guide completes once and stays dismissed across process restart", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--screenshots", type=Path)
    parser.add_argument("apk", type=Path)
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("Use a fresh local emulator serial")
    if args.screenshots is not None:
        args.screenshots.mkdir(parents=True, exist_ok=False)
    android = Android(args.serial, args.screenshots)
    if (android.shell("getprop", "ro.kernel.qemu"), android.shell("getprop", "ro.build.version.sdk"),
            android.shell("settings", "get", "global", "airplane_mode_on")) != ("1", "29", "1"):
        raise RuntimeError("Expected an offline Android 10 emulator")
    today = date.fromisoformat(android.shell("date", "+%Y-%m-%d"))
    seeded_app(android, args.apk, today)
    check_guide(android)
    check_appearance(android)
    check_settings_toggle(android)
    check_planning_modes(android, today)
    check_categories(android)
    check_ledger_swipe_cancel(android)
    check_ledger_order(android)
    check_analytics_order(android)
    check_credit_detail(android)
    check_navigation(android, today)
    try:
        check_attachments(android)
    finally:
        # This starts with an empty synthetic app, even if the file picker test failed.
        check_first_run_guide(android)
        check_income_tax_entry(android)


if __name__ == "__main__":
    main()
