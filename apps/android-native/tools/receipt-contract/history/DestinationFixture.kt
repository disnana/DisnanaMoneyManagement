package com.disnana.manechan.nativeapp.receipt

fun main() {
    val oldAccount = receiptOwnerKey("account-a")
    val newAccount = receiptOwnerKey("account-b")
    val history = LocalReceiptDestination.History
    val selected = LocalReceiptDestination.Result("job-1")
    for (location in listOf(history, selected)) {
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
    println("PASS history destination restoration, same-owner bind, malformed routes and account isolation")
}
