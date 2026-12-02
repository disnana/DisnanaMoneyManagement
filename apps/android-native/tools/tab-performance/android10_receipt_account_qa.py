"""Check the synthetic credit wallet and failure-only diagnostics in the offline receipt QA app."""

import re


DIAGNOSTIC = "通信診断"
PROBE = "送信前の通信をテスト"
NO_LOGS = "通信の記録はありません"
TRACE = re.compile(r"probe/challenge node=[^\s]+ \d+ms [^\s]+(?: HTTP=\d+)?")
FAILURE = re.compile(r"probe/challenge node=offline-qa \d+ms http_error HTTP=503")


def node_values(nodes):
    return {node.get(field, "") for node in nodes for field in ("text", "content-desc")}


def shows(nodes, label):
    return any(label in re.split(r",\s+|\n+", content) for content in node_values(nodes))


def diagnostic_switch(nodes, checked):
    return next((node for node in nodes if node.get("checkable") == "true" and
                 node.get("checked") == checked and shows([node], DIAGNOSTIC)), None)


def diagnostic_records(nodes):
    # SelectionContainer exposes the whole log as one text value. Nested semantics may repeat that value.
    return max((TRACE.findall(value) for value in node_values(nodes)), key=len, default=[])


def check_wallet_diagnostics(android, *, wait_for, find_label, tap):
    """Run on the installed receiptQa app's Home. Return to Home with diagnostics disabled."""
    def visible(*labels):
        return wait_for(android, ", ".join(labels), lambda nodes: all(shows(nodes, label) for label in labels))

    def open_action(label):
        nodes = wait_for(android, label, lambda current: find_label(current, label))
        tap(android, nodes, label)

    home = visible("現在の総資産", "設定")
    tap(android, home, "設定")
    open_action("Googleアカウント")
    visible("アカウント", "端末内QAアカウント", "offline-qa")

    sizes = re.findall(r"(\d+)x(\d+)", android.shell("wm", "size"))
    if not sizes:
        raise AssertionError("Could not read the Android emulator display size")
    width, height = map(int, sizes[-1])

    def reveal(description, predicate, *, upward=False):
        lower, upper = height * 3 // 4, height * 2 // 5
        start, end = (upper, lower) if upward else (lower, upper)
        for _ in range(5):
            nodes = wait_for(android, "the credit wallet", bool, timeout=8)
            if predicate(nodes):
                return nodes
            android.shell("input", "swipe", str(width // 2), str(start), str(width // 2), str(end), "350")
        return wait_for(android, description, predicate, timeout=8)

    wallet = reveal("the 240 CR synthetic balance and diagnostics switch",
                    lambda nodes: shows(nodes, "クレジット残高") and shows(nodes, "240 CR") and
                    diagnostic_switch(nodes, "false"))
    tap(android, [diagnostic_switch(wallet, "false")], DIAGNOSTIC)
    first = reveal(PROBE, lambda nodes: find_label(nodes, PROBE) and shows(nodes, NO_LOGS))
    tap(android, first, PROBE)
    clean = wait_for(android, "the successful probe with an empty failure log", lambda nodes:
                     shows(nodes, "送信前の通信は正常でした。") and shows(nodes, NO_LOGS) and find_label(nodes, PROBE))
    if diagnostic_records(clean):
        raise AssertionError("A successful synthetic probe must leave the failure log empty")
    tap(android, clean, PROBE)
    failed = wait_for(android, "the single synthetic 503 failure", lambda nodes: bool(diagnostic_records(nodes)))
    records = diagnostic_records(failed)
    if len(records) != 1 or not all(FAILURE.fullmatch(record) for record in records):
        raise AssertionError("Expected only the synthetic 503 probe record")
    android.capture("receipt-qa-diagnostics-failure")

    clear = reveal("通信ログを消去", lambda nodes: find_label(nodes, "通信ログを消去"))
    tap(android, clear, "通信ログを消去")
    enabled = reveal("the cleared log and enabled diagnostics", lambda nodes:
                     diagnostic_switch(nodes, "true") and shows(nodes, NO_LOGS), upward=True)
    tap(android, [diagnostic_switch(enabled, "true")], DIAGNOSTIC)
    wait_for(android, "diagnostics disabled", lambda nodes:
             diagnostic_switch(nodes, "false") and not find_label(nodes, PROBE))

    android.back()
    visible("設定", "Googleアカウント")
    android.back()
    visible("現在の総資産", "取引")
    print("PASS receipt QA: 240 CR wallet, successful probe not logged, one synthetic 503 and cleared diagnostics", flush=True)
