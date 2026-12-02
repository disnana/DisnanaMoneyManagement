package com.disnana.manechan.nativeapp.data

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import kotlin.math.floor

/**
 * Compatibility boundary for the Expo FinanceState document. The JSON record remains
 * authoritative so an Android edit can round-trip fields owned by other features.
 */
object FinanceDomain {
    private val accountTypes = setOf("bank", "psp", "foreign_bank", "credit", "debit", "cash", "emoney", "investment")
    private val types = setOf("expense", "income", "transfer")
    private val ledgerKinds = setOf("personal", "household", "business")
    private val mandatoryArrays = listOf("accounts", "transactions", "budgets", "recurringItems", "savingsGoals")
    private val transactionNumbers = listOf(
        "pointUsed", "transferFee", "withholdingTax", "foreignGrossAmount", "fxRate",
        "platformTransferFee", "fxConversionFee", "netJpyAmount", "businessRatio",
    )
    private const val maxSafeInteger = 9_007_199_254_740_991.0

    fun emptyState(): JSONObject = JSONObject()
        .put("accounts", JSONArray().put(JSONObject()
            .put("id", "acc_default_wallet").put("name", "財布（現金）")
            .put("type", "cash").put("usageScope", "personal").put("initialBalance", 0)))
        .put("transactions", JSONArray()).put("budgets", JSONArray())
        .put("recurringItems", JSONArray()).put("savingsGoals", JSONArray())

    fun rows(state: JSONObject, key: String): List<JSONObject> {
        val array = state.optJSONArray(key) ?: return emptyList()
        return List(array.length()) { index -> array.getJSONObject(index) }
    }

    fun string(row: JSONObject, key: String): String? = row.opt(key) as? String

    fun ledgers(state: JSONObject): List<JSONObject> = rows(state, "ledgers").ifEmpty {
        listOf("personal" to "個人", "household" to "家庭", "business" to "事業").map { (id, title) ->
            JSONObject().put("id", id).put("name", title).put("kind", id)
        }
    }

    fun orderedLedgers(state: JSONObject): List<JSONObject> {
        val ledgers = ledgers(state)
        val order = state.optJSONArray("ledgerOrder") ?: return ledgers
        if (order.length() == 0) return ledgers
        val ranks = (0 until order.length()).associateBy { order.getString(it) }
        return ledgers.sortedBy { ranks[it.getString("id")] ?: order.length() }
    }

    fun accountLedger(account: JSONObject, ledgers: List<JSONObject>): JSONObject =
        ledgers.firstOrNull { string(it, "id") == string(account, "ledgerId") }
            ?: ledgers.firstOrNull { it.getString("kind") == (string(account, "usageScope") ?: "personal") }
            ?: ledgers.first()

    fun transactionLedger(
        transaction: JSONObject,
        accounts: Map<String, JSONObject>,
        ledgers: List<JSONObject>,
    ): JSONObject {
        val explicit = ledgers.firstOrNull { string(it, "id") == string(transaction, "ledgerId") }
        if (explicit != null) return explicit
        val source = accounts[transaction.getString("accountId")]?.let { accountLedger(it, ledgers) }
        if (string(transaction, "scope") == "business" && source?.getString("kind") != "business") {
            return ledgers.firstOrNull { it.getString("kind") == "business" } ?: source ?: ledgers.first()
        }
        return source ?: ledgers.firstOrNull { it.getString("kind") == "personal" } ?: ledgers.first()
    }

    internal fun updateLedger(state: JSONObject, ledgerId: String, changes: JSONObject): JSONObject {
        val updated = ledgers(state).map { ledger ->
            if (ledger.getString("id") != ledgerId) ledger else copyObject(ledger).apply {
                for (key in listOf("name", "icon", "color")) {
                    if (!changes.has(key)) continue
                    if (key != "name" && changes.isNull(key)) remove(key)
                    else put(key, changes.get(key))
                }
            }
        }
        return copyObject(state).put("ledgers", JSONArray(updated))
    }

