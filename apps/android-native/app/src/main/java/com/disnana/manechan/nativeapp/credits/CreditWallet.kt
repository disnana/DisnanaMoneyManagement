package com.disnana.manechan.nativeapp.credits

import org.json.JSONArray
import org.json.JSONObject

private const val maxWireInteger = 9_007_199_254_740_991L
private const val maxTimestampMillis = 8_640_000_000_000_000L
private val cursorPattern = Regex("[A-Za-z0-9_-]{39,208}")

/** Implementations are bound to a single verified account for the life of this source. */
internal interface CreditWalletSource {
    val accountLabel: String
    val accountId: String
    val issuerNodeId: String
    suspend fun summary(): JSONObject
    suspend fun history(cursor: String): JSONObject
}

internal interface CreditWalletOwner {
    val creditWalletSource: CreditWalletSource
}

internal data class CreditLot(val amount: Long, val expiresAtMillis: Long?)

internal enum class CreditKind(val wireName: String) {
    Grant("grant"), Spend("spend"), Reverse("reverse"), Expire("expire"),
}

internal data class CreditActivity(
    val id: String,
    val atMillis: Long,
    val walletRevision: Long?,
    val kind: CreditKind,
    val amount: Long,
    val expiredLots: List<CreditLot>?,
)

internal data class CreditHistoryRow(val id: String, val atMillis: Long, val kind: CreditKind, val amount: Long)

internal data class CreditWallet(
    val availableCredits: Long,
    val lots: List<CreditLot>?,
    val expiredLots: List<CreditLot>?,
    val history: List<CreditActivity>?,
    val historyRevision: Long?,
    val historyCursor: String?,
    val historyThroughAtMillis: Long?,
) {
    /** Apply a load-more response only to the snapshot and cursor that initiated it. */
    fun appendPage(requestedCursor: String, body: JSONObject): CreditWallet {
        require(historyCursor == requestedCursor && history != null && historyRevision != null) {
            "Credit history changed before the page arrived"
        }
        val older = requireNotNull(readHistory(body.opt("items"))) { "Invalid credit history page" }
        val next = readCursor(body.opt("next_cursor"))
        val through = timestamp(body.opt("through_at_ms"))
        require((!body.has("next_cursor") || next != null) && (next == null || (next != requestedCursor && through != null))) {
            "Invalid credit history page"
        }
        val seen = history.mapTo(hashSetOf()) { it.kind to it.id }
        val additions = older.filter { (it.walletRevision ?: 0L) <= historyRevision && seen.add(it.kind to it.id) }
        return copy(history = history + additions, historyCursor = next, historyThroughAtMillis = through.takeIf { next != null })
    }

    fun displayHistory(): List<CreditHistoryRow> {
        val rows = mutableListOf<CreditHistoryRow>()
        val expiries = mutableMapOf<Long, Long>()
        fun groupExpiry(lots: List<CreditLot>) {
            for (lot in lots) {
                val at = lot.expiresAtMillis ?: continue
                if (at > 0L && lot.amount > 0L) {
                    expiries[at] = Math.addExact(expiries[at] ?: 0L, lot.amount)
                }
            }
        }
        groupExpiry(expiredLots.orEmpty())
        for (entry in history.orEmpty()) {
            val detailedExpiry = entry.expiredLots.orEmpty()
            if (entry.kind == CreditKind.Expire && detailedExpiry.any { (it.expiresAtMillis ?: 0L) > 0L && it.amount > 0L }) {
                groupExpiry(detailedExpiry)
            } else {
                rows += CreditHistoryRow("activity:${entry.kind.wireName}:${entry.id}", entry.atMillis, entry.kind, entry.amount)
            }
        }
        expiries.forEach { (at, amount) -> rows += CreditHistoryRow("expiry:$at", at, CreditKind.Expire, amount) }
        return rows.filter { historyThroughAtMillis == null || it.atMillis >= historyThroughAtMillis }
            .sortedWith(compareByDescending<CreditHistoryRow> { it.atMillis }.thenBy { it.id })
    }
}

internal fun readCreditWallet(body: JSONObject): CreditWallet {
    val available = requireNotNull(wireInteger(body.opt("available_credits"))) { "Invalid credit balance" }
    val revision = wireInteger(body.opt("history_revision"))
    val through = timestamp(body.opt("history_through_at_ms"))
    val cursor = if (revision != null && through != null) readCursor(body.opt("history_next_cursor")) else null
    return CreditWallet(
        available, readLots(body.opt("lots")), readLots(body.opt("expired_lots")), readHistory(body.opt("history")),
        revision, cursor, through.takeIf { cursor != null },
    )
}

private fun readLots(value: Any?): List<CreditLot>? = (value as? JSONArray)?.validRows { item ->
    val amount = wireInteger(item.opt("amount")) ?: return@validRows null
    val expiry = timestamp(item.opt("expires_at_ms"))
    if (item.has("expires_at_ms") && expiry == null) return@validRows null
    CreditLot(amount, expiry)
}

private fun readHistory(value: Any?): List<CreditActivity>? = (value as? JSONArray)?.validRows { row ->
    val id = row.opt("id") as? String ?: return@validRows null
    val at = timestamp(row.opt("at_ms")) ?: return@validRows null
    val operation = row.optJSONObject("operation") ?: return@validRows null
    val kind = CreditKind.entries.firstOrNull { it.wireName == operation.opt("kind") } ?: return@validRows null
    val amount = wireInteger(operation.opt("amount")) ?: return@validRows null
    val revision = wireInteger(row.opt("wallet_revision"))
    if (row.has("wallet_revision") && revision == null) return@validRows null
    CreditActivity(id, at, revision, kind, amount, readLots(operation.opt("expired_lots")))
}?.distinctBy { it.kind to it.id }

private inline fun <T> JSONArray.validRows(parse: (JSONObject) -> T?): List<T> = buildList {
    for (index in 0 until length()) {
        val row = optJSONObject(index) ?: continue
        parse(row)?.let(::add)
    }
}

private fun readCursor(value: Any?): String? = (value as? String)?.takeIf(cursorPattern::matches)
private fun timestamp(value: Any?): Long? = wireInteger(value)?.takeIf { it <= maxTimestampMillis }

private fun wireInteger(value: Any?): Long? {
    val number = (value as? Number)?.toDouble() ?: return null
    if (number !in 0.0..maxWireInteger.toDouble() || number % 1.0 != 0.0) return null
    return number.toLong()
}
