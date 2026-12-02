package com.disnana.manechan.nativeapp.flows

import com.disnana.manechan.nativeapp.data.FinanceDomain
import java.time.LocalDate
import java.time.YearMonth
import org.json.JSONArray
import org.json.JSONObject

internal data class FinanceTabData(
    val accounts: List<JSONObject>,
    val balances: Map<String, Double>,
    val statements: Map<String, CardStatement>,
    val monthRows: List<JSONObject>,
    val days: Map<String, List<JSONObject>>,
    val recent: List<JSONObject>,
    val monthTotals: CashFlow,
    val analyticsByKind: Map<String, List<AnalyticsEntry>>,
    val monthAnalyticsByKind: Map<String, List<AnalyticsEntry>>,
    val transactionDayTotals: Map<String, TransactionDayTotals>,
    val transactionCategories: Map<String, JSONObject>,
    val accountNames: Map<String, String>,
)

/** Scoped to one repository snapshot and local day, independent of tab composition. */
internal class FinanceTabCache(private val state: JSONObject, private val today: LocalDate) {
    private data class Key(val month: YearMonth, val ledger: String)
    private data class LedgerRows(
        val ledger: String,
        val accounts: List<JSONObject>,
        val transactions: List<JSONObject>,
        val analytics: Map<String, List<AnalyticsEntry>>,
    )

    private val projections = LinkedHashMap<Key, FinanceTabData>(4, 0.75f, true)
    private val allAccounts by lazy { FinanceDomain.rows(state, "accounts") }
    private val accountNames by lazy { allAccounts.associate { it.field("id") to it.field("name") } }
    private val transactions by lazy { FinanceDomain.rows(state, "transactions") }
    private val balances by lazy { currentBalances(state, today, transactions) }
    private val activities by lazy { groupCardActivity(transactions) }
    @Volatile private var lastLedger: LedgerRows? = null

    fun cached(month: YearMonth, ledger: String?): FinanceTabData? =
        synchronized(projections) { projections[Key(month, ledger.orEmpty())] }

    /** Run on a worker. Cache locks only cover access and publication, never calculation. */
    fun prepare(month: YearMonth, ledgerId: String?): FinanceTabData {
        cached(month, ledgerId)?.let { return it }
        val key = Key(month, ledgerId.orEmpty())
        val scope = lastLedger?.takeIf { it.ledger == key.ledger } ?: run {
            val rows = visibleTransactions(state, transactions, key.ledger)
            LedgerRows(key.ledger, visibleAccounts(state, allAccounts, key.ledger), rows,
                analyticsEntries(rows).groupBy(AnalyticsEntry::kind)).also { lastLedger = it }
        }
        val monthKey = month.toString()
        val prefix = "$monthKey-"
        val monthly = scope.transactions.filter { it.field("date").startsWith(prefix) }
        val statements = scope.accounts.asSequence().filter { it.field("type") == "credit" }.associate { card ->
            val id = card.field("id")
            id to cardStatement(card, activities[id].orEmpty(), balances[id] ?: 0.0, month)
        }
        val days = monthly.groupBy { it.field("date") }.toSortedMap(reverseOrder())
        val categories = buildMap {
            for (row in monthly) {
                val categoryId = row.field("categoryId")
                getOrPut(categoryId) { FinanceDomain.category(state, categoryId) }
            }
        }
        val prepared = FinanceTabData(
            scope.accounts, balances, statements, monthly, days,
            monthly.sortedByDescending { it.field("date") }.take(6),
            cashFlow(monthly),
            scope.analytics,
            scope.analytics.mapValues { (_, entries) -> entries.filter { it.month == monthKey } },
            days.mapValues { (_, rows) -> transactionDayTotals(rows) },
            categories,
            accountNames,
        )
        return synchronized(projections) {
            projections[key] ?: prepared.also {
                projections[key] = it
                if (projections.size > 4) projections.remove(projections.keys.first())
            }
        }
    }
}

private fun visibleAccounts(state: JSONObject, accounts: List<JSONObject>, ledger: String): List<JSONObject> {
    if (ledger.isBlank()) return accounts
    val ledgers = FinanceDomain.ledgers(state)
    return accounts.filter { FinanceDomain.accountLedger(it, ledgers).field("id") == ledger }
}

