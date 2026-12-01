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
    val decoded = ReceiptJson.parseJob(encoded.toString().toByteArray(Charsets.UTF_8), job.id)
    check(decoded == job)
    val payment = encoded.getJSONArray("groups").getJSONObject(0).getJSONObject("result")
        .getJSONArray("documents").getJSONObject(0).getJSONArray("payments").getJSONObject(0)
    val invalidTail = "0000000000004321"
    payment.put("last_four", invalidTail)
    val repaired = ReceiptJson.parseJob(encoded.toString().toByteArray(), job.id)
    check(repaired.groups.single().documents!!.single().payments.single().lastFour == null)
    val untrusted = document.copy(payments = document.payments.map { it.copy(lastFour = invalidTail) })
    val reconstructed = job.copy(groups = listOf(job.groups.single().copy(documents = listOf(untrusted))))
    check(invalidTail !in receiptLocalResultJson(reconstructed).toString())
    check(runCatching { ReceiptJson.parseJob(encoded.toString().toByteArray(Charsets.UTF_8), "wrong-job") }.isFailure)
    check(receiptOwnerKey("account-a") != receiptOwnerKey("account-b"))
    check(receiptOwnerKey("abc") == "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
    println("PASS settled receipt local serialization, four-digit payment suffix and account separation")
}
