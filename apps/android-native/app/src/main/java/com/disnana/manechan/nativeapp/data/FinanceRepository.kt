package com.disnana.manechan.nativeapp.data

import android.content.ContentValues
import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.Closeable
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.time.Instant
import java.util.UUID

class FinanceConflictException : IllegalStateException("家計データが更新されました。画面を開き直してください。")

internal class MonemyPreview(
    private val repositoryToken: Any,
    private val generation: String?,
    private val source: JSONObject,
    private val rows: List<MonemyRow>,
    internal val accountId: String,
    summary: MonemyPlan,
) {
    val added = summary.added
    val duplicates = summary.duplicates
    val income = summary.income
    val expense = summary.expense
    val startDate = summary.startDate
    val endDate = summary.endDate

    internal fun planFor(
        token: Any, activeGeneration: String?, current: JSONObject, matches: (JSONObject, JSONObject) -> Boolean,
    ): MonemyPlan {
        if (token !== repositoryToken || generation != activeGeneration || !matches(source, current)) {
            throw FinanceConflictException()
        }
        return MonemyImport.plan(current, rows, accountId)
    }
}

/**
 * Local storage for the existing dmm-finance.db. Call off the UI thread. Access to
 * the ledger and its indexes uses the same transaction, including legacy migration.
 */
class FinanceRepository(context: Context) : Closeable {
    private val directory = File(context.applicationContext.filesDir, "SQLite")
    private val database = FinanceOpenHelper(context.applicationContext, File(directory, "dmm-finance.db"))
    private val monemyToken = Any()

    @Synchronized
    fun load(): JSONObject = transaction { db ->
        loadOrCreate(db).state
    }

    @Synchronized
    fun upsertTransaction(transaction: JSONObject, expected: JSONObject? = null): JSONObject =
        applyTransactions(listOf(transaction), expected)

    /** Preserves the caller's order when adding several rows. Existing rows retain their positions. */
    @Synchronized
    fun upsertTransactions(transactions: List<JSONObject>): JSONObject = applyTransactions(transactions)

    @Synchronized
    internal fun postReceiptExpenses(
        rows: List<JSONObject>,
        sourceId: String,
        expectedAccount: JSONObject,
        expectedLedger: JSONObject,
        expectedCategories: List<JSONObject>,
    ): JSONObject = transaction { db ->
        val snapshot = loadOrCreate(db)
        val accountId = expectedAccount.getString("id")
        val ledgerId = expectedLedger.getString("id")
        val categories = FinanceDomain.categories(snapshot.state, "expense").associateBy { it.getString("id") }
        val categoryIds = expectedCategories.map { it.getString("id") }.toSet()
        val accounts = accounts(snapshot.state)
        val account = accounts[accountId]
        val ledger = FinanceDomain.ledgers(snapshot.state).firstOrNull { it.getString("id") == ledgerId }
        if (snapshot.transactions.any { it.data.getString("id").startsWith("${sourceId}_") }) {
            throw ReceiptExpenseAlreadyPostedException()
        }
        if (!sameJson(account, expectedAccount) || !sameJson(ledger, expectedLedger) ||
            expectedCategories.any { !sameJson(categories[it.getString("id")], it) }
        ) throw FinanceConflictException()
        if (account?.optString("type") == "debit" &&
            accounts[account.optString("linkedBankAccountId")]?.optString("type") != "bank"
        ) throw FinanceConflictException()
        require(rows.isNotEmpty() && rows.withIndex().all { (index, row) ->
            row.getString("id") == "${sourceId}_$index" && row.getString("type") == "expense" &&
                row.getString("accountId") == accountId && row.getString("ledgerId") == ledgerId &&
                row.getString("categoryId") in categoryIds
        }) { FinanceDomain.invalidData }
        writeTransactionChanges(db, snapshot, rows)
    }

    private fun applyTransactions(transactions: List<JSONObject>, expected: JSONObject? = null): JSONObject = transaction { db ->
        writeTransactionChanges(db, loadOrCreate(db), transactions, expected)
    }

    private fun writeTransactionChanges(
        db: SQLiteDatabase, snapshot: Snapshot, transactions: List<JSONObject>,
        expected: JSONObject? = null, validateExisting: Boolean = true, monemyAccountId: String? = null,
    ): JSONObject {
        val entries = if (transactions.size > 1) snapshot.transactions.associateBy { it.data.getString("id") } else null
        if (expected != null && transactions.none { FinanceDomain.string(it, "id") == expected.optString("id") }) {
            throw FinanceConflictException()
        }
        val seen = hashSetOf<String>()
        val changes = transactions.map { patch ->
            require(!patch.has("id") || FinanceDomain.string(patch, "id") != null) { FinanceDomain.invalidData }
            val id = FinanceDomain.string(patch, "id") ?: freshId("tx")
            require(seen.add(id)) { "取引IDが重複しています。" }
            val original = if (entries == null) {
                snapshot.transactions.firstOrNull { it.data.getString("id") == id }
            } else {
                entries[id]
            }
            if (!sameJson(original?.data, expected?.takeIf { it.optString("id") == id })) throw FinanceConflictException()
            val row = merged(original?.data ?: JSONObject(), patch, clearedFields = transactionOptionalFields).put("id", id)
            if (!row.has("categoryId")) row.put("categoryId", when (row.optString("type")) {
                "income" -> "other_income"
                "transfer" -> "transfer"
                else -> "other_expense"
            })
            if (row.optString("type") != "transfer") row.remove("toAccountId")
            when {
                monemyAccountId != null -> {
                    check(original == null)
                    FinanceDomain.requireMonemyTransaction(row, monemyAccountId)
                }
                original == null || validateExisting -> FinanceDomain.requireUserTransaction(row, snapshot.state)
                else -> FinanceDomain.requireStoredTransaction(row)
            }
            row to original?.position
        }
        val newCount = changes.count { (_, previous) -> previous == null }
        val first = snapshot.transactions.firstOrNull()?.position ?: 0.0
        val rebalance = newCount > 0 && (first - newCount >= first || first - newCount + 1 == first - newCount)
        if (rebalance) {
            for ((index, item) in snapshot.transactions.withIndex()) {
                db.execSQL("UPDATE finance_transactions SET position = ? WHERE id = ?", arrayOf(index, item.data.getString("id")))
            }
        }
        val rebalanced = if (rebalance) snapshot.transactions.mapIndexed { index, row -> row.data.getString("id") to index }.toMap() else emptyMap()
        var prepend = (if (rebalance) 0.0 else first) - newCount
        val accounts = accounts(snapshot.state)
        val ledgers = FinanceDomain.ledgers(snapshot.state)
        for ((row, previous) in changes) {
            val position = rebalanced[row.getString("id")]?.toDouble() ?: previous ?: prepend++
            val ledgerId = FinanceDomain.transactionLedger(row, accounts, ledgers).getString("id")
            writeTransaction(db, row, ledgerId, position)
        }
        val updated = changes.associate { (row, _) -> row.getString("id") to row }
        val savedRows = JSONArray()
        for ((row, previous) in changes) {
            if (previous == null) savedRows.put(row)
        }
        for (row in snapshot.transactions) {
            savedRows.put(updated[row.data.getString("id")] ?: row.data)
        }
        return snapshot.state.put("transactions", savedRows)
    }

