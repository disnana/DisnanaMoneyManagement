"""Exercise category order and visibility on the offline Android 10 navigation fixture."""

import re


def check_categories(android):
    # Import lazily because the navigation harness calls this screen test.
    from android10_navigation import PACKAGE, has, launch_installed_app, rect, shown

    if (android.shell("getprop", "ro.kernel.qemu"), android.shell("getprop", "ro.build.version.sdk"),
            android.shell("settings", "get", "global", "airplane_mode_on")) != ("1", "29", "1"):
        raise RuntimeError("Category mutations require the disposable offline Android 10 fixture")

    first, second = "食費", "外食・カフェ・会議"
    category_screen, hidden_section = "カテゴリ管理", "削除したカテゴリ"
    left_grip = "左のつまみを長押しして並べ替え"
    sizes = re.findall(r"(\d+)x(\d+)", android.shell("wm", "size"))
    if not sizes:
        raise AssertionError("Could not read the Android test viewport")
    width, height = map(int, sizes[-1])

    def grip(nodes, label):
        return next((bounds for node in nodes
                     if has(node, f"{label}の並び順", prefix=True) and (bounds := rect(node))), None)

    def center(bounds):
        left, top, right, bottom = bounds
        return (left + right) // 2, (top + bottom) // 2

    def ordered(nodes, top_label, bottom_label):
        top, bottom = grip(nodes, top_label), grip(nodes, bottom_label)
        return top is not None and bottom is not None and center(top)[1] < center(bottom)[1]

    def open_categories():
        home = android.wait_for("Home before category settings", lambda nodes: shown(nodes, "現在の総資産"))
        android.tap(home, "設定")
        settings = android.wait_for("Category settings entry", lambda nodes: shown(nodes, "カテゴリ"))
        android.tap(settings, "カテゴリ")
        return android.wait_for(category_screen, lambda nodes: all(
            shown(nodes, label) for label in (category_screen, left_grip, "支出", "収入")))

    def drag(nodes, source, target):
        start, end = grip(nodes, source), grip(nodes, target)
        if not start or not end or start[2] > width // 4:
            raise AssertionError(f"Expected both category grips on the left: {start}, {end}")
        x, y = center(start)
        _, target_y = center(end)
        # Android 10 includes the long-press timeout in draganddrop's duration.
        android.shell("input", "draganddrop", str(x), str(y), str(x), str(target_y), "1100")

    def swipe(forward):
        y1, y2 = height * 8 // 10, height * 3 // 10
        if not forward:
            y1, y2 = y2, y1
        android.shell("input", "swipe", str(width // 2), str(y1), str(width // 2), str(y2), "400")

    def restore_target(nodes):
        # API 29 may merge the category and its action into one accessibility node.
        merged = [bounds for node in nodes if (bounds := rect(node)) and any(
            first in value and "復元" in value
            for value in (node.get("text", ""), node.get("content-desc", ""))
        )]
        if len(merged) == 1:
            return merged[0]
        actions = [bounds for node in nodes if has(node, "復元") and (bounds := rect(node))]
        labels = [bounds for node in nodes if has(node, first) and (bounds := rect(node))]
        if len(actions) == 1 and any(abs(center(label)[1] - center(actions[0])[1]) <= 4 for label in labels):
            return actions[0]
        return None

    def scroll_until(label, predicate, forward):
        for _ in range(6):
            nodes = android.wait_for("category list during scroll", bool)
            if predicate(nodes):
                return nodes
            swipe(forward)
        return android.wait_for(label, predicate)

    open_categories()
    original = android.wait_for("original fixture category order", lambda nodes: ordered(nodes, first, second))
    if shown(original, hidden_section):
        raise AssertionError("Expected a fixture with no deleted categories")
    drag(original, first, second)
    android.wait_for("category order after drag", lambda nodes: ordered(nodes, second, first))
    android.shell("am", "force-stop", PACKAGE)
    launch_installed_app(android)
    open_categories()
    reordered = android.wait_for("category order persisted after restart", lambda nodes: ordered(nodes, second, first))
    android.capture("categories-reordered")

    android.tap(reordered, f"{first}のメニュー")
    menu = android.wait_for("category row menu", lambda nodes: all(shown(nodes, label) for label in ("編集", "削除")))
    android.capture("categories-row-menu")
    android.tap(menu, "削除")
    confirm = android.wait_for("category deletion confirmation", lambda nodes: all(
        shown(nodes, label) for label in ("カテゴリを削除しますか？", "キャンセル", "削除")))
    android.tap(confirm, "削除")
    android.wait_for("category hidden from its original position", lambda nodes:
                     grip(nodes, second) is not None and grip(nodes, first) is None)

    hidden = scroll_until("deleted category with its restore action",
                          lambda nodes: restore_target(nodes) is not None, forward=True)
    restore = restore_target(hidden)
    x, y = center(restore)
    android.shell("input", "tap", str(x), str(y))
    restored = scroll_until("restored category in its saved order",
                            lambda nodes: ordered(nodes, second, first), forward=False)
    android.capture("categories-restored")
    drag(restored, second, first)
    android.wait_for("original category order restored", lambda nodes: ordered(nodes, first, second))
    android.back()
    android.wait_for("Settings after categories", lambda nodes: shown(nodes, "カテゴリ"))
    android.back()
    android.wait_for("Home after categories", lambda nodes: shown(nodes, "現在の総資産"))
    print("PASS category order survives restart and a deleted category is restored", flush=True)