    /** Resolve owners against the original groups before removing a fallback group. */
    internal fun removeLedger(state: JSONObject, ledgerId: String, destinationId: String): JSONObject {
        val originalLedgers = ledgers(state)
        val remaining = originalLedgers.filter { it.getString("id") != ledgerId }
        if (remaining.size == originalLedgers.size || remaining.none { it.getString("id") == destinationId }) return state

        val accountRows = rows(state, "accounts")
        val accounts = accountRows.associateBy { it.getString("id") }
        fun destination(ledger: JSONObject): String = ledger.getString("id").let { if (it == ledgerId) destinationId else it }
        fun moveScoped(key: String) = JSONArray(rows(state, key).map { row ->
            if (string(row, "ledgerId") == ledgerId) copyObject(row).put("ledgerId", destinationId) else row
        })

        val previousBudgets = rows(state, "budgets")
        val budgets = previousBudgets.filter { string(it, "ledgerId") != ledgerId }.toMutableList()
        // If older data contains duplicate destination budgets, Expo matches the last by category.
        val destinationIndices = mutableMapOf<String, Int>()
        budgets.forEachIndexed { index, row ->
            if (string(row, "ledgerId") == destinationId) destinationIndices[row.getString("categoryId")] = index
        }
        for (budget in previousBudgets) {
            if (string(budget, "ledgerId") != ledgerId) continue
            val categoryId = budget.getString("categoryId")
            val index = destinationIndices[categoryId]
            val previousAmount = if (index == null) 0.0 else budgets[index].getDouble("monthlyLimit")
            val moved = copyObject(budget).put("ledgerId", destinationId)
                .put("monthlyLimit", budget.getDouble("monthlyLimit") + previousAmount)
            if (index == null) {
                destinationIndices[categoryId] = budgets.size
                budgets.add(moved)
            } else budgets[index] = moved
        }
        return copyObject(state).apply {
            put("ledgers", JSONArray(remaining))
            put("budgets", JSONArray(budgets))
            put("savingsGoals", moveScoped("savingsGoals"))
            if (state.optJSONArray("purchaseCandidates") != null) put("purchaseCandidates", moveScoped("purchaseCandidates"))
            put("accounts", JSONArray(accountRows.map { account ->
                copyObject(account).put("ledgerId", destination(accountLedger(account, originalLedgers)))
            }))
            put("transactions", JSONArray(rows(state, "transactions").map { transaction ->
                copyObject(transaction).put("ledgerId", destination(transactionLedger(transaction, accounts, originalLedgers)))
            }))
        }
    }

    private fun copyObject(source: JSONObject) = JSONObject().apply {
        for (key in source.keys()) put(key, source.get(key))
    }

    fun balances(state: JSONObject): Map<String, Double> {
        val accounts = rows(state, "accounts").associateBy { it.getString("id") }
        val balances = accounts.mapValuesTo(linkedMapOf()) { (_, account) -> account.getDouble("initialBalance") }
        fun adjust(id: String, amount: Double) {
            val existing = balances[id] ?: return
            balances[id] = existing + amount
        }
        for (transaction in rows(state, "transactions")) {
            val id = transaction.getString("accountId")
            val amount = transaction.getDouble("amount")
            val type = transaction.getString("type")
            if (type == "transfer") {
                val pointUsed = transaction.optDouble("pointUsed", 0.0)
                val effective = if (pointUsed > 0) (amount - pointUsed).coerceAtLeast(0.0) else amount
                val fees = listOf("transferFee", "platformTransferFee", "fxConversionFee")
                    .sumOf { transaction.optDouble(it, 0.0) }
                adjust(id, -effective - fees)
                string(transaction, "toAccountId")?.let { adjust(it, amount) }
            } else {
                val account = accounts[id]
                val linked = account?.let { string(it, "linkedBankAccountId") }
                val target = if (account?.optString("type") == "debit" && linked in balances) linked ?: id else id
                val delta = if (type == "income") {
                    (amount - transaction.optDouble("withholdingTax", 0.0)).coerceAtLeast(0.0)
                } else {
                    -(amount - transaction.optDouble("pointUsed", 0.0)).coerceAtLeast(0.0)
                }
                adjust(target, delta)
            }
        }
        return balances
    }

