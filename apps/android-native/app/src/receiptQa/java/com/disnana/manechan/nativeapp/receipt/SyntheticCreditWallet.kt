package com.disnana.manechan.nativeapp.receipt

import com.disnana.manechan.nativeapp.credits.CreditWalletSource
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject

internal class SyntheticCreditWallet(override val accountId: String) : CreditWalletSource {
    override val accountLabel = "端末内QAアカウント"
    override val issuerNodeId = "offline-qa"

    override suspend fun summary(): JSONObject = JSONObject()
        .put("available_credits", 240)
        .put("lots", JSONArray().put(lot(100, "2027-01-14T15:00:00Z"))
            .put(lot(60, "2027-01-14T15:00:00Z")).put(lot(80)))
        .put("expired_lots", JSONArray().put(lot(25, expiredAt)))
        .put("history", JSONArray()
            .put(activity("qa-grant-new", "2026-11-28T02:20:00Z", 12, "grant", 150))
            .put(activity("qa-spend", "2026-11-27T04:00:00Z", 11, "spend", 60)))
        .put("history_revision", 12)
        .put("history_next_cursor", olderCursor)
        .put("history_through_at_ms", millis("2026-11-27T04:00:00Z"))

    override suspend fun history(cursor: String): JSONObject {
        require(cursor == olderCursor)
        return JSONObject().put("items", JSONArray()
            .put(activity("qa-expire-write", "2026-11-14T01:00:00Z", 10, "expire", 15, JSONArray().put(lot(15, expiredAt))))
            .put(activity("qa-grant-old", "2026-11-10T01:00:00Z", 9, "grant", 240)))
    }
}

private const val olderCursor = "synthetic-credit-history-page-000000000000000001"
private const val expiredAt = "2026-11-12T03:05:00Z"
private fun millis(value: String): Long = Instant.parse(value).toEpochMilli()
private fun lot(amount: Int, expiresAt: String? = null): JSONObject = JSONObject().put("amount", amount).apply {
    expiresAt?.let { put("expires_at_ms", millis(it)) }
}

private fun activity(
    id: String, at: String, revision: Int, kind: String, amount: Int, expiredLots: JSONArray? = null,
): JSONObject {
    val operation = JSONObject().put("kind", kind).put("amount", amount)
    expiredLots?.let { operation.put("expired_lots", it) }
    return JSONObject().put("id", id).put("at_ms", millis(at)).put("wallet_revision", revision).put("operation", operation)
}
