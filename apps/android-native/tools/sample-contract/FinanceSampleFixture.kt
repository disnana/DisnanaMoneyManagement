package com.disnana.manechan.nativeapp.data
import java.io.File
import java.time.YearMonth
fun main(args: Array<String>) {
    val template = File(args.single()).readText()
    for (key in listOf("2024-02", "2026-12", "2027-01", "2030-06")) {
        val s = financeSample(template, YearMonth.parse(key))
        check(FinanceDomain.rows(s, "accounts").size == 8)
        val tx = FinanceDomain.rows(s, "transactions")
        check(tx.size == 51)
        check(tx.first().getString("date") == "$key-17")
        check(tx.first { it.has("targetBillingMonth") }.getString("targetBillingMonth") == YearMonth.parse(key).plusMonths(1).toString())
        check(FinanceDomain.balances(s).values.all(Double::isFinite))
    }
    println("Native sample validated for four months")
}