    fun category(state: JSONObject, id: String): JSONObject =
        rows(state, "customCategories").firstOrNull { it.optString("id") == id }
            ?: categoryTable.firstOrNull { it[0] == id }?.let(::standardCategory)
            ?: JSONObject().put("id", id).put("name", "未分類").put("type", "expense").put("color", "#64748B")

    fun categories(state: JSONObject, type: String): List<JSONObject> {
        val entries = standardCategories().filter { it.getString("type") == type }
            .associateByTo(linkedMapOf()) { it.getString("id") }
        rows(state, "customCategories").filter { it.optString("type") == type }.forEach {
            entries[it.getString("id")] = it
        }
        val hidden = state.optJSONArray("hiddenCategoryIds") ?: JSONArray()
        for (i in 0 until hidden.length()) entries.remove(hidden.getString(i))
        val order = state.optJSONObject("categoryOrder")?.optJSONArray(type) ?: JSONArray()
        val result = mutableListOf<JSONObject>()
        for (i in 0 until order.length()) entries.remove(order.getString(i))?.let(result::add)
        return result + entries.values
    }

    internal fun requireUserTransaction(transaction: JSONObject, state: JSONObject) {
        requireStoredTransaction(transaction)
        require(transaction.getString("id").isNotBlank()) { "取引IDを確認してください。" }
        require(transaction.getDouble("amount") > 0) { "0円より大きい金額を入力してください。" }
        requireTransactionDate(transaction.getString("date"))
        val accounts = rows(state, "accounts").map { it.getString("id") }.toSet()
        val source = transaction.getString("accountId")
        require(source in accounts) { "口座を確認してください。" }
        if (transaction.getString("type") == "transfer") {
            val destination = string(transaction, "toAccountId")
            require(destination != null && destination in accounts && destination != source) { "振替先の口座を確認してください。" }
        }
    }

    /** Only the repository's checked Monemy planner may insert a zero-yen row. */
    internal fun requireMonemyTransaction(transaction: JSONObject, accountId: String) {
        requireStoredTransaction(transaction)
        val amount = transaction.getDouble("amount")
        val source = transaction.optJSONObject("monemySource")
        require(transaction.getString("id").startsWith("tx_monemy_") &&
            transaction.getString("type") in setOf("expense", "income") &&
            amount in 0.0..maxSafeInteger && amount % 1 == 0.0 &&
            transaction.getString("accountId") == accountId && source != null && source.optString("accountId") == accountId &&
            monemyFingerprint.matches(source.optString("fingerprint"))) { invalidData }
        requireTransactionDate(transaction.getString("date"))
    }

    private val transactionDate = Regex("\\d{4}-\\d{2}-\\d{2}")
    private val monemyFingerprint = Regex("[a-f0-9]{64}:[1-9][0-9]{0,4}")

    private fun requireTransactionDate(date: String) {
        require(transactionDate.matches(date) && runCatching { LocalDate.parse(date) }.isSuccess) {
            "取引の日付を確認してください。"
        }
    }

    internal fun requireStoredTransaction(value: JSONObject) {
        require(listOf("id", "date", "title", "categoryId", "accountId").all { value.opt(it) is String }) { invalidData }
        require(string(value, "type") in types && actualNumber(value.opt("amount"))) { invalidData }
        require(transactionNumbers.all { !value.has(it) || actualNumber(value.opt(it)) }) { invalidData }
        require(listOf("memo", "counterparty", "accountingSubject", "ledgerId", "toAccountId").all {
            !value.has(it) || value.opt(it) is String
        }) { invalidData }
    }

