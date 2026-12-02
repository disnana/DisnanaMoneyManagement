"""Exercise the ledger swipe and cancel path on the disposable Android 10 fixture."""

import re


def check_ledger_swipe_cancel(android):
    from android10_navigation import has, rect, shown

    if (android.shell("getprop", "ro.kernel.qemu"), android.shell("getprop", "ro.build.version.sdk"),
            android.shell("settings", "get", "global", "airplane_mode_on")) != ("1", "29", "1"):
        raise RuntimeError("Expected the disposable offline Android 10 fixture")

    source, destination = "個人", "家庭"
    section = "家計グループ"
    delete_action = f"{source}を削除"
    title = "家計グループを削除しますか？"
    message = f"「{source}」の口座と記録は「{destination}」に移動します。"
    home = android.wait_for("Home before testing ledger swipe", lambda nodes: shown(nodes, "現在の総資産"))
    android.tap(home, "設定")
    settings = android.wait_for("Ledger settings entry", lambda nodes: shown(nodes, section))
    android.tap(settings, section)
    ledgers = android.wait_for("Original ledger rows", lambda nodes: all(
        shown(nodes, label) for label in (section, source, destination)) and not shown(nodes, delete_action))
    bounds = next(rect(node) for node in ledgers if has(node, source) and rect(node))
    _, top, _, bottom = bounds
    sizes = re.findall(r"(\d+)x(\d+)", android.shell("wm", "size"))
    if not sizes:
        raise AssertionError("Could not read the Android test viewport")
    width, y = int(sizes[-1][0]), (top + bottom) // 2
    android.shell("input", "swipe", str(width * 4 // 5), str(y), str(width // 3), str(y), "400")
    revealed = android.wait_for("Swipe reveals only the source ledger delete action", lambda nodes:
                                shown(nodes, delete_action) and not shown(nodes, f"{destination}を削除"))
    android.capture("ledger-swipe-revealed")
    android.tap(revealed, delete_action)
    picker = android.wait_for("Choose a different ledger for the records", lambda nodes:
                              shown(nodes, "口座と記録の移動先") and shown(nodes, destination))
    android.tap(picker, destination)
    confirm = android.wait_for("Ledger deletion confirmation", lambda nodes: all(
        shown(nodes, label) for label in (title, message, "キャンセル")))
    android.capture("ledger-swipe-confirmation")
    android.tap(confirm, "キャンセル")
    android.wait_for("Cancel preserves both ledger rows", lambda nodes: all(
        shown(nodes, label) for label in (section, source, destination)) and
        not any(shown(nodes, label) for label in (title, delete_action, "家計グループを編集")))
    android.back()
    android.wait_for("Settings after ledger swipe", lambda nodes: shown(nodes, section))
    android.back()
    android.wait_for("Home after ledger swipe", lambda nodes: shown(nodes, "現在の総資産"))
    print("PASS ledger swipe reveals the action and cancel preserves the original ledger", flush=True)


def check_ledger_order(android):
    from android10_navigation import has, rect, shown

    if (android.shell("getprop", "ro.kernel.qemu"), android.shell("getprop", "ro.build.version.sdk"),
            android.shell("settings", "get", "global", "airplane_mode_on")) != ("1", "29", "1"):
        raise RuntimeError("Expected the disposable offline Android 10 fixture")

    first, second = "個人", "家庭"
    chip = "家計グループ: すべて"

    def bounds(nodes, label):
        return next((box for node in nodes if has(node, label, prefix=True) and (box := rect(node))), None)

    def ordered(nodes, above, below, suffix=""):
        upper = bounds(nodes, f"{above}{suffix}")
        lower = bounds(nodes, f"{below}{suffix}")
        return upper is not None and lower is not None and upper[1] < lower[1]

    def selection(above, below):
        return android.wait_for(f"Ledger sheet lists {above} before {below}", lambda nodes:
                                shown(nodes, "並べ替え") and shown(nodes, "すべて") and ordered(nodes, above, below))

    def move(options, source, destination):
        android.tap(options, "並べ替え")
        sorting = android.wait_for("Ledger reorder with no movable all option", lambda nodes:
                                   shown(nodes, "家計グループの並べ替え") and
                                   not shown(nodes, "すべて") and ordered(nodes, source, destination, "の並び順"))
        start = bounds(sorting, f"{source}の並び順")
        end = bounds(sorting, f"{destination}の並び順")
        x, y, target_y = (start[0] + start[2]) // 2, (start[1] + start[3]) // 2, (end[1] + end[3]) // 2
        android.shell("input", "draganddrop", str(x), str(y), str(x), str(target_y), "1100")
        return android.wait_for("Dragged order held as a draft", lambda nodes:
                                shown(nodes, "完了") and ordered(nodes, destination, source, "の並び順"))

    home = android.wait_for("Home ledger picker", lambda nodes: shown(nodes, chip))
    android.tap(home, chip)
    original = selection(first, second)
    staged = move(original, first, second)
    android.capture("ledger-choice-order-draft")
    android.tap(staged, "キャンセル")
    original = selection(first, second)
    android.tap(move(original, first, second), "完了")
    saved = selection(second, first)
    android.tap(saved, "閉じる")

    home = android.wait_for("Home after saving ledger order", lambda nodes:
                            shown(nodes, chip) and not shown(nodes, "並べ替え"))
    android.tap(home, chip)
    saved = selection(second, first)
    android.tap(move(saved, second, first), "完了")
    restored = selection(first, second)
    android.tap(restored, "閉じる")
    android.wait_for("Home after restoring ledger order", lambda nodes:
                     shown(nodes, chip) and not shown(nodes, "並べ替え"))
    print("PASS ledger picker drafts cancel, save and retain order without moving the all option", flush=True)
