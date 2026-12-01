package com.disnana.manechan.nativeapp.data

import org.json.JSONObject
import java.time.YearMonth

private val relativeMonth = Regex("@(-?\\d+)(-\\d{2})?")

/** Expands the offline sample bundled from Expo's createInitialSeedData. */
internal fun financeSample(template: String, month: YearMonth): JSONObject {
    val state = JSONObject(template)
    val dateFields = mapOf(
        "transactions" to listOf("date", "targetBillingMonth"),
        "purchaseCandidates" to listOf("month", "plannedDate"),
        "savingsGoals" to listOf("targetDate"),
    )
    for ((section, keys) in dateFields) {
        for (row in FinanceDomain.rows(state, section)) {
            for (key in keys) {
                val token = FinanceDomain.string(row, key) ?: continue
                val match = requireNotNull(relativeMonth.matchEntire(token)) { "サンプルの日付を読み取れませんでした。" }
                val adjustedMonth = month.plusMonths(match.groupValues[1].toLong())
                row.put(key, adjustedMonth.toString() + match.groupValues[2])
            }
        }
    }
    return FinanceDomain.normalizeState(state)
}
