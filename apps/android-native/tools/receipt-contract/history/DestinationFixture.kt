package com.disnana.manechan.nativeapp.receipt

fun main() {
    val oldAccount = receiptOwnerKey("account-a")
    val newAccount = receiptOwnerKey("account-b")
    val history = LocalReceiptDestination.History
    val selected = LocalReceiptDestination.Result("job-1")
    val selectedDocument = LocalReceiptDestination.Result("job-1", ReceiptDocumentSelection("group-2", 0))
    for (location in listOf(history, selected, selectedDocument)) {
        val saved = location.encode(oldAccount)
        check(LocalReceiptDestination.decode(saved, oldAccount) == location)
        check(LocalReceiptDestination.decode(saved, newAccount) == null)
        check(LocalReceiptDestination.decode(saved, null) == null)
        check("account-a" !in saved)
    }
    check(LocalReceiptDestination.decode("$oldAccount/history/other", oldAccount) == null)
    check(LocalReceiptDestination.decode("$oldAccount/result/bad/id", oldAccount) == null)
    check(LocalReceiptDestination.decode("$oldAccount/result/", oldAccount) == null)
    check(LocalReceiptDestination.decode("", oldAccount) == null)
    check(runCatching { LocalReceiptDestination.Result("../escaped-job") }.isFailure)
    for (invalid in listOf("group-2/-1", "group-2/+1", "group-2/01", "group-2/${maxResultDocuments}", "group-2/1/extra")) {
        check(LocalReceiptDestination.decode("$oldAccount/result/job-1/$invalid", oldAccount) == null)
    }
    check(LocalReceiptDestination.decode("$oldAccount/result/job-1/another%2Fgroup/0", oldAccount) == null)
    val first = ReceiptDocument(
        listOf("g1-p1"), "itemized_receipt", ReceiptDocumentStatus.Success,
        null, "first", null, "JPY", null, null, null, 45,
        emptyList(), emptyList(),
    )
    val second = first.copy(merchant = "second")
    val job = ReceiptJob(
        "job-1", ReceiptJobState.COMPLETED, true, true, "tariff", 1, 1, ReceiptMode.Standard,
        null, null, false,
        listOf(
            ReceiptGroupResult("group-1", ReceiptJobState.COMPLETED, listOf(first), null),
            ReceiptGroupResult("group-2", ReceiptJobState.COMPLETED, listOf(second), null),
        ),
    )
    val selection = requireNotNull(selectedDocument.document)
    check(selection.resolve(job) == second)
    check(selection.resolve(job.copy(groups = job.groups.reversed())) == second)
    check(selection.resolve(job.copy(groups = listOf(job.groups.first()))) == null)
    check(selection.resolve(job.copy(groups = listOf(job.groups.last(), job.groups.last()))) == null)
    check(ReceiptDocumentSelection("group-2", 1).resolve(job) == null)
    println("PASS history and document restoration, same-owner bind, malformed routes, and exact document selection")
}
