"""Capture unchanged Native guide source screens on a disposable offline Android 10 guest."""

import argparse
from datetime import date
import json
from pathlib import Path
import re
import struct
import subprocess
import xml.etree.ElementTree as ET

from android10_navigation import Android, PACKAGE, has, rect, seeded_app, shown
from android10_receipt_qa import check_offline


HOME = ("現在の総資産", "設定", "収支を記録")
DATA = ("データ管理", "Monemy CSVから取り込む", "バックアップから復元")
PLANNING = ("予算・計画", "予算", "貯金", "買い物試算")
VIBRATION = "操作時の振動"


class GuideCapture:
    def __init__(self, android, width, height):
        self.android = android
        self.width = width
        self.height = height
        self.images = {}

    def expect(self, *labels):
        return self.android.wait_for(" / ".join(labels), lambda nodes: all(shown(nodes, label) for label in labels))

    def reveal(self, screen, *labels):
        for _ in range(6):
            nodes = self.expect(screen)
            if all(shown(nodes, label) for label in labels):
                return nodes
            self.android.shell("input", "swipe", str(self.width // 2), str(self.height * 79 // 100),
                               str(self.width // 2), str(self.height * 44 // 100), "500")
        return self.expect(screen, *labels)

    def open_settings(self):
        self.android.tap(self.expect(*HOME), "設定")
        return self.expect("設定", "戻る", "使い方")

    def open_data_management(self):
        self.android.tap(self.reveal("設定", "データ管理"), "データ管理")
        return self.expect(*DATA)

    def use_bundled_sample(self):
        # seeded_app refused an existing installation. This only replaces the disposable fixture.
        self.open_settings()
        self.open_data_management()
        self.android.tap(self.reveal("データ管理", "サンプルデータに置き換える"), "サンプルデータに置き換える")
        self.android.tap(self.expect("サンプルデータに置き換えますか？", "置き換える"), "置き換える")
        self.reveal("データ管理", "サンプルデータに置き換えました。")
        self.android.back()
        self.expect("設定", "戻る")
        self.android.back()
        self.expect(*HOME)

    def preferences(self):
        xml = self.android.shell("run-as", PACKAGE, "cat", "shared_prefs/mane-native-preferences.xml")
        return ET.fromstring(xml)

    def select_theme(self, dark):
        self.open_settings()
        choices = self.reveal("設定", "外観", "自動", "ライト", "ダーク")
        self.android.tap(choices, "ダーク" if dark else "ライト")
        stored = "dark" if dark else "light"
        self.android.wait_for(f"Theme saved as {stored}", lambda nodes: shown(nodes, "外観") and
                              self.preferences().findtext("./string[@name='appearance']") == stored)
        self.android.back()
        self.expect(*HOME)

        raw = subprocess.check_output(self.android.base + ["exec-out", "screencap"], timeout=12)
        width, height, pixel_format = struct.unpack_from("<III", raw)
        stride = {1: 4, 2: 4, 3: 3}[pixel_format]
        header = len(raw) - width * height * stride
        if (width, height) != (self.width, self.height) or header not in (12, 16):
            raise AssertionError("Unexpected Android 10 screenshot format or viewport")
        background = bytes.fromhex("0e1413" if dark else "f3f7f6")
        offsets = [header + (width * (height * y // 10) + x) * stride
                   for x in (8, width - 9) for y in (2, 4, 6, 8)]
        if sum(raw[offset:offset + 3] == background for offset in offsets) < 4:
            raise AssertionError(f"Expected the {stored} app background before guide capture")

    def capture(self, key, dark, nodes, *focus, bottom=False):
        boxes = []
        for label in focus:
            matches = [(node, box) for node in nodes if has(node, label) and (box := rect(node))]
            if not matches:
                continue
            _, target = (max if bottom else min)(matches, key=lambda pair: pair[1][1])
            left, top, right, bottom_edge = target
            clickable = [box for node in nodes if node.get("clickable") == "true" and (box := rect(node))
                         and box[0] <= left and box[1] <= top and box[2] >= right and box[3] >= bottom_edge]
            box = min(clickable, key=lambda b: (b[2] - b[0]) * (b[3] - b[1]), default=target)
            if 0 <= box[0] < box[2] <= self.width and 0 <= box[1] < box[3] <= self.height:
                boxes.append(box)
        name = f"guide_{key}{'_dark' if dark else ''}"
        self.android.capture(name)
        self.images[f"{name}.png"] = boxes

    def capture_theme(self, dark, today):
        self.select_theme(dark)
        home = self.expect(*HOME)
        self.capture("record", dark, home, "収支を記録", bottom=True)
        self.capture("settings_open", dark, home, "設定")

        self.open_settings()
        settings = self.reveal("設定", "操作", VIBRATION)

        def vibration_off():
            toggle = self.preferences().find("./boolean[@name='haptics']")
            return toggle is not None and toggle.get("value") == "false"

        if not vibration_off():
            self.android.tap(settings, VIBRATION)
        settings = self.android.wait_for("Vibration turned off", lambda nodes:
                                         shown(nodes, VIBRATION) and vibration_off())
        self.capture("settings_vibration_off", dark, settings, VIBRATION)
        categories = self.reveal("設定", "事業・精算", "カテゴリ", "家計グループ")
        self.capture("categories_ledgers", dark, categories, "カテゴリ", "家計グループ")
        data = self.open_data_management()
        self.capture("data_management", dark, data, "Monemy CSVから取り込む", "バックアップから復元")
        self.android.back()
        self.expect("設定", "戻る")
        self.android.back()

        self.android.tap(self.expect(*HOME), "分析", bottom=True)
        analytics = self.expect("分析", "支出内訳", "カテゴリ別", "収支を記録")
        self.capture("analysis", dark, analytics, "分析", bottom=True)
        self.android.tap(analytics, "取引", bottom=True)
        transactions = self.expect("取引を検索", "カレンダー表示", "すべて", "収支を記録")
        self.capture("transaction_search", dark, transactions, "取引を検索")
        self.android.tap(transactions, "口座", bottom=True)
        card_name = "メインクレジットカード"
        accounts = self.reveal("口座", "収支を記録", card_name)
        self.android.tap(accounts, card_name)
        detail = self.expect(card_name, "カードの利用状況", "現在の未払い残高")
        self.capture("card", dark, detail)
        self.android.back()
        self.android.tap(self.expect("口座", "収支を記録"), "ホーム", bottom=True)

        self.android.tap(self.expect(*HOME), "予算・計画")
        month = f"{today.year}年{today.month}月"
        budget = self.expect(*PLANNING, month, "食費")
        self.capture("planning", dark, budget)
        self.android.tap(budget, "貯金")
        savings = self.expect(*PLANNING, "貯めた金額", "貯金目標")
        self.capture("savings", dark, savings, "貯金")
        self.android.back()
        self.expect(*HOME)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--screenshots", required=True, type=Path)
    parser.add_argument("apk", type=Path)
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("A fresh offline emulator serial is required")
    android = Android(args.serial, args.screenshots)
    check_offline(android)
    dimensions = re.findall(r"(\d+)x(\d+)", android.shell("wm", "size"))
    if not dimensions:
        raise RuntimeError("Could not read the emulator viewport")
    width, height = map(int, dimensions[-1])
    args.screenshots.mkdir(parents=True, exist_ok=False)
    today = date.fromisoformat(android.shell("date", "+%Y-%m-%d"))
    seeded_app(android, args.apk, today)
    guide = GuideCapture(android, width, height)
    guide.use_bundled_sample()
    for dark in (False, True):
        guide.capture_theme(dark, today)
    if len(guide.images) != 20:
        raise AssertionError(f"Expected 20 guide source images, captured {len(guide.images)}")
    payload = {"width": width, "height": height, "images": guide.images}
    (args.screenshots / "focus-boxes.json").write_text(json.dumps(payload, indent=2) + "\n", encoding="utf-8")
    print("PASS captured all 20 Native guide source images", flush=True)


if __name__ == "__main__":
    main()