    @Synchronized
    internal fun previewMonemy(rows: List<MonemyRow>, accountId: String): MonemyPreview = transaction { db ->
        val snapshot = loadOrCreate(db).state
        val validatedRows = rows.toList()
        val plan = MonemyImport.plan(snapshot, validatedRows, accountId)
        MonemyPreview(monemyToken, readAttachmentGeneration(db), snapshot, validatedRows, accountId, plan)
    }

    /** The approved snapshot and attachment generation must still match when the write lock is held. */
    @Synchronized
    internal fun applyMonemy(preview: MonemyPreview): JSONObject = transaction { db ->
        val snapshot = loadOrCreate(db)
        val plan = preview.planFor(monemyToken, readAttachmentGeneration(db), snapshot.state, ::sameJson)
        if (plan.added == 0) return@transaction snapshot.state

        val meta = merged(JSONObject(), snapshot.state, excluded = "transactions")
            .put("customCategories", JSONArray(plan.customCategories)).put("transactions", JSONArray())
        val checkedMetadata = FinanceDomain.normalizeState(meta)
        val batch = "tx_monemy_${System.currentTimeMillis()}_${UUID.randomUUID().toString().replace("-", "")}"
        val additions = plan.transactions.mapIndexed { index, row -> row.put("id", "${batch}_$index") }
        val imported = writeTransactionChanges(db, snapshot, additions, monemyAccountId = preview.accountId)
        writeMetadata(db, checkedMetadata)
        checkedMetadata.put("transactions", imported.getJSONArray("transactions"))
    }

    /** Record the expense and close the purchase candidate in one write transaction. */
    @Synchronized
    fun recordPurchase(
        purchaseId: String, date: String, expectedState: JSONObject, accountId: String? = null,
    ): JSONObject = transaction { db ->
        val snapshot = loadOrCreate(db)
        val candidates = FinanceDomain.rows(snapshot.state, "purchaseCandidates")
        val candidate = candidates.firstOrNull { it.getString("id") == purchaseId }
            ?: throw FinanceConflictException()
        val expected = FinanceDomain.rows(expectedState, "purchaseCandidates").firstOrNull { it.getString("id") == purchaseId }
        if (!sameJson(candidate, expected)) throw FinanceConflictException()
        val status = FinanceDomain.string(candidate, "status") ?: "candidate"
        require(status == "candidate" || status == "confirmed") { "この購入はすでに処理されています。" }
        val account = accountId ?: FinanceDomain.string(candidate, "accountId")?.takeIf { status == "confirmed" }
            ?: throw IllegalArgumentException("支払い口座を確認してください。")
        val currentAccount = accounts(snapshot.state)[account]
        val expectedAccount = accounts(expectedState)[account]
        if (!sameJson(currentAccount, expectedAccount)) throw FinanceConflictException()
        require(currentAccount != null) { "支払い口座を確認してください。" }

        val expense = JSONObject().put("type", "expense").put("amount", candidate.get("amount"))
            .put("date", date).put("categoryId", candidate.getString("categoryId"))
            .put("accountId", account).put("title", candidate.getString("title"))
        FinanceDomain.string(candidate, "note")?.takeIf(String::isNotEmpty)?.let { expense.put("memo", it) }
        FinanceDomain.string(candidate, "ledgerId")?.let { expense.put("ledgerId", it) }
        val purchased = JSONObject(candidate.toString()).put("status", "purchased").put("purchasedAt", date)
        val state = writeTransactionChanges(db, snapshot, listOf(expense))
        state.put("purchaseCandidates", JSONArray(candidates.map { if (it === candidate) purchased else it }))
        writeMetadata(db, state)
        state
    }

