package com.disnana.manechan.nativeapp.credits

import java.time.Instant

fun main() {
    val early = Instant.parse("2026-11-24T17:05:00Z").toEpochMilli()
    val later = Instant.parse("2026-12-01T00:00:00Z").toEpochMilli()
    val expiryGroups = creditExpiryRows(listOf(CreditLot(3, null), CreditLot(100, later),
        CreditLot(800, early), CreditLot(2, 0), CreditLot(400, early)))
    check(expiryGroups == listOf(CreditExpiryRow(early, 1200), CreditExpiryRow(later, 100), CreditExpiryRow(null, 5)))
    check(creditExpiryRows(emptyList()).isEmpty())
    check(creditDateText(early) == "2026/11/25 02:05")
    check(creditDateText(later) == "2026/12/1 09:00")
    check(creditAmountText(0) == "0 CR" && creditAmountText(123_456) == "123,456 CR")
    val history = CreditKind.entries.map { kind -> CreditHistoryRow(kind.wireName, later, kind, 1200) }
    check(history.map { it.titleText() } == listOf("付与", "消費", "返金に伴う調整", "有効期限切れ"))
    check(history.map { it.signedAmountText() } == listOf("+1,200 CR", "−1,200 CR", "−1,200 CR", "−1,200 CR"))
    check(runCatching { creditExpiryRows(List(1025) { CreditLot(9_007_199_254_740_991L, early) }) }
        .exceptionOrNull() is ArithmeticException)
    println("PASS grouped available expiries, Tokyo midnight rollover, Japanese labels and signed CR amounts")
}