    /** Accepts the numeric strings migrated by the existing Expo validator. */
    internal fun numeric(value: Any?): Double? {
        if (value is Number) return value.toDouble().takeIf(Double::isFinite)
        if (value !is String) return null
        val input = value.trim()
        val number = when {
            input.startsWith("0x", ignoreCase = true) -> input.drop(2).toLongOrNull(16)?.toDouble()
            input.startsWith("0o", ignoreCase = true) -> input.drop(2).toLongOrNull(8)?.toDouble()
            input.startsWith("0b", ignoreCase = true) -> input.drop(2).toLongOrNull(2)?.toDouble()
            decimal.matches(input) -> input.toDoubleOrNull()
            else -> null
        }
        return number?.takeIf(Double::isFinite)
    }

    private val decimal = Regex("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?")
    private fun actualNumber(value: Any?): Boolean = value is Number && value.toDouble().isFinite()
    internal const val invalidData = "家計データに読み取れない項目があります。"

    private fun normalizeNumber(value: JSONObject, key: String) {
        val raw = value.opt(key)
        val number = numeric(raw) ?: throw IllegalArgumentException(invalidData)
        if (raw !is Number) value.put(key, number)
    }

    private fun numericFields(value: JSONObject, keys: List<String>) =
        keys.all { !value.has(it) || actualNumber(value.opt(it)) }

    private fun numericMap(value: JSONObject, name: String): Boolean {
        if (!value.has(name)) return true
        val values = value.optJSONObject(name) ?: return false
        return values.keys().asSequence().all { actualNumber(values.opt(it)) }
    }

    private fun idList(value: JSONObject, name: String): Boolean {
        if (!value.has(name)) return true
        val items = value.optJSONArray(name) ?: return false
        return (0 until items.length()).all { items.opt(it) is String }
    }

    internal fun normalizeState(payload: JSONObject): JSONObject {
        val state = JSONObject(payload.toString())
        require(mandatoryArrays.all { state.optJSONArray(it) != null }) { invalidData }
        val identified = mandatoryArrays.filter { it != "budgets" } + listOf("ledgers", "customCategories", "purchaseCandidates")
        for (key in identified) {
            if (!state.has(key)) continue
            require(state.optJSONArray(key) != null) { invalidData }
            val seen = hashSetOf<String>()
            require(rows(state, key).all { row -> string(row, "id")?.let(seen::add) == true }) { invalidData }
        }
        require(idList(state, "hiddenCategoryIds") && idList(state, "ledgerOrder")) { invalidData }
        if (state.has("categoryOrder")) {
            val order = state.optJSONObject("categoryOrder") ?: throw IllegalArgumentException(invalidData)
            require(idList(order, "expense") && idList(order, "income")) { invalidData }
        }
        for (account in rows(state, "accounts")) {
            require(account.opt("name") is String && string(account, "type") in accountTypes) { invalidData }
            require(!account.has("usageScope") || string(account, "usageScope") in ledgerKinds) { invalidData }
            require(numericFields(account, listOf("creditLimit", "closingDay", "paymentDay", "paymentMonthOffset", "paymentWarningDays", "fxRateToJpy")) &&
                numericMap(account, "confirmedBillings")) { invalidData }
            normalizeNumber(account, "initialBalance")
        }
        for (transaction in rows(state, "transactions")) {
            normalizeNumber(transaction, "amount")
            requireStoredTransaction(transaction)
        }
        for (budget in rows(state, "budgets")) {
            require(budget.opt("categoryId") is String) { invalidData }
            normalizeNumber(budget, "monthlyLimit")
        }
        for (recurring in rows(state, "recurringItems")) {
            require(recurring.opt("title") is String && actualNumber(recurring.opt("dayOfMonth"))) { invalidData }
            normalizeNumber(recurring, "amount")
        }
        for (goal in rows(state, "savingsGoals")) {
            require(goal.opt("title") is String && numericFields(goal, listOf("monthlyContribution"))) { invalidData }
            normalizeNumber(goal, "targetAmount")
            normalizeNumber(goal, "currentAmount")
        }
        for (ledger in rows(state, "ledgers")) {
            require(ledger.opt("name") is String && string(ledger, "kind") in ledgerKinds && numericMap(ledger, "taxExemptions")) {
                invalidData
            }
        }
        val baseCategories = standardCategories().associateBy { it.getString("id") }
        for (category in rows(state, "customCategories")) {
            val id = category.getString("id")
            val type = string(category, "type")
            val color = string(category, "color")
            require((id.startsWith("custom_") || baseCategories[id]?.getString("type") == type) &&
                (type == "income" || type == "expense") && string(category, "name")?.isNotBlank() == true &&
                color != null && Regex("#[0-9a-fA-F]{6}").matches(color)) { invalidData }
        }
        for (purchase in rows(state, "purchaseCandidates")) {
            val amount = purchase.opt("amount")
            val month = string(purchase, "month")
            require(purchase.opt("title") is String && purchase.opt("categoryId") is String && actualNumber(amount) &&
                (amount as Number).toDouble() in 1.0..maxSafeInteger && amount.toDouble() % 1 == 0.0 &&
                month != null && Regex("\\d{4}-(0[1-9]|1[0-2])").matches(month)) { invalidData }
            if (!purchase.isNull("foreignPrice")) {
                val price = purchase.optJSONObject("foreignPrice") ?: throw IllegalArgumentException(invalidData)
                require(string(price, "currency") in setOf("USD", "EUR", "GBP", "AUD")) { invalidData }
                require(listOf("amount", "yenPerUnit", "feeJPY").all { actualNumber(price.opt(it)) }) { invalidData }
                val units = price.getDouble("amount")
                val rate = price.getDouble("yenPerUnit")
                val fee = price.getDouble("feeJPY")
                require(units > 0 && rate > 0 && fee in 0.0..maxSafeInteger && fee % 1 == 0.0) { invalidData }
                val subtotal = units * rate
                val whole = floor(subtotal)
                val rounded = whole + if (subtotal - whole >= 0.5) 1.0 else 0.0
                val total = rounded + fee
                require(total in 1.0..maxSafeInteger && total % 1 == 0.0) { invalidData }
                purchase.put("amount", total.toLong())
            }
        }
        return state
    }