    /** Settle an advance and prepend the linked income in the same SQLite transaction. */
    @Synchronized
    fun reimburseAdvance(
        advanceId: String, accountId: String, date: String, expectedState: JSONObject,
    ): JSONObject = transaction { db ->
        val snapshot = loadOrCreate(db)
        val old = snapshot.transactions.firstOrNull { it.data.getString("id") == advanceId }?.data
            ?: throw FinanceConflictException()
        val expected = FinanceDomain.rows(expectedState, "transactions").firstOrNull { it.getString("id") == advanceId }
        if (!sameJson(old, expected)) throw FinanceConflictException()
        val advance = old.optJSONObject("advance")
        require(old.getString("type") == "expense" && advance != null &&
            (advance.isNull("reimbursedAt") || advance.optString("reimbursedAt").isEmpty())) {
            "この立替は回収できる状態ではありません。"
        }
        val currentAccounts = accounts(snapshot.state)
        val currentAccount = currentAccounts[accountId]
        if (!sameJson(currentAccount, accounts(expectedState)[accountId])) throw FinanceConflictException()
        require(currentAccount != null) { "回収先の口座を確認してください。" }
        val ledgerId = FinanceDomain.transactionLedger(old, currentAccounts, FinanceDomain.ledgers(snapshot.state)).getString("id")
        val incomeId = freshId("tx")
        val income = JSONObject().put("id", incomeId).put("type", "income").put("amount", old.get("amount"))
            .put("date", date).put("categoryId", "other_income").put("accountId", accountId)
            .put("title", "立替の回収: ${old.getString("title")}").put("scope", "personal")
            .put("ledgerId", ledgerId).put("reimbursementOf", advanceId)
        FinanceDomain.string(advance, "for")?.takeIf(String::isNotEmpty)?.let { income.put("memo", "${it}から") }
        val settlement = JSONObject(advance.toString()).put("reimbursedAt", date).put("reimbursementTxId", incomeId)
        val settled = JSONObject(old.toString()).put("advance", settlement)
        writeTransactionChanges(db, snapshot, listOf(income, settled), expected = old, validateExisting = false)
    }

    @Synchronized
    fun deleteTransaction(id: String, expected: JSONObject? = null): JSONObject = transaction { db ->
        val snapshot = loadOrCreate(db)
        if (expected != null && !sameJson(snapshot.transactions.firstOrNull { it.data.getString("id") == id }?.data, expected)) {
            throw FinanceConflictException()
        }
        db.delete("finance_transactions", "id = ?", arrayOf(id))
        val remaining = snapshot.transactions.map { it.data }.filter { it.getString("id") != id }
        snapshot.state.put("transactions", JSONArray(remaining))
    }

    /** Updates account/ledger/budget or other metadata keys without replaying stale transactions. */
    @Synchronized
    fun saveMetadata(patch: JSONObject, expectedState: JSONObject? = null): JSONObject = transaction { db ->
        val previous = loadOrCreate(db)
        if (expectedState != null && patch.keys().asSequence().any { key ->
                key != "transactions" && !sameJson(previous.state.opt(key), expectedState.opt(key))
            }) throw FinanceConflictException()
        // readSnapshot has already validated the stored rows inside this transaction.
        val metadata = metadataOf(previous.state)
        for (key in patch.keys()) {
            if (key != "transactions") metadata.put(key, patch.get(key))
        }
        val state = FinanceDomain.normalizeState(metadata.put("transactions", JSONArray()))
            .put("transactions", previous.state.getJSONArray("transactions"))
        val ownershipChanged = !sameJson(previous.state.opt("accounts"), state.opt("accounts")) ||
            !sameJson(previous.state.opt("ledgers"), state.opt("ledgers"))
        if (ownershipChanged) writeMetadataAndReindex(db, previous, state) else writeMetadata(db, state)
        state
    }

    @Synchronized
    fun updateLedger(ledgerId: String, changes: JSONObject, expectedState: JSONObject): JSONObject = transaction { db ->
        val previous = loadOrCreate(db)
        requireCurrentLedgers(previous.state, expectedState)
        if (FinanceDomain.ledgers(previous.state).none { it.getString("id") == ledgerId }) throw FinanceConflictException()
        val updated = FinanceDomain.updateLedger(previous.state, ledgerId, changes)
        val checked = FinanceDomain.normalizeState(updated)
        // A rename or appearance update preserves ID and kind, so ownership indexes stay valid.
        writeMetadata(db, checked)
        checked
    }

    /** Merge account and transaction ownership and scoped plans in one SQLite transaction. */
    @Synchronized
    fun deleteLedger(ledgerId: String, destinationId: String, expectedState: JSONObject): JSONObject = transaction { db ->
        val previous = loadOrCreate(db)
        requireCurrentLedgers(previous.state, expectedState)
        val moved = FinanceDomain.removeLedger(previous.state, ledgerId, destinationId)
        if (moved === previous.state) return@transaction previous.state
        val checked = FinanceDomain.normalizeState(moved)
        // This does not replace any primary keys or rotate the attachment generation.
        writeMetadataAndReindex(db, previous, checked)
        checked
    }

    private fun requireCurrentLedgers(current: JSONObject, expected: JSONObject) {
        if (!sameJson(JSONArray(FinanceDomain.ledgers(current)), JSONArray(FinanceDomain.ledgers(expected)))) {
            throw FinanceConflictException()
        }
    }

    /** Apply a category override and its visibility together, without rebuilding unrelated indexes. */
    @Synchronized
    fun saveCategory(category: JSONObject, hidden: Boolean, expectedState: JSONObject): JSONObject = transaction { db ->
        val snapshot = loadOrCreate(db).state
        if (!sameJson(snapshot.opt("customCategories"), expectedState.opt("customCategories")) ||
            !sameJson(snapshot.opt("hiddenCategoryIds"), expectedState.opt("hiddenCategoryIds"))) {
            throw FinanceConflictException()
        }
        require(!category.has("id") || FinanceDomain.string(category, "id") != null) { FinanceDomain.invalidData }
        val id = FinanceDomain.string(category, "id") ?: freshId("custom")
        val replacement = JSONObject(category.toString()).put("id", id)
        val categories = FinanceDomain.rows(snapshot, "customCategories")
        val updated = if (categories.any { it.getString("id") == id }) {
            categories.map { if (it.getString("id") == id) replacement else it }
        } else categories + replacement
        val hiddenIds = snapshot.optJSONArray("hiddenCategoryIds")?.let { values ->
            (0 until values.length()).mapTo(linkedSetOf()) { values.getString(it) }
        } ?: linkedSetOf()
        if (hidden) hiddenIds.add(id) else hiddenIds.remove(id)
        snapshot.put("customCategories", JSONArray(updated)).put("hiddenCategoryIds", JSONArray(hiddenIds))
        val checked = FinanceDomain.normalizeState(snapshot)
        writeMetadata(db, checked)
        checked
    }

