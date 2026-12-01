package com.disnana.manechan.nativeapp.receipt

fun main() {
    val document = ReceiptDocument(listOf("g1-p1"), "itemized_receipt", ReceiptDocumentStatus.Partial,
        ReceiptQuality.Blur, "みどり文具店", "2026-11-24", "JPY", 800L, null, 50L, 850L,
        listOf(ReceiptItem("ノート", 540), ReceiptItem("ペン", null)),
        listOf(ReceiptPayment("card", "bank", null, "4321", "カード", 850)))
    val job = ReceiptJob("example-job", ReceiptJobState.COMPLETED, true, true, "example-price", 1, 1,
        ReceiptMode.Standard, null, null, false,
        listOf(ReceiptGroupResult("group-1", ReceiptJobState.COMPLETED, listOf(document), null)))
    val encoded = receiptLocalResultJson(job)
    check("4321" !in encoded.toString())
    val decoded = ReceiptJson.parseJob(encoded.toString().toByteArray(Charsets.UTF_8), job.id)
    check(decoded == job.copy(groups = listOf(job.groups.single().copy(documents = listOf(document.copy(payments = emptyList()))))))
    check(runCatching { ReceiptJson.parseJob(encoded.toString().toByteArray(Charsets.UTF_8), "wrong-job") }.isFailure)
    check(receiptOwnerKey("account-a") != receiptOwnerKey("account-b"))
    check(receiptOwnerKey("abc") == "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
    println("PASS settled receipt local serialization, payment omission and account separation")
}
