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
