"""Check the credit usage card with one synthetic credit account on offline Android 10."""

from contextlib import closing
import json
import sqlite3
import struct
import subprocess


CARD_NAME = "合成クレジット"
CARD_ID = "bench-credit"
BANK_ID = "bench-bank"
CREDIT_LIMIT = 10_000
UNPAID = 2_500


def seed_credit_detail(path):
    """Extend only the reserved synthetic accounts without changing existing transactions."""
    if not path.is_file():
        raise AssertionError("Expected the existing synthetic finance database")
    with closing(sqlite3.connect(path)) as database, database:
        row = database.execute("SELECT data FROM finance_snapshot WHERE singleton = 1").fetchone()
        if row is None:
            raise AssertionError("Expected synthetic finance metadata")
        state = json.loads(row[0])
        accounts = state["accounts"]
        if (
            [account.get("id") for account in accounts] != [BANK_ID, "bench-cash"]
            or [account.get("name") for account in accounts] != ["合成銀行", "合成財布"]
        ):
            raise AssertionError("Credit detail extension requires the two-account navigation fixture")
        accounts.append({
            "id": CARD_ID, "name": CARD_NAME, "type": "credit", "ledgerId": "personal",
            "initialBalance": -UNPAID, "creditLimit": CREDIT_LIMIT, "linkedBankAccountId": BANK_ID,
            "closingDay": 31, "paymentDay": 27, "paymentMonthOffset": 1,
        })
        database.execute("UPDATE finance_snapshot SET data = ? WHERE singleton = 1", (
            json.dumps(state, ensure_ascii=False, separators=(",", ":")),
        ))


def _check_track_fill(android, bounds):
    # The API 29 hierarchy XML reports the progress role and label, but omits RangeInfo.
    # Check the rendered 25% independently from the visible colors on the bar's centerline.
    raw = subprocess.check_output(android.base + ["exec-out", "screencap"], timeout=12)
    width, height, pixel_format = struct.unpack_from("<III", raw)
    stride = {1: 4, 2: 4, 3: 3}.get(pixel_format)
    if stride is None:
        raise AssertionError(f"Unexpected API 29 screenshot pixel format: {pixel_format}")
    header = len(raw) - width * height * stride
    if header not in (12, 16):
        raise AssertionError("Unexpected API 29 screenshot format")
    left, top, right, bottom = bounds
    y = (top + bottom) // 2
    bar_width = right - left
    if not (0 <= left < right <= width and 0 <= y < height and bar_width >= 80):
        raise AssertionError(f"Invalid progress bar bounds for screenshot: {bounds}")

    def rgb(x):
        offset = header + (width * y + x) * stride
        return raw[offset:offset + 3]

    filled_color = rgb(left + bar_width // 8)
    track_color = rgb(left + 3 * bar_width // 4)
    if filled_color == track_color:
        raise AssertionError("No distinct usage fill on the bar's centerline")
    # Skip the rounded ends and allow a few antialiased pixels at the transition.
    inset = 6
    painted = sum(rgb(x) == filled_color for x in range(left + inset, right - inset))
    expected = bar_width * UNPAID / CREDIT_LIMIT - inset
    if abs(painted - expected) > 8:
        raise AssertionError(f"Expected a quarter-filled usage track, measured {painted}px of {bar_width}px")


def check_credit_detail(android):
    from android10_navigation import has, rect, shown

    if (android.shell("getprop", "ro.kernel.qemu"), android.shell("getprop", "ro.build.version.sdk"),
            android.shell("settings", "get", "global", "airplane_mode_on")) != ("1", "29", "1"):
        raise RuntimeError("Expected the disposable offline Android 10 fixture")
    home = android.wait_for("Home before opening the credit account", lambda nodes: shown(nodes, "現在の総資産"))
    android.tap(home, "口座", bottom=True)
    accounts = android.wait_for("Synthetic credit account", lambda nodes:
                                shown(nodes, "口座残高の合計") and shown(nodes, CARD_NAME))
    android.tap(accounts, CARD_NAME)

    def progress_bounds(nodes):
        return next((bounds for node in nodes if has(node, "利用枠の使用率")
                     and node.get("class") == "android.widget.ProgressBar" and (bounds := rect(node))), None)

    def credit_usage(nodes):
        return all(shown(nodes, label) for label in (
            CARD_NAME, "カードの利用状況", "現在の利用可能額", "¥7,500", "利用枠 ¥10,000", "現在の未払い残高", "¥2,500",
        )) and progress_bounds(nodes) is not None

    detail = android.wait_for("Credit usage labels, amounts and accessible progress bar", credit_usage)
    _check_track_fill(android, progress_bounds(detail))
    android.capture("credit-account-usage-detail")
    android.tap(detail, "戻る")
    accounts = android.wait_for("Accounts after credit detail", lambda nodes: shown(nodes, "口座残高の合計"))
    android.tap(accounts, "ホーム", bottom=True)
    android.wait_for("Home after credit detail", lambda nodes: shown(nodes, "現在の総資産"))
    print("PASS synthetic credit detail shows the accessible progress bar and a quarter-filled usage track", flush=True)
