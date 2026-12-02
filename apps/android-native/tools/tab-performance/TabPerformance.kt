package com.disnana.manechan.nativeapp.flows

import com.disnana.manechan.nativeapp.NativeCore
import com.disnana.manechan.nativeapp.NativeFinanceRow
import com.disnana.manechan.nativeapp.NativeTransactionType
import com.disnana.manechan.nativeapp.data.FinanceDomain
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import kotlin.system.measureNanoTime

private val month = YearMonth.of(2026, 6)
private val today = LocalDate.of(2026, 6, 15)
@Volatile private var used = 0.0

private fun fixture(count: Int): JSONObject {
    val accounts = JSONArray()
    for ((id, type, ledger) in listOf(
        Triple("cash", "cash", "personal"), Triple("bank", "bank", "household"),
        Triple("credit", "credit", "household"),
    )) accounts.put(JSONObject().put("id", id).put("type", type).put("ledgerId", ledger)
        .put("initialBalance", 100_000_000))
    val rows = JSONArray()
    repeat(count) { position ->
        val date = LocalDate.of(2026, position % 12 + 1, position % 28 + 1)
        val type = listOf("income", "expense", "transfer")[position / 12 % 3]
        val account = if (type == "expense" && position % 5 == 0) "credit" else if (position % 2 == 0) "bank" else "cash"
        rows.put(JSONObject().put("id", position.toString()).put("date", date.toString()).put("type", type)
            .put("title", "合成取引").put("categoryId", "food").put("accountId", account)
            .put("amount", 100 + position % 5000)
            .apply {
                if (type == "transfer") {
                    put("toAccountId", if (position % 7 == 0) "credit" else "bank")
                    put("transferFee", position % 9 - 4)
                    put("platformTransferFee", position % 3)
                }
                if (type == "income" && position % 7 == 0) put("reimbursementOf", "sample")
                if (type == "expense" && position % 13 == 0) put("advance", JSONObject())
            })
    }
    return FinanceDomain.emptyState().put("accounts", accounts).put("transactions", rows)
}

/** Simulate the duplicate calculations from first composition of the four old tabs. */
private fun uncached(state: JSONObject): Double {
    val balances = currentBalances(state, today)
    val homeRows = FinanceDomain.rows(state, "transactions")
    val activities = groupCardActivity(homeRows)
    val card = FinanceDomain.rows(state, "accounts").last()
    val statement = cardStatement(card, activities["credit"].orEmpty(), balances.getValue("credit"), month)
    val homeTotal = cashFlow(homeRows.filter { it.field("date").startsWith("$month-") })
    val transactionRows = FinanceDomain.rows(state, "transactions").filter { it.field("date").startsWith("$month-") }
    val analytics = analyticsEntries(state, null).filter { it.month == month.toString() }
    val accountBalances = currentBalances(state, today)
    val accountActivity = groupCardActivity(FinanceDomain.rows(state, "transactions"))
    return statement.gross + homeTotal.net + cashFlow(transactionRows).net + analytics.size +
        cardStatement(card, accountActivity["credit"].orEmpty(), accountBalances.getValue("credit"), month).gross
}

private fun jniRow(row: JSONObject) = NativeFinanceRow(
    date = row.field("date"), type = NativeTransactionType.valueOf(row.field("type").uppercase(Locale.ROOT)),
    amount = row.amount().toLong(), transferFee = row.amount("transferFee").toLong(),
    platformTransferFee = row.amount("platformTransferFee").toLong(),
    fxConversionFee = row.amount("fxConversionFee").toLong(), isAdvance = row.optJSONObject("advance") != null,
    isReimbursement = row.field("reimbursementOf").isNotBlank(),
)

private fun medianMicros(repetitions: Int = 15, batch: Int = 1, work: () -> Unit): Double {
    repeat(8) { work() }
    val samples = List(repetitions) { measureNanoTime { repeat(batch) { work() } }.toDouble() / batch / 1000 }
    return samples.sorted()[samples.size / 2]
}

fun main() {
    for (count in listOf(1000, 10000)) {
        val state = fixture(count)
        val cache = FinanceTabCache(state, today)
        val data = cache.prepare(month, null)
        val rows = FinanceDomain.rows(state, "transactions")
        val monthRows = rows.filter { it.field("date").startsWith("$month-") }
        check(data.monthRows == monthRows)
        check(data.monthTotals == cashFlow(monthRows))
        check(data.days.values.flatten().size == monthRows.size)
        check(data.recent == monthRows.sortedByDescending { it.field("date") }.take(6))
        check(data.balances == currentBalances(state, today))
        check(data.statements["credit"] == cardStatement(FinanceDomain.rows(state, "accounts").last(),
            groupCardActivity(rows)["credit"].orEmpty(), data.balances.getValue("credit"), month))
        check(data.monthAnalyticsByKind.values.sumOf { it.size } == analyticsEntries(state, null).count { it.month == month.toString() })
        for (ledger in listOf("personal", "household")) {
            val group = cache.prepare(month, ledger)
            val accounts = FinanceDomain.rows(state, "accounts").associateBy { it.getString("id") }
            val scoped = monthRows.filter { FinanceDomain.transactionLedger(it, accounts, FinanceDomain.ledgers(state))
                .getString("id") == ledger }
            check(group.monthRows == scoped)
            check(group.monthTotals == cashFlow(scoped))
        }
        check(cache.prepare(month, null) === data)
        val revised = JSONObject(state.toString())
        revised.getJSONArray("accounts").getJSONObject(0).put("initialBalance", 200_000_000)
        check(FinanceTabCache(revised, today).prepare(month, null).balances.getValue("cash") ==
            data.balances.getValue("cash") + 100_000_000.0)
        val changedMonth = month.minusMonths(1)
        check(cache.prepare(changedMonth, null).monthRows.all { it.field("date").startsWith("$changedMonth-") })
        cache.prepare(month.minusMonths(2), null)
        check(cache.cached(month, "personal") == null)
        check(cache.cached(month, null) === data)

        val previous = medianMicros { used = uncached(state) }
        val prepare = medianMicros { used = FinanceTabCache(state, today).prepare(month, null).monthTotals.net }
        val warm = medianMicros(batch = 1000) {
            repeat(4) { used = checkNotNull(cache.cached(month, null)).monthTotals.net }
        }
        val kotlinMonth = medianMicros(batch = 20) { used = cashFlow(monthRows).net }
        print("$count rows, median us: previous=$previous prepare=$prepare four_warm_lookups=$warm kotlin_month=$kotlinMonth")
        if (NativeCore.isAvailable) {
            val from = month.atDay(1).toString()
            val through = month.atEndOfMonth().toString()
            NativeCore(rows.map(::jniRow)).use { core ->
                val native = core.cashFlow(from, through)
                check(native.income.toDouble() == data.monthTotals.income && native.expense.toDouble() == data.monthTotals.expense)
                val jniWarm = medianMicros(batch = 100) { used = core.cashFlow(from, through).net.toDouble() }
                val jniBuild = medianMicros(repetitions = 7) {
                    NativeCore(rows.map(::jniRow)).use { used = it.cashFlow(from, through).net.toDouble() }
                }
                print(" rust_jni_build_and_query=$jniBuild rust_jni_warm_query=$jniWarm")
            }
        }
        println()
    }
}
