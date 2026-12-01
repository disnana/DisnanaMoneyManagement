package com.disnana.manechan.nativeapp.smoke

import com.disnana.manechan.nativeapp.NativeCashFlow
import com.disnana.manechan.nativeapp.NativeCore
import com.disnana.manechan.nativeapp.NativeFinanceRow
import com.disnana.manechan.nativeapp.NativeTransactionType

fun main() {
    check(NativeCore.isAvailable)
    val expense = 9_007_199_254_740_993L
    val rows = listOf(
        NativeFinanceRow("2026-11-03", NativeTransactionType.EXPENSE, expense, title = "ＣＡＦÉ ☕", memo = "ｺｰﾋｰ🧾"),
        NativeFinanceRow("2026-11-04", NativeTransactionType.TRANSFER, 1_000, transferFee = 20, destinationName = "貯蓄"),
        NativeFinanceRow("2026-12-05", NativeTransactionType.INCOME, 30, isReimbursement = true, title = "回収"),
    )
    val core = NativeCore(rows)
    core.use {
        check(it.cashFlow("2026-11-01", "2026-11-30") == NativeCashFlow(0, expense + 20, -expense - 20))
        check(it.search("　café ☕ ").contentEquals(intArrayOf(0)))
        check(it.search("コーヒー🧾").contentEquals(intArrayOf(0)))
        check(it.search("貯蓄", NativeTransactionType.TRANSFER).contentEquals(intArrayOf(1)))
        check(it.search("", offset = 1, limit = 1).contentEquals(intArrayOf(1)))
        check(it.search("回収", through = "2026-11-30").isEmpty())
    }
    check(runCatching { core.cashFlow() }.isFailure)
    core.close()
    println("JNI_SMOKE_OK exact Long, NFKC Japanese, supplementary Unicode, fees, date range, paging and close")
}
