"""Verify a two-document receipt job using two separate offline file selections."""


def check_multigroup_receipt(android, first_image, second_image, *, expect, reveal, select_fixture, tap):
    """Start at an empty receipt draft on the installed offline API 29 QA app."""
    if first_image == second_image:
        raise ValueError("Use two different synthetic fixture names")

    intake = "AIレシート"
    choose_file = "ファイルから選ぶ"
    crop = "画像の範囲を調整"
    whole_image = "画像全体を使う"
    add_document = "別の書類を追加"

    def import_image(nodes, image):
        tap(android, nodes, choose_file)
        select_fixture(android, image)
        tap(android, expect(android, crop, whole_image), whole_image)

    import_image(expect(android, intake, choose_file), first_image)
    expect(android, intake, "書類 1件 · 画像 1枚")
    tap(android, reveal(android, intake, add_document), add_document)
    import_image(expect(android, add_document, choose_file, "キャンセル"), second_image)

    confirm = "送信内容を確認"
    count = "書類 2件 · 画像 2枚"
    tap(android, expect(android, intake, count, confirm), confirm)
    submit = "最大 2 CR で送信"
    tap(android, expect(android, confirm, count, submit), submit)

    summary = "解析状況"
    archived = "端末に保存済み"
    detail = "書類の読み取り結果"
    expect(android, summary, archived, "最大 2 CR　確定 2 CR", timeout=40.0)
    for index, total in enumerate(("合計 ¥120", "合計 ¥240"), start=1):
        merchant = f"端末内QAの合成書類 {index}"
        rows = reveal(android, summary, merchant)
        if index == 2:
            android.capture("receipt-qa-two-saved-documents")
        tap(android, rows, merchant)
        expect(android, detail, merchant, total)
        android.back()
        expect(android, summary, archived)

    print("PASS receipt QA: two separate file imports are saved as two documents with 2 CR", flush=True)