    @Synchronized
    fun setCategoryOrder(type: String, ids: List<String>, expectedState: JSONObject): JSONObject = transaction { db ->
        require(type == "expense" || type == "income") { FinanceDomain.invalidData }
        val snapshot = loadOrCreate(db).state
        val orders = snapshot.optJSONObject("categoryOrder") ?: JSONObject()
        if (!sameJson(orders.opt(type), expectedState.optJSONObject("categoryOrder")?.opt(type))) {
            throw FinanceConflictException()
        }
        orders.put(type, JSONArray(ids.distinct()))
        snapshot.put("categoryOrder", orders)
        writeMetadata(db, snapshot)
        snapshot
    }

    @Synchronized
    fun reorderAccounts(ids: List<String>, expectedIds: List<String>): JSONObject = transaction { db ->
        val snapshot = loadOrCreate(db).state
        val existing = FinanceDomain.rows(snapshot, "accounts")
        val currentIds = existing.map { it.getString("id") }
        if (currentIds != expectedIds) throw FinanceConflictException()
        require(ids.size == currentIds.size && ids.toSet() == currentIds.toSet()) { FinanceDomain.invalidData }
        if (ids == currentIds) return@transaction snapshot
        val byId = existing.associateBy { it.getString("id") }
        snapshot.put("accounts", JSONArray(ids.map(byId::getValue)))
        writeMetadata(db, snapshot)
        snapshot
    }

    @Synchronized
    fun reorderLedgers(ids: List<String>, expectedIds: List<String>): JSONObject = transaction { db ->
        val snapshot = loadOrCreate(db).state
        val currentIds = FinanceDomain.orderedLedgers(snapshot).map { it.getString("id") }
        if (currentIds != expectedIds) throw FinanceConflictException()
        require(ids.size == currentIds.size && ids.toSet() == currentIds.toSet()) { FinanceDomain.invalidData }
        if (ids == currentIds) return@transaction snapshot
        snapshot.put("ledgerOrder", JSONArray(ids))
        writeMetadata(db, snapshot)
        snapshot
    }

    @Synchronized
    fun upsertAccount(account: JSONObject, expected: JSONObject? = null): JSONObject = transaction { db ->
        val previous = loadOrCreate(db)
        require(!account.has("id") || FinanceDomain.string(account, "id") != null) { FinanceDomain.invalidData }
        val id = FinanceDomain.string(account, "id") ?: freshId("acc")
        require(id.isNotBlank()) { "口座IDを確認してください。" }
        val before = FinanceDomain.rows(previous.state, "accounts")
        val existing = before.firstOrNull { it.getString("id") == id }
        if (!sameJson(existing, expected)) throw FinanceConflictException()
        val value = merged(existing ?: JSONObject(), account, clearedFields = accountOptionalFields).put("id", id)
        require(FinanceDomain.string(value, "name")?.isNotBlank() == true) { "口座名を入力してください。" }
        val nextAccounts = if (existing == null) before + value else before.map { if (it === existing) value else it }
        val state = JSONObject(previous.state.toString()).put("accounts", JSONArray(nextAccounts))
        if (FinanceDomain.string(account, "ledgerId")?.isNotEmpty() == true) {
            val oldLedgers = FinanceDomain.ledgers(previous.state)
            val oldAccounts = accounts(previous.state)
            for (row in FinanceDomain.rows(state, "transactions")) {
                if (row.getString("accountId") == id && FinanceDomain.string(row, "ledgerId").isNullOrEmpty()) {
                    row.put("ledgerId", FinanceDomain.transactionLedger(row, oldAccounts, oldLedgers).getString("id"))
                }
            }
        }
        val checked = FinanceDomain.normalizeState(state)
        writeMetadataAndReindex(db, previous, checked)
        checked
    }

    /** The UI check is advisory. Protect both ends of a transfer inside the write transaction. */
    @Synchronized
    fun deleteAccount(id: String, expected: JSONObject? = null): JSONObject = transaction { db ->
        val previous = loadOrCreate(db)
        val accounts = FinanceDomain.rows(previous.state, "accounts")
        if (expected != null && !sameJson(accounts.firstOrNull { it.getString("id") == id }, expected)) {
            throw FinanceConflictException()
        }
        require(previous.transactions.none { row ->
            row.data.getString("accountId") == id || FinanceDomain.string(row.data, "toAccountId") == id
        }) { "取引が記録されている口座は削除できません。" }
        val remaining = accounts.filter { it.getString("id") != id }
        val state = JSONObject(previous.state.toString()).put("accounts", JSONArray(remaining))
        writeMetadataAndReindex(db, previous, state)
        state
    }

    @Synchronized
    fun listTransactions(from: String, until: String, ledgerId: String? = null): List<JSONObject> = transaction { db ->
        ensureInitialized(db)
        if (ledgerId == null) queryRows(db,
            "SELECT id, $inlineJson FROM finance_transactions WHERE date >= ? AND date < ? ORDER BY date DESC, position",
            arrayOf(from, until),
        ) else queryRows(db,
            "SELECT id, $inlineJson FROM finance_transactions WHERE ledger_id = ? AND date >= ? AND date < ? ORDER BY date DESC, position",
            arrayOf(ledgerId, from, until),
        )
    }