    private fun standardCategories(): List<JSONObject> = categoryTable.map(::standardCategory)

    private fun standardCategory(row: List<String>): JSONObject =
        JSONObject().put("id", row[0]).put("name", row[1]).put("type", row[2]).put("color", row[3]).apply {
            if (row.size > 4) put("defaultAccountingSubject", row[4])
        }

    private val categoryTable = listOf(
        listOf("food", "食費", "expense", "#0F766E", "福利厚生費"),
        listOf("dining", "外食・カフェ・会議", "expense", "#0284C7", "会議費"),
        listOf("daily", "日用品・消耗品", "expense", "#4F46E5", "消耗品費"),
        listOf("housing", "住居費・家賃", "expense", "#334155", "地代家賃"),
        listOf("utilities", "水道・光熱・通信", "expense", "#D97706", "通信費"),
        listOf("transport", "交通費・移動", "expense", "#059669", "旅費交通費"),
        listOf("hobby", "趣味・娯楽・交際", "expense", "#7C3AED", "接待交際費"),
        listOf("clothing", "衣服・美容", "expense", "#DB2777", "雑費"),
        listOf("medical", "医療・保険", "expense", "#DC2626", "損害保険料"),
        listOf("education", "書籍・ソフト・研修", "expense", "#2563EB", "新聞図書費"),
        listOf("business_ops", "業務委託・広告・手数料", "expense", "#0D9488", "支払手数料"),
        listOf("other_expense", "その他支出", "expense", "#64748B", "雑費"),
        listOf("salary", "給与・賞与", "income", "#059669"),
        listOf("side_income", "事業・フリーランス売上", "income", "#0F766E"),
        listOf("misc_income", "雑収入・ポイント・ギフト", "income", "#D97706"),
        listOf("investment_income", "配当・利息・売却益", "income", "#0284C7"),
        listOf("other_income", "臨時収入・その他", "income", "#64748B"),
        listOf("transfer", "口座振替", "transfer", "#475569"),
    )
}
