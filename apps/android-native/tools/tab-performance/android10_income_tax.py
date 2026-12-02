"""Save and edit tax fields in the disposable Android 10 finance fixture."""

import re


def check_income_tax_entry(android):
    from android10_navigation import PACKAGE, has, launch_installed_app, rect, shown

    device = (android.shell("getprop", "ro.kernel.qemu"), android.shell("getprop", "ro.build.version.sdk"),
              android.shell("settings", "get", "global", "airplane_mode_on"))
    if device != ("1", "29", "1"):
        raise RuntimeError("Expected the disposable offline Android 10 finance fixture")
    dimensions = re.findall(r"(\d+)x(\d+)", android.shell("wm", "size"))
    if not dimensions:
        raise AssertionError("Could not read the Android fixture viewport")
    width, height = map(int, dimensions[-1])
    title = "QATaxIncome"
    entry, editor = "収入を記録", "収入を編集"
    register, save = "取引を登録", "取引を保存"
    withholding = "源泉徴収税額"

    def expect(label, extra=lambda _: True):
        return android.wait_for(label, lambda nodes: shown(nodes, label) and extra(nodes))

    def lookup(nodes, label, *, prefix=False):
        return next((node for node in nodes if rect(node) and has(node, label, prefix=prefix)), None)

    def field(nodes, label, text=None):
        # The Compose input has its own content description next to the visible field label.
        # Android 10 can expose the value on that node or a text node inside its bounds.
        for node in nodes:
            bounds = rect(node)
            if not bounds or node.get("content-desc") != label:
                continue
            if text is None or node.get("text") == text:
                return node
            left, top, right, bottom = bounds
            if any(child.get("text") == text and (child_bounds := rect(child)) and
                   left <= child_bounds[0] and top <= child_bounds[1] and
                   right >= child_bounds[2] and bottom >= child_bounds[3] for child in nodes):
                return node
        return None

    def reveal(screen, predicate, description):
        for _ in range(6):
            nodes = expect(screen)
            if predicate(nodes):
                return nodes
            android.shell("input", "swipe", str(width // 2), str(height * 4 // 5),
                          str(width // 2), str(height * 2 // 5), "400")
        return android.wait_for(description, lambda nodes: shown(nodes, screen) and predicate(nodes))

    def enter(screen, label, value, previous=None):
        nodes = reveal(screen, lambda rows: field(rows, label, previous), label)
        left, top, right, bottom = rect(field(nodes, label, previous))
        android.shell("input", "tap", str((left + right) // 2), str((top + bottom) // 2))
        if previous:
            android.shell("input", "keyevent", "KEYCODE_MOVE_END")
            android.shell("input", "keyevent", *("KEYCODE_DEL",) * len(previous))
        android.shell("input", "text", value)
        expect(screen, lambda rows: bool(field(rows, label, value)))
        if re.search(r"\bmInputShown=true\b", android.shell("dumpsys", "-t", "5", "input_method")):
            android.back()
            expect(screen)

    def select_tax(screen, current, choice):
        current_label = f"所得区分 {current}"
        nodes = reveal(screen, lambda rows: lookup(rows, current_label), current_label)
        android.tap(nodes, current_label)
        picker = android.wait_for(f"Income tax choice {choice}", lambda rows: shown(rows, "所得区分") and
                                  bool(lookup(rows, choice, prefix=True)))
        android.tap(picker, choice, prefix=True)
        expect(screen, lambda rows: bool(lookup(rows, f"所得区分 {choice}")))

    def transactions():
        home = expect("現在の総資産", lambda rows: shown(rows, "取引"))
        android.tap(home, "取引", bottom=True)
        return expect("レシートを読み取る")

    def open_saved():
        listed = android.wait_for("Saved synthetic income in Transactions", lambda rows:
                                  shown(rows, "レシートを読み取る") and bool(lookup(rows, title, prefix=True)))
        android.tap(listed, title, prefix=True)
        expect(editor, lambda rows: shown(rows, save))

    transaction_list = transactions()
    if lookup(transaction_list, title, prefix=True):
        raise AssertionError("The income tax fixture already exists")
    android.tap(transaction_list, "収支を記録")
    expense = expect("支出を記録", lambda rows: shown(rows, "収入"))
    android.tap(expense, "収入")
    expect(entry, lambda rows: shown(rows, register))
    enter(entry, "金額", "12000")
    enter(entry, "取引内容（任意）", title)
    select_tax(entry, "未設定", "給与所得")
    enter(entry, withholding, "321")
    android.tap(expect(entry, lambda rows: shown(rows, register)), register)

    open_saved()
    reveal(editor, lambda rows: lookup(rows, "所得区分 給与所得") and field(rows, withholding, "321"),
           "Saved income tax details")
    select_tax(editor, "給与所得", "配当・利子所得")
    enter(editor, withholding, "875", previous="321")
    android.tap(expect(editor, lambda rows: shown(rows, save)), save)
    expect("レシートを読み取る", lambda rows: bool(lookup(rows, title, prefix=True)))

    android.shell("am", "force-stop", PACKAGE)
    launch_installed_app(android)
    transactions()
    open_saved()
    restored = reveal(editor, lambda rows: lookup(rows, "所得区分 配当・利子所得") and field(rows, withholding, "875"),
                      "Edited income tax details persisted after cold restart")
    android.capture("income-tax-edited-and-restored")
    android.tap(restored, "戻る")
    expect("レシートを読み取る")
    print("PASS income tax category and withholding can be entered, edited, and restored after restart", flush=True)