    @Synchronized
    fun listByAccount(accountId: String, from: String, until: String): List<JSONObject> = transaction { db ->
        ensureInitialized(db)
        queryRows(db, """
            SELECT id, $inlineJson FROM (
                SELECT id, data, date, position FROM finance_transactions WHERE account_id = ? AND date >= ? AND date < ?
                UNION ALL
                SELECT id, data, date, position FROM finance_transactions
                  WHERE destination_id = ? AND date >= ? AND date < ? AND account_id <> ?
            ) ORDER BY date DESC, position
        """.trimIndent(), arrayOf(accountId, from, until, accountId, from, until, accountId))
    }

    @Synchronized
    fun exportBackup(destination: OutputStream) {
        val state = load()
        val document = JSONObject().put("format", backupFormat).put("version", schemaVersion)
            .put("createdAt", Instant.now().toString()).put("state", state)
        val encoded = document.toString().toByteArray(Charsets.UTF_8)
        require(encoded.size <= maxBackupBytes) { backupTooLarge }
        destination.write(encoded)
        destination.flush()
    }

    /** Validate and show the result to the user before calling restoreState. */
    fun readBackup(source: InputStream): JSONObject = parseStateDocument(readBounded(source))

    /** A missing generation identifies the original Expo attachment directory. */
    @Synchronized
    fun attachmentGeneration(): String? = transaction(work = ::readAttachmentGeneration)

