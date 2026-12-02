"""Verify analytics category drag, undo, and persistence on an offline API 29 fixture."""

from contextlib import closing
import json
import re
import sqlite3


def seed_analytics_categories(path):
    """Keep the fixture totals and account data intact while adding a second expense category."""
    with closing(sqlite3.connect(path)) as database, database:
        transaction_id = "bench-tx-2"
        row = database.execute("SELECT data FROM finance_transactions WHERE id = ?", (transaction_id,)).fetchone()
        if row is None:
            raise AssertionError("The analytics test requires at least three synthetic transactions")
        transaction = json.loads(row[0])
        if transaction.get("type") != "expense" or transaction.get("categoryId") != "food":
            raise AssertionError("Expected a synthetic food expense to split between categories")
        transaction["categoryId"] = "daily"
        database.execute("UPDATE finance_transactions SET data = ? WHERE id = ?", (
            json.dumps(transaction, ensure_ascii=False, separators=(",", ":")), transaction_id,
        ))


def check_analytics_order(android):
    # The navigation harness imports this screen test.
    from android10_navigation import PACKAGE, has, launch_installed_app, rect, shown

    if (android.shell("getprop", "ro.kernel.qemu"), android.shell("getprop", "ro.build.version.sdk"),
            android.shell("settings", "get", "global", "airplane_mode_on")) != ("1", "29", "1"):
        raise RuntimeError("Analytics mutations require the disposable offline Android 10 fixture")

    sizes = re.findall(r"(\d+)x(\d+)", android.shell("wm", "size"))
    if not sizes:
        raise AssertionError("Could not read the Android test viewport")
    width, height = map(int, sizes[-1])
    first, second = "食費", "日用品・消耗品"
    sort, hint = "並び順", "行を長押しして並べ替え"
    undo, done = "元に戻す", "完了"

    def find_scrolling(label, predicate):
        for _ in range(5):
            nodes = android.wait_for("Analytics while scrolling", lambda rows: shown(rows, "分析"))
            if predicate(nodes):
                return nodes
            android.shell("input", "swipe", str(width // 2), str(height * 3 // 4),
                          str(width // 2), str(height * 45 // 100), "400")
        return android.wait_for(label, predicate)

    def grip(nodes, label):
        return next((bounds for node in nodes if has(node, f"{label}の並び順", prefix=True)
                     and (bounds := rect(node)) and bounds[2] < width // 4), None)

    def center(bounds):
        left, top, right, bottom = bounds
        return (left + right) // 2, (top + bottom) // 2

    def ordered(nodes, top, bottom):
        upper, lower = grip(nodes, top), grip(nodes, bottom)
        return upper is not None and lower is not None and center(upper)[1] < center(lower)[1]

    def enabled(nodes, label):
        return any(has(node, label) and rect(node) and node.get("enabled") == "true" for node in nodes)

    def open_breakdown():
        home = android.wait_for("Home before analytics order", lambda nodes: shown(nodes, "現在の総資産"))
        android.tap(home, "分析", bottom=True)
        return android.wait_for("Expense breakdown", lambda nodes: shown(nodes, "支出内訳"))

    def settled(top, bottom):
        return find_scrolling(f"Analytics categories in order {top}, {bottom}", lambda nodes:
                              ordered(nodes, top, bottom) and shown(nodes, hint) and not shown(nodes, undo))

    def drag(nodes, source, target):
        start, end = grip(nodes, source), grip(nodes, target)
        if start is None or end is None:
            raise AssertionError(f"Both analytics grips must be visible: {start}, {end}")
        x, y = center(start)
        _, target_y = center(end)
        # Android 10 includes the long-press interval in draganddrop's duration.
        android.shell("input", "draganddrop", str(x), str(y), str(x), str(target_y), "1100")
        return find_scrolling("Analytics drag persisted and edit actions enabled", lambda rows:
                              ordered(rows, target, source) and all(enabled(rows, label) for label in (undo, done)))

    open_breakdown()
    choices = find_scrolling("Two expense categories expose the analytics sort switch", lambda nodes: shown(nodes, sort))
    android.tap(choices, sort)
    original = settled(first, second)
    android.capture("analytics-order-initial")
    moved = drag(original, first, second)
    android.capture("analytics-order-moved")
    android.tap(moved, undo)
    restored = settled(first, second)
    android.tap(drag(restored, first, second), done)
    settled(second, first)

    android.shell("am", "force-stop", PACKAGE)
    launch_installed_app(android)
    open_breakdown()
    persisted = settled(second, first)
    android.capture("analytics-order-persisted")

    # Leave the shared fixture with its initial category order and amount sort.
    android.tap(drag(persisted, second, first), done)
    restored = settled(first, second)
    if not shown(restored, "金額順"):
        android.shell("input", "swipe", str(width // 2), str(height * 45 // 100),
                      str(width // 2), str(height * 3 // 4), "400")
    choices = android.wait_for("Amount sort after restoring fixture order", lambda nodes: shown(nodes, "金額順"))
    android.tap(choices, "金額順")
    analytics = android.wait_for("Analytics after restoring amount sort", lambda nodes:
                                 shown(nodes, "ホーム") and not shown(nodes, hint) and not shown(nodes, undo))
    android.tap(analytics, "ホーム", bottom=True)
    android.wait_for("Home after analytics order", lambda nodes: shown(nodes, "現在の総資産"))
    print("PASS analytics drag order supports Undo, Done, and persists across a cold relaunch", flush=True)
