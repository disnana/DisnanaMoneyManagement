package com.disnana.manechan.nativeapp.credits

import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

private fun at(n: Int): Long = 1_790_000_000_000L + n * 1_000L
private fun cursor(at: Long, id: String): String = Base64.getUrlEncoder().withoutPadding()
    .encodeToString("history:${at.toString().padStart(19, '0')}:$id".toByteArray(Charsets.UTF_8))

private fun lot(amount: Long, expiry: Long) = JSONObject().put("amount", amount).put("expires_at_ms", expiry)

private fun event(
    id: String,
    at: Long,
    kind: String,
    amount: Long,
    revision: Long? = null,
    lots: List<JSONObject>? = null,
) = JSONObject().put("id", id).put("at_ms", at).put("wallet_revision", revision)
    .put("operation", JSONObject().put("kind", kind).put("amount", amount).put("expired_lots", lots?.let(::JSONArray)))

private fun CreditWallet.kindsAndAmounts() = displayHistory().map { it.kind.wireName to it.amount }

fun main() {
    val expired = lot(8, 1_000)
    val balance = readCreditWallet(JSONObject().put("available_credits", 3)
        .put("lots", JSONArray(listOf(JSONObject().put("amount", 1), lot(2, 3_000))))
        .put("expired_lots", JSONArray(listOf(expired)))
        .put("history", JSONArray(listOf(event("event-1", 2_000, "expire", 8, lots = listOf(expired))))))
    check(balance.availableCredits == 3L)
    check(balance.lots == listOf(CreditLot(1, null), CreditLot(2, 3_000L)))
    check(balance.expiredLots == listOf(CreditLot(8, 1_000L)))
    check(balance.history?.single()?.expiredLots == balance.expiredLots)

    val first = cursor(at(3), "recent")
    val second = cursor(at(2), "older")
    val grant = event("recent", at(3), "grant", 10)
    val originalExpiry = lot(4, at(2))
    val secondExpiry = lot(3, at(1))
    val legacyArchive = event("legacy-archive", at(4), "expire", 3, 6, listOf(secondExpiry))
    val newerArchive = event("newer-archive", at(3), "expire", 4, 8, listOf(originalExpiry))
    val oldSpend = event("older", at(2), "spend", 1)
    val oldestGrant = event("oldest", at(0), "grant", 20)
    val recent = readCreditWallet(JSONObject().put("available_credits", 10)
        .put("history", JSONArray(listOf(legacyArchive, grant, grant))).put("expired_lots", JSONArray(listOf(originalExpiry)))
        .put("history_revision", 7).put("history_next_cursor", first).put("history_through_at_ms", at(3)))
    check(recent.kindsAndAmounts() == listOf("grant" to 10L))
    val page = JSONObject().put("items", JSONArray(listOf(newerArchive, grant, oldSpend, oldSpend)))
        .put("next_cursor", second).put("through_at_ms", at(2))
    val loaded = recent.appendPage(first, page)
    check(loaded.kindsAndAmounts() == listOf("grant" to 10L, "spend" to 1L, "expire" to 4L))
    check(loaded.historyCursor == second && loaded.historyThroughAtMillis == at(2))
    val completed = loaded.appendPage(second, JSONObject().put("items", JSONArray(listOf(oldestGrant))))
    check(completed.kindsAndAmounts() == listOf("grant" to 10L, "spend" to 1L, "expire" to 4L, "expire" to 3L, "grant" to 20L))
    check(completed.historyCursor == null && completed.historyThroughAtMillis == null)
    check(runCatching { loaded.appendPage(first, page) }.isFailure)
    for (invalidPage in listOf(
        JSONObject(), JSONObject().put("items", JSONArray()).put("next_cursor", JSONObject.NULL),
        JSONObject().put("items", JSONArray()).put("next_cursor", second),
        JSONObject().put("items", JSONArray()).put("next_cursor", first).put("through_at_ms", -1),
    )) check(runCatching { loaded.appendPage(second, invalidPage) }.isFailure)

    for (invalid in listOf("1", -1, 0.5, 9_007_199_254_740_992L, JSONObject.NULL)) {
        check(runCatching { readCreditWallet(JSONObject().put("available_credits", invalid)) }.isFailure)
    }
    val malformedOptional = readCreditWallet(JSONObject("""{
        "available_credits": 0, "history_next_cursor": "$first", "history_through_at_ms": 0,
        "lots": [{"amount":0,"expires_at_ms":0},{"amount":5,"expires_at_ms":8640000000000001},{"amount":5,"expires_at_ms":null},{"amount":"7"}],
        "history": [{"id":"valid","at_ms":0,"operation":{"kind":"reverse","amount":1}},{"id":"invalid","at_ms":1,"wallet_revision":null,"operation":{"kind":"grant","amount":1}}]
    }"""))
    check(malformedOptional.historyCursor == null && malformedOptional.historyThroughAtMillis == null)
    check(malformedOptional.lots == listOf(CreditLot(0, 0L)))
    check(malformedOptional.kindsAndAmounts() == listOf("reverse" to 1L))
    check(malformedOptional.expiredLots == null)

    val grouped = readCreditWallet(JSONObject().put("available_credits", 0)
        .put("history", JSONArray(listOf(event("expired", at(4), "expire", 2, lots = listOf(lot(2, at(2)))),
            event("missing-details", at(1), "expire", 3))))
        .put("expired_lots", JSONArray(listOf(originalExpiry))))
    check(grouped.displayHistory().map { it.atMillis to it.amount } == listOf(at(2) to 6L, at(1) to 3L))
    println("PASS credit balance separation, Expo revision-fenced paging, expiry sorting, malformed bodies/cursors")
}