    @Synchronized
    internal fun retiredAttachmentGenerations(): List<String> = transaction { db ->
        val active = readAttachmentGeneration(db)
        if (active == null || !hasAttachmentRetirementQueue(db)) return@transaction emptyList()
        db.rawQuery(
            "SELECT generation FROM native_attachment_retirement WHERE generation <> ? ORDER BY rowid LIMIT 4",
            arrayOf(active),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0).also { check(generationPattern.matches(it)) { corrupt } })
            }
        }
    }

    @Synchronized
    internal fun canReclaimAttachments(generation: String): Boolean = transaction { db ->
        canReclaimAttachments(db, generation)
    }

    @Synchronized
    internal fun finishAttachmentReclamation(generation: String, removed: Boolean): Unit = transaction { db ->
        if (canReclaimAttachments(db, generation)) {
            db.delete("native_attachment_retirement", "generation = ?", arrayOf(generation))
            if (!removed) db.execSQL("INSERT INTO native_attachment_retirement VALUES (?)", arrayOf(generation))
        }
    }

    @Synchronized
    fun <T> withAttachmentOwner(expectedGeneration: String?, transactionId: String, block: () -> T): T =
        transaction { db ->
            if (readAttachmentGeneration(db) != expectedGeneration) throw FinanceConflictException()
            ensureInitialized(db)
            val exists = db.rawQuery("SELECT 1 FROM finance_transactions WHERE id = ?", arrayOf(transactionId))
                .use { it.moveToFirst() }
            check(exists) { "取引が見つかりません。" }
            block()
        }

    /**
     * Hold the ledger's write lock while an attachment operation checks its namespace
     * and live transaction IDs. The callback must not call the repository.
     */
    @Synchronized
    fun <T> withAttachments(expectedGeneration: String?, block: (Set<String>) -> T): T = transaction { db ->
        if (readAttachmentGeneration(db) != expectedGeneration) throw FinanceConflictException()
        ensureInitialized(db)
        val liveIds = db.rawQuery("SELECT id FROM finance_transactions", null).use { cursor ->
            buildSet {
                while (cursor.moveToNext()) add(cursor.getString(0))
            }
        }
        block(liveIds)
    }

    @Synchronized
    fun restoreBackup(source: InputStream): JSONObject = restoreState(readBackup(source))

    fun restoreState(state: JSONObject): JSONObject = restoreState(state, null)

    @Synchronized
    internal fun restoreState(state: JSONObject, trace: ((String) -> Unit)?): JSONObject {
        trace?.invoke("repository_entered")
        val checked = FinanceDomain.normalizeState(state)
        trace?.invoke("normalized")
        return transaction(trace) { db ->
            val healthy = db.rawQuery("PRAGMA quick_check(1)", null).use { it.moveToFirst() && it.getString(0) == "ok" }
            check(healthy) { corrupt }
            trace?.invoke("integrity_checked")
            replaceContents(db, checked, trace)
            rotateAttachmentGeneration(db)
            trace?.invoke("generation_rotated")
            checked
        }
    }

    @Synchronized
    fun reset(): JSONObject = restoreState(FinanceDomain.emptyState())

    @Synchronized
    override fun close() = database.close()

    /** Read-only access to the Expo kv-store. A present but unreadable value blocks migration. */
    private fun legacySnapshot(): JSONObject? {
        val file = File(directory, "ExpoSQLiteStorage")
        if (!file.exists()) return null
        return SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY, preserveCorruptFile).use { db ->
            val hasStorage = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'storage'", null)
                .use { it.moveToFirst() }
            if (!hasStorage) return@use null
            for (key in legacyKeys) {
                val value = readStoredText(db, "storage", "value", "key", key) ?: continue
                return@use FinanceDomain.normalizeState(parseJsonObject(value))
            }
            null
        }
    }

    private fun loadOrCreate(db: SQLiteDatabase): Snapshot {
        readSnapshot(db)?.let { return it }
        replaceContents(db, legacySnapshot() ?: FinanceDomain.emptyState())
        return readSnapshot(db) ?: error(corrupt)
    }

    private fun ensureInitialized(db: SQLiteDatabase) {
        val exists = db.rawQuery("SELECT 1 FROM finance_snapshot WHERE singleton = 1", null).use { it.moveToFirst() }
        if (!exists) loadOrCreate(db)
    }

    private fun readAttachmentGeneration(db: SQLiteDatabase): String? {
        val hasGeneration = db.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'native_attachment_generation'", null,
        ).use { it.moveToFirst() }
        if (!hasGeneration) return null
        return db.rawQuery("SELECT singleton, generation FROM native_attachment_generation LIMIT 2", null).use { cursor ->
            check(cursor.moveToFirst() && cursor.getInt(0) == 1) { corrupt }
            val generation = cursor.getString(1)
            check(generation != null && generationPattern.matches(generation) && !cursor.moveToNext()) { corrupt }
            generation
        }
    }

    private fun rotateAttachmentGeneration(db: SQLiteDatabase) {
        val previous = readAttachmentGeneration(db)
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS native_attachment_generation (
                singleton INTEGER PRIMARY KEY CHECK (singleton = 1),
                generation TEXT NOT NULL
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS native_attachment_retirement (generation TEXT NOT NULL UNIQUE)
        """.trimIndent())
        val next = generateSequence { UUID.randomUUID().toString() }.take(8)
            .first { it != previous && !attachmentRetirementContains(db, it) }
        if (previous != null) db.execSQL("INSERT INTO native_attachment_retirement VALUES (?)", arrayOf(previous))
        db.execSQL("INSERT OR REPLACE INTO native_attachment_generation VALUES (1, ?)", arrayOf(next))
    }

    private fun hasAttachmentRetirementQueue(db: SQLiteDatabase): Boolean = db.rawQuery(
        "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'native_attachment_retirement'", null,
    ).use { it.moveToFirst() }

    private fun attachmentRetirementContains(db: SQLiteDatabase, generation: String): Boolean = db.rawQuery(
        "SELECT 1 FROM native_attachment_retirement WHERE generation = ?", arrayOf(generation),
    ).use { it.moveToFirst() }

    private fun canReclaimAttachments(db: SQLiteDatabase, generation: String): Boolean {
        if (!generationPattern.matches(generation)) return false
        val active = readAttachmentGeneration(db) ?: return false
        return active != generation && hasAttachmentRetirementQueue(db) && attachmentRetirementContains(db, generation)
    }

    private fun readSnapshot(db: SQLiteDatabase): Snapshot? {
        val metadata = db.rawQuery("SELECT singleton, $inlineJson FROM finance_snapshot LIMIT 2", null).use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            check(cursor.getInt(0) == 1) { corrupt }
            val inline = cursor.getString(1)
            check(!cursor.moveToNext()) { corrupt }
            // Typical metadata fits in one cursor read. Large states retain bounded UTF-8 reads.
            val value = inline ?: readStoredText(db, "finance_snapshot", "data", "singleton", "1") ?: error(corrupt)
            val state = parseJsonObject(value)
            check(!state.has("transactions")) { corrupt }
            FinanceDomain.normalizeState(state.put("transactions", JSONArray()))
        }
        val rows = db.rawQuery(
            "SELECT id, date, ledger_id, account_id, destination_id, position, $inlineJson FROM finance_transactions ORDER BY position",
            null,
        )
            .use { cursor ->
                val entries = ArrayList<Row>()
                val ids = hashSetOf<String>()
                val accountMap = metadata?.let(::accounts).orEmpty()
                val ledgers = metadata?.let(FinanceDomain::ledgers).orEmpty()
                var previousPosition: Double? = null
                while (cursor.moveToNext()) {
                    check(metadata != null) { corrupt }
                    val id = cursor.getString(0)
                    val value = if (cursor.isNull(6)) readStoredText(db, "finance_transactions", "data", "id", id) else cursor.getString(6)
                    val row = parseJsonObject(value ?: error(corrupt))
                    FinanceDomain.requireStoredTransaction(row)
                    val position = cursor.getDouble(5)
                    val ledgerId = cursor.getString(2)
                    check(ids.add(row.getString("id")) && row.getString("id") == cursor.getString(0) &&
                        row.getString("date") == cursor.getString(1) && row.getString("accountId") == cursor.getString(3) &&
                        FinanceDomain.string(row, "toAccountId") == if (cursor.isNull(4)) null else cursor.getString(4)) {
                        corrupt
                    }
                    check(position.isFinite() && previousPosition != position &&
                        FinanceDomain.transactionLedger(row, accountMap, ledgers).getString("id") == ledgerId) { corrupt }
                    entries.add(Row(row, ledgerId, position))
                    previousPosition = position
                }
                entries
            }
        if (metadata == null) return null
        return Snapshot(metadata.put("transactions", JSONArray(rows.map { it.data })), rows)
    }

    private fun writeMetadataAndReindex(db: SQLiteDatabase, previous: Snapshot, state: JSONObject) {
        writeMetadata(db, state)
        val accounts = accounts(state)
        val ledgers = FinanceDomain.ledgers(state)
        val transactions = FinanceDomain.rows(state, "transactions").associateBy { it.getString("id") }
        for (row in previous.transactions) {
            val next = transactions.getValue(row.data.getString("id"))
            val ledger = FinanceDomain.transactionLedger(next, accounts, ledgers).getString("id")
            if (ledger != row.ledgerId || (next !== row.data && next.toString() != row.data.toString())) {
                writeTransaction(db, next, ledger, row.position)
            }
        }
    }

    private fun replaceContents(db: SQLiteDatabase, state: JSONObject, trace: ((String) -> Unit)? = null) {
        val accountMap = accounts(state)
        val ledgers = FinanceDomain.ledgers(state)
        db.delete("finance_transactions", null, null)
        db.delete("finance_snapshot", null, null)
        writeMetadata(db, state)
        trace?.invoke("metadata_replaced")
        for ((position, row) in FinanceDomain.rows(state, "transactions").withIndex()) {
            val ledger = FinanceDomain.transactionLedger(row, accountMap, ledgers).getString("id")
            writeTransaction(db, row, ledger, position.toDouble())
        }
        trace?.invoke("rows_inserted")
    }

    private fun writeMetadata(db: SQLiteDatabase, state: JSONObject) {
        val values = ContentValues().apply {
            put("singleton", 1)
            put("data", boundedJson(metadataOf(state)))
        }
        check(db.insertWithOnConflict("finance_snapshot", null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L) { corrupt }
    }

    private fun writeTransaction(db: SQLiteDatabase, row: JSONObject, ledgerId: String, position: Double) {
        val values = ContentValues().apply {
            put("id", boundedIndexText(row.getString("id")))
            put("date", boundedIndexText(row.getString("date")))
            put("ledger_id", boundedIndexText(ledgerId))
            put("account_id", boundedIndexText(row.getString("accountId")))
            put("destination_id", boundedIndexText(FinanceDomain.string(row, "toAccountId")))
            put("position", position)
            put("data", boundedJson(row))
        }
        check(db.insertWithOnConflict("finance_transactions", null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L) { corrupt }
    }

    private fun queryRows(db: SQLiteDatabase, query: String, args: Array<String>): List<JSONObject> =
        db.rawQuery(query, args).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val value = if (cursor.isNull(1)) {
                        readStoredText(db, "finance_transactions", "data", "id", cursor.getString(0))
                    } else cursor.getString(1)
                    add(parseJsonObject(value ?: error(corrupt)).also(FinanceDomain::requireStoredTransaction))
                }
            }
        }

    private inline fun <T> transaction(
        noinline trace: ((String) -> Unit)? = null, work: (SQLiteDatabase) -> T,
    ): T {
        if (!directory.isDirectory) check(directory.mkdirs() || directory.isDirectory) { "家計データの保存先を作成できませんでした。" }
        val db = database.writableDatabase
        trace?.invoke("database_opened")
        db.beginTransactionNonExclusive()
        try {
            trace?.invoke("transaction_started")
            checkLayout(db)
            trace?.invoke("layout_checked")
            val result = work(db)
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
            trace?.invoke("transaction_ended")
        }
    }

    private data class Row(val data: JSONObject, val ledgerId: String, val position: Double)
    private data class Snapshot(val state: JSONObject, val transactions: List<Row>)

    private class FinanceOpenHelper(context: Context, path: File) :
        SQLiteOpenHelper(context, path.absolutePath, null, schemaVersion, preserveCorruptFile) {
        override fun onCreate(db: SQLiteDatabase) {
            val tableExists = db.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE name NOT GLOB 'sqlite_*' AND name <> 'android_metadata' LIMIT 1", null,
            ).use { it.moveToFirst() }
            check(!tableExists) { unsupported }
            schema.forEach { db.execSQL(it) }
        }

        override fun onOpen(db: SQLiteDatabase) {
            super.onOpen(db)
            if (!db.isReadOnly) {
                checkLayout(db)
                // Existing v1 databases can add this index without rewriting any finance rows.
                db.execSQL("CREATE INDEX IF NOT EXISTS finance_tx_position ON finance_transactions(position)")
            }
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error(unsupported)
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error(unsupported)
    }

    companion object {
        private const val schemaVersion = 1
        private const val backupFormat = "dmm-finance-backup"
        private const val maxBackupBytes = 64 * 1024 * 1024
        private const val storedTextChunkBytes = 128 * 1024
        private const val inlineJson = "CASE WHEN length(CAST(data AS BLOB)) <= $storedTextChunkBytes THEN data END"
        private const val backupTooLarge = "バックアップが64 MiBを超えています。"
        private const val corrupt = "保存されている家計データを読み取れません。"
        private const val unsupported = "このバージョンの家計データを開けません。"
        private val legacyKeys = listOf("kakeibo_finance_state_v3", "kakeibo_finance_state_v2", "kakeibo_finance_state_v1")
        private val generationPattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val transactionOptionalFields = setOf(
            "toAccountId", "memo", "recurringId", "monemySource", "transferFee", "pointUsed", "scope", "ledgerId",
            "businessRatio", "accountingSubject", "counterparty", "receiptMethod", "incomeTaxCategory", "withholdingTax",
            "isPrepayment", "targetBillingMonth", "foreignCurrency", "foreignGrossAmount", "fxRate", "platformTransferFee",
            "fxConversionFee", "netJpyAmount", "settlementGroupId", "advance", "reimbursementOf",
        )
        private val accountOptionalFields = setOf(
            "usageScope", "ledgerId", "currency", "fxRateToJpy", "institution", "note", "closingDay", "paymentDay",
            "paymentMonthOffset", "paymentWarningDays", "confirmedBillings", "creditLimit", "linkedBankAccountId",
        )
        private val preserveCorruptFile = DatabaseErrorHandler { /* Keep the original database available for recovery. */ }
        private val schema = listOf(
            "CREATE TABLE finance_snapshot (singleton INTEGER PRIMARY KEY CHECK (singleton = 1), data TEXT NOT NULL)",
            """CREATE TABLE finance_transactions (
                id TEXT PRIMARY KEY, date TEXT NOT NULL, ledger_id TEXT NOT NULL, account_id TEXT NOT NULL,
                destination_id TEXT, position REAL NOT NULL, data TEXT NOT NULL
            )""".trimIndent(),
            "CREATE INDEX finance_tx_date ON finance_transactions(date DESC, position)",
            "CREATE INDEX finance_tx_ledger ON finance_transactions(ledger_id, date DESC, position)",
            "CREATE INDEX finance_tx_source ON finance_transactions(account_id, date DESC, position)",
            "CREATE INDEX finance_tx_destination ON finance_transactions(destination_id, date DESC, position)",
        )
        private val layouts = mapOf(
            "finance_snapshot" to listOf("singleton", "data"),
            "finance_transactions" to listOf("id", "date", "ledger_id", "account_id", "destination_id", "position", "data"),
        )

        private fun freshId(prefix: String) = "${prefix}_${UUID.randomUUID()}"
        private fun accounts(state: JSONObject) = FinanceDomain.rows(state, "accounts").associateBy { it.getString("id") }

        private fun metadataOf(state: JSONObject): JSONObject = JSONObject().apply {
            for (key in state.keys()) {
                if (key != "transactions") put(key, state.get(key))
            }
        }

        private fun sameJson(left: Any?, right: Any?): Boolean {
            if (left === right) return true
            if (left == null || right == null) return false
            return when (left) {
                is JSONObject -> right is JSONObject && left.length() == right.length() &&
                    left.keys().asSequence().all { right.has(it) && sameJson(left.opt(it), right.opt(it)) }
                is JSONArray -> right is JSONArray && left.length() == right.length() &&
                    (0 until left.length()).all { sameJson(left.opt(it), right.opt(it)) }
                is Number -> right is Number && left.toDouble() == right.toDouble()
                else -> left == right
            }
        }

        private fun checkLayout(db: SQLiteDatabase) {
            check(db.version == schemaVersion) { unsupported }
            for ((table, columns) in layouts) {
                db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
                    for ((index, name) in columns.withIndex()) {
                        check(cursor.moveToNext() && cursor.getString(1) == name && cursor.getInt(5) == if (index == 0) 1 else 0) {
                            unsupported
                        }
                    }
                    check(!cursor.moveToNext()) { unsupported }
                }
            }
        }

        private fun merged(
            base: JSONObject, patch: JSONObject, excluded: String? = null, clearedFields: Set<String> = emptySet(),
        ): JSONObject =
            JSONObject(base.toString()).apply {
                for (key in patch.keys()) {
                    if (key == excluded) continue
                    if (key in clearedFields && patch.isNull(key)) remove(key) else put(key, patch.get(key))
                }
            }

        private fun parseJsonObject(value: String): JSONObject {
            val tokener = JSONTokener(value)
            val decoded = tokener.nextValue()
            require(decoded is JSONObject && tokener.nextClean() == '\u0000') { FinanceDomain.invalidData }
            return decoded
        }

        private fun parseStateDocument(value: String): JSONObject {
            val document = parseJsonObject(value)
            if (!document.has("format")) return FinanceDomain.normalizeState(document)
            val version = document.opt("version") as? Number
            require(FinanceDomain.string(document, "format") == backupFormat && version?.toDouble() == schemaVersion.toDouble()) {
                "このバックアップ形式には対応していません。"
            }
            return FinanceDomain.normalizeState(document.optJSONObject("state") ?: throw IllegalArgumentException(FinanceDomain.invalidData))
        }

        /** CursorWindow cannot load a multi-MiB row. Read UTF-8 as bounded BLOB pieces. */
        private fun readStoredText(
            db: SQLiteDatabase, table: String, column: String, idColumn: String, id: String,
        ): String? {
            val length = db.rawQuery("SELECT length(CAST($column AS BLOB)) FROM $table WHERE $idColumn = ?", arrayOf(id))
                .use { cursor ->
                    if (!cursor.moveToFirst()) return null
                    check(!cursor.isNull(0)) { corrupt }
                    cursor.getLong(0)
                }
            require(length in 0..maxBackupBytes.toLong()) { backupTooLarge }
            if (length <= storedTextChunkBytes) {
                return db.rawQuery("SELECT $column FROM $table WHERE $idColumn = ?", arrayOf(id))
                    .use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else error(corrupt) }
            }
            val bytes = ByteArray(length.toInt())
            var offset = 0
            while (offset < bytes.size) {
                val expected = minOf(storedTextChunkBytes, bytes.size - offset)
                db.rawQuery(
                    "SELECT substr(CAST($column AS BLOB), ?, ?) FROM $table WHERE $idColumn = ?",
                    arrayOf((offset + 1).toString(), expected.toString(), id),
                ).use { cursor ->
                    check(cursor.moveToFirst() && !cursor.isNull(0)) { corrupt }
                    val chunk = cursor.getBlob(0)
                    check(chunk.size == expected) { corrupt }
                    chunk.copyInto(bytes, offset)
                }
                offset += expected
            }
            return decodeUtf8(bytes)
        }

        private fun boundedJson(value: JSONObject): String = value.toString().also { json ->
            if (json.length > maxBackupBytes / 4) require(json.toByteArray(Charsets.UTF_8).size <= maxBackupBytes) { backupTooLarge }
        }

        private fun boundedIndexText(text: String?): String? = text.also {
            require(it == null || it.length <= 16 * 1024) { FinanceDomain.invalidData }
        }

        private fun utf8Decoder() = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)

        private fun decodeUtf8(bytes: ByteArray): String = utf8Decoder().decode(ByteBuffer.wrap(bytes)).toString()

        private fun readBounded(source: InputStream): String {
            val bounded = object : FilterInputStream(source) {
                private var remaining = maxBackupBytes

                override fun read(): Int = super.read().also { value ->
                    if (value >= 0) {
                        require(remaining > 0) { backupTooLarge }
                        remaining--
                    }
                }

                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    val count = super.read(bytes, offset, minOf(length, remaining + 1))
                    require(count <= remaining) { backupTooLarge }
                    if (count > 0) remaining -= count
                    return count
                }
            }
            val reader = InputStreamReader(bounded, utf8Decoder())
            val text = StringBuilder()
            val buffer = CharArray(8 * 1024)
            while (true) {
                val count = reader.read(buffer)
                if (count < 0) break
                text.append(buffer, 0, count)
            }
            return text.toString().removePrefix("\uFEFF")
        }
    }
}

internal class ReceiptExpenseAlreadyPostedException : IllegalStateException()