private fun visibleTransactions(state: JSONObject, transactions: List<JSONObject>, ledger: String): List<JSONObject> {
    if (ledger.isBlank()) return transactions
    val ledgers = FinanceDomain.ledgers(state)
    val accounts = FinanceDomain.rows(state, "accounts").associateBy { it.field("id") }
    return transactions.filter { FinanceDomain.transactionLedger(it, accounts, ledgers).field("id") == ledger }
}

internal fun currentBalances(
    state: JSONObject,
    today: LocalDate,
    transactions: List<JSONObject> = FinanceDomain.rows(state, "transactions"),
): Map<String, Double> {
    val until = today.toString()
    if (transactions.none { it.field("date") > until }) return FinanceDomain.balances(state)
    return FinanceDomain.balances(JSONObject()
        .put("accounts", state.optJSONArray("accounts"))
        .put("transactions", JSONArray(transactions.filter { it.field("date") <= until })))
}

internal data class CashFlow(val income: Double, val expense: Double) {
    val net: Double get() = income - expense
}

internal data class TransactionDayTotals(val flow: CashFlow, val transfer: Double, val count: Int)

internal fun transactionDayTotals(rows: List<JSONObject>): TransactionDayTotals = TransactionDayTotals(
    cashFlow(rows),
    rows.sumOf { if (it.field("type") == "transfer") it.amount() else 0.0 },
    rows.size,
)

internal fun cashFlow(rows: List<JSONObject>): CashFlow {
    var income = 0.0
    var expense = 0.0
    for (row in rows) {
        when (row.field("type")) {
            "income" -> if (row.field("reimbursementOf").isBlank()) income += row.amount()
            "expense" -> if (row.optJSONObject("advance") == null) expense += row.amount()
            "transfer" -> {
                val fees = row.amount("transferFee") + row.amount("platformTransferFee") + row.amount("fxConversionFee")
                if (fees > 0) expense += fees
            }
        }
    }
    return CashFlow(income, expense)
}

internal fun JSONObject.field(name: String): String = if (isNull(name)) "" else optString(name)
internal fun JSONObject.amount(name: String = "amount"): Double = optDouble(name, 0.0).takeIf { it.isFinite() } ?: 0.0
internal fun dateOf(row: JSONObject) = runCatching { LocalDate.parse(row.field("date")) }.getOrNull()
internal fun accountId(row: JSONObject) = row.field("id")

internal const val transferFeeCategory = "transfer_fee"

internal data class AnalyticsEntry(
    val transaction: JSONObject,
    val kind: String,
    val categoryId: String,
    val amount: Double,
) {
    val month get() = transaction.optString("date").take(7)
}

internal fun analyticsEntries(state: JSONObject, ledgerId: String?): List<AnalyticsEntry> {
    val ledgers = FinanceDomain.ledgers(state)
    val accounts = FinanceDomain.rows(state, "accounts").associateBy { it.optString("id") }
    val rows = FinanceDomain.rows(state, "transactions")
    return analyticsEntries(rows) {
        ledgerId == null || FinanceDomain.transactionLedger(it, accounts, ledgers).optString("id") == ledgerId
    }
}

internal fun analyticsEntries(rows: List<JSONObject>, include: (JSONObject) -> Boolean = { true }): List<AnalyticsEntry> =
    rows.mapNotNull { row ->
        if (!include(row)) return@mapNotNull null
        val type = row.optString("type")
        if (type == "expense" && row.optJSONObject("advance") != null) return@mapNotNull null
        if (type == "income" && !row.isNull("reimbursementOf") && row.optString("reimbursementOf").isNotBlank()) {
            return@mapNotNull null
        }
        if (type == "transfer") {
            val fees = listOf("transferFee", "platformTransferFee", "fxConversionFee").sumOf { row.optDouble(it, 0.0) }
            return@mapNotNull if (fees > 0) AnalyticsEntry(row, "expense", transferFeeCategory, fees) else null
        }
        val amount = row.optDouble("amount", 0.0)
        AnalyticsEntry(row, type, row.optString("categoryId"), amount)
    }
