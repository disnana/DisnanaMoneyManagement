package com.disnana.manechan.nativeapp.credits

import com.disnana.manechan.nativeapp.receipt.SyntheticCreditWallet
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

fun main() {
    val test: suspend () -> Unit = {
        val source = SyntheticCreditWallet("synthetic-account")
        val wallet = readCreditWallet(source.summary())
        check(source.accountId == "synthetic-account" && source.issuerNodeId == "offline-qa")
        check(creditAmountText(wallet.availableCredits) == "240 CR")
        val expiryRows = creditExpiryRows(checkNotNull(wallet.lots))
        check(expiryRows.map { it.amount } == listOf(160L, 80L))
        check(creditDateText(checkNotNull(expiryRows.first().expiresAtMillis)) == "2027/1/15 00:00")
        check(expiryRows.last().expiresAtMillis == null)
        check(wallet.displayHistory().map { it.signedAmountText() } == listOf("+150 CR", "−60 CR"))
        val cursor = checkNotNull(wallet.historyCursor)
        val paged = wallet.appendPage(cursor, source.history(cursor))
        val history = paged.displayHistory()
        check(history.map { it.signedAmountText() } == listOf("+150 CR", "−60 CR", "−40 CR", "+240 CR"))
        check(creditDateText(history[2].atMillis) == "2026/11/12 12:05")
        check(paged.historyCursor == null)
        check(runCatching { source.history("wrong-cursor") }.isFailure)
        println("PASS QA balance, dated and undated lots, cursor paging, combined expiry on its actual date")
    }
    test.startCoroutine(object : Continuation<Unit> {
        override val context = EmptyCoroutineContext
        override fun resumeWith(result: Result<Unit>) { result.getOrThrow() }
    })
}
