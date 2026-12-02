"""Exercise the real transaction attachment picker and preview on the offline API 29 fixture."""

from pathlib import Path
import re
from tempfile import TemporaryDirectory


IMAGE_NAME = "mane-synthetic-attachment-qa.png"
IMAGE_PATH = f"/sdcard/Download/{IMAGE_NAME}"
TRANSACTION = "コーヒー領収書 0"


def check_attachments(android):
    # Import lazily because the navigation harness and receipt tools import each other.
    from android10_navigation import PACKAGE, launch_installed_app, rect, shown
    from android10_receipt_qa import DOCUMENT_PICKERS, check_offline, find_label, make_fixture, tap, wait_for

    check_offline(android)
    android.shell("run-as", PACKAGE, "sh", "-c", "test -f files/SQLite/dmm-finance.db")
    sizes = re.findall(r"(\d+)x(\d+)", android.shell("wm", "size"))
    if not sizes:
        raise AssertionError("Could not read the Android test viewport")
    width, height = map(int, sizes[-1])

    def expect_list(count):
        labels = ("添付画像", TRANSACTION, "画像を追加", f"{count} / 4枚 · JPEG・PNG")
        return android.wait_for("Attachment list with the expected count", lambda nodes:
                                all(find_label(nodes, label) for label in labels) and not shown(nodes, "閉じる"))

    def select_file():
        roots = ("Show roots", "Open navigation drawer", "ルートを表示", "ルートを表示する")
        downloads = ("Downloads", "ダウンロード")
        labels = (IMAGE_NAME, *roots, *downloads)
        nodes = wait_for(android, "Attachment document picker", lambda rows: any(find_label(rows, label) for label in labels),
                         packages=DOCUMENT_PICKERS)
        if not find_label(nodes, IMAGE_NAME):
            root = next((label for label in roots if find_label(nodes, label)), None)
            if root:
                tap(android, nodes, root)
            nodes = wait_for(android, "Downloads root", lambda rows: any(find_label(rows, label) for label in downloads),
                             packages=DOCUMENT_PICKERS)
            tap(android, nodes, next(label for label in downloads if find_label(nodes, label)))
            nodes = wait_for(android, IMAGE_NAME, lambda rows: find_label(rows, IMAGE_NAME), packages=DOCUMENT_PICKERS)
        tap(android, nodes, IMAGE_NAME)
        choices = ("Open", "開く")
        nodes = wait_for(android, "Attachment saved or Open available", lambda rows:
                         find_label(rows, "添付画像 1") or any(find_label(rows, label) for label in choices),
                         packages=(*DOCUMENT_PICKERS, PACKAGE))
        if not find_label(nodes, "添付画像 1"):
            tap(android, nodes, next(label for label in choices if find_label(nodes, label)))

    def preview():
        def image_area(nodes):
            for node in nodes:
                if node.get("content-desc") == "添付画像" and (bounds := rect(node)):
                    left, top, right, bottom = bounds
                    if (right - left) * 4 >= width * 3 and (bottom - top) * 4 >= height * 3:
                        return True
            return False

        return android.wait_for("Full-screen attachment image and preview controls", lambda nodes:
                                find_label(nodes, "閉じる") and find_label(nodes, "画像を保存") and image_area(nodes))

    android.shell("am", "force-stop", PACKAGE)
    launch_installed_app(android)
    home = android.wait_for("Home before attachment test", lambda nodes: shown(nodes, "現在の総資産"))
    android.tap(home, "取引", bottom=True)
    rows = android.wait_for("Synthetic transaction", lambda nodes: shown(nodes, TRANSACTION))
    android.tap(rows, TRANSACTION)
    for _ in range(5):
        editor = android.wait_for("Synthetic income editor", lambda nodes: shown(nodes, "収入を編集"))
        if find_label(editor, "添付画像"):
            break
        android.shell("input", "swipe", str(width // 2), str(height * 8 // 10),
                      str(width // 2), str(height * 4 // 10), "400")
    else:
        editor = android.wait_for("Transaction attachment field", lambda nodes: find_label(nodes, "添付画像"))
    tap(android, editor, "添付画像")
    empty = expect_list(0)

    android.shell("test", "!", "-e", IMAGE_PATH)
    with TemporaryDirectory(prefix="mane-attachment-qa-") as directory:
        fixture = Path(directory) / IMAGE_NAME
        make_fixture(fixture)
        try:
            android.run("push", str(fixture), IMAGE_PATH, timeout=20)
            tap(android, empty, "画像を追加")
            select_file()
            containing = expect_list(1)
            android.capture("attachment-list")
            tap(android, containing, "添付画像 1")
            preview()
            android.capture("attachment-preview")
            android.back()
            containing = expect_list(1)
            tap(android, containing, "添付画像 1")
            tap(android, preview(), "閉じる")
            expect_list(1)
        finally:
            android.shell("rm", "-f", IMAGE_PATH)

    android.back()
    android.wait_for("Income editor after leaving attachments", lambda nodes: shown(nodes, "収入を編集"))
    print("PASS attachment picker, full-screen image bounds, system Back and Close", flush=True)
