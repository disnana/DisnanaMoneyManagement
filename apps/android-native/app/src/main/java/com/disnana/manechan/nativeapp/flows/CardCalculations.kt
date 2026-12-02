package com.disnana.manechan.nativeapp.flows

import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import org.json.JSONObject

internal fun effectiveExpense(row: JSONObject) = (row.amount() - row.amount("pointUsed")).coerceAtLeast(0.0)
private fun closingDay(card: JSONObject) = card.optInt("closingDay", 31).coerceIn(1, 31)
private fun paymentOffset(card: JSONObject) = card.optLong("paymentMonthOffset", 1L).coerceIn(1L, 2L)

internal fun cardDayLabel(day: Int) = if (day == 31) "末日" else "${day}日"

internal fun cardBillingMonth(account: JSONObject, date: LocalDate): YearMonth =
    YearMonth.from(date).plusMonths(paymentOffset(account) + if (date.dayOfMonth > closingDay(account)) 1 else 0)

internal fun cardCycleLabel(card: JSONObject, bill: YearMonth): String {
    val close = bill.minusMonths(paymentOffset(card))
    val previous = close.minusMonths(1)
    val start = previous.atDay(closingDay(card).coerceAtMost(previous.lengthOfMonth())).plusDays(1)
    return "${start.monthValue}/${start.dayOfMonth} 〜 ${close.monthValue}/${closingDay(card).coerceAtMost(close.lengthOfMonth())} 利用分"
}

internal fun paymentWarning(card: JSONObject, month: YearMonth, remaining: Double, today: LocalDate): String? {
    if (remaining <= 0) return null
    val limit = card.optInt("paymentWarningDays", 0)
    if (limit <= 0) return null
    val due = month.atDay(card.optInt("paymentDay", 27).coerceIn(1, month.lengthOfMonth()))
    val days = ChronoUnit.DAYS.between(today, due)
    return if (days !in 0L..limit.toLong()) null else if (days == 0L) "今日が支払日" else "支払日まであと${days}日"
}

internal fun confirmedCardCharge(card: JSONObject, month: YearMonth): Double? =
    (card.optJSONObject("confirmedBillings")?.opt(month.toString()) as? Number)?.toDouble()
        ?.takeIf { it.isFinite() && it in 0.0..9_007_199_254_740_991.0 && it % 1 == 0.0 }

internal fun groupCardActivity(rows: List<JSONObject>): Map<String, List<JSONObject>> {
    val byCard = mutableMapOf<String, MutableList<JSONObject>>()
    for (tx in rows) {
        val id = when (tx.field("type")) {
            "expense" -> tx.field("accountId")
            "transfer" -> tx.field("toAccountId")
            else -> ""
        }
        if (id.isNotBlank()) byCard.getOrPut(id) { mutableListOf() }.add(tx)
    }
    return byCard
}

private data class CardActivity(
    val charges: Map<YearMonth, Double>,
    val usage: Map<YearMonth, Double>,
    val assignedPayments: Map<YearMonth, Double>,
    val unassignedPayments: Map<YearMonth, Double>,
) {
    fun settled(month: YearMonth): Double = assignedPayments.getOrDefault(month, 0.0) +
        unassignedPayments.getOrDefault(month, 0.0)
}

private fun parseMonth(value: String): YearMonth? =
    if (value.length == 7) runCatching { YearMonth.parse(value) }.getOrNull() else null

private fun collectCardActivity(card: JSONObject, rows: List<JSONObject>): CardActivity {
    val charges = mutableMapOf<YearMonth, Double>()
    val usage = mutableMapOf<YearMonth, Double>()
    val assignedPayments = mutableMapOf<YearMonth, Double>()
    val unassignedPayments = mutableMapOf<YearMonth, Double>()
    val id = card.field("id")
    for (row in rows) {
        val date = dateOf(row) ?: continue
        val month = YearMonth.from(date)
        if (row.field("type") == "expense" && row.field("accountId") == id) {
            val amount = effectiveExpense(row)
            usage.merge(month, amount, Double::plus)
            charges.merge(cardBillingMonth(card, date), amount, Double::plus)
        } else if (row.field("type") == "transfer" && row.field("toAccountId") == id) {
            val target = row.field("targetBillingMonth")
            if (target.isBlank()) unassignedPayments.merge(month, row.amount(), Double::plus)
            else parseMonth(target)?.let { assignedPayments.merge(it, row.amount(), Double::plus) }
        }
    }
    return CardActivity(charges, usage, assignedPayments, unassignedPayments)
}

internal data class CardStatement(
    val month: YearMonth,
    val gross: Double,
    val settled: Double,
    val remaining: Double,
    val confirmed: Boolean,
    val nextRemaining: Double,
    val nextConfirmed: Boolean,
    val usage: Double,
    val unpaid: Double,
    val limit: Double,
)

internal fun cardStatement(card: JSONObject, rows: List<JSONObject>, balance: Double, month: YearMonth): CardStatement {
    val activity = collectCardActivity(card, rows)
    val next = month.plusMonths(1)
    val actual = confirmedCardCharge(card, month)
    val actualNext = confirmedCardCharge(card, next)
    val gross = actual ?: activity.charges.getOrDefault(month, 0.0)
    val nextGross = actualNext ?: activity.charges.getOrDefault(next, 0.0)
    val settled = activity.settled(month)
    return CardStatement(
        month, gross, settled, (gross - settled).coerceAtLeast(0.0), actual != null,
        (nextGross - activity.assignedPayments.getOrDefault(next, 0.0)).coerceAtLeast(0.0), actualNext != null,
        activity.usage.getOrDefault(month, 0.0), (-balance).coerceAtLeast(0.0), card.amount("creditLimit").coerceAtLeast(0.0),
    )
}

internal data class BankCardWithdrawals(val confirmed: Double, val estimated: Double)

internal fun bankCardWithdrawals(
    cards: List<JSONObject>, posted: List<JSONObject>, bankId: String, currentMonth: YearMonth, throughMonth: YearMonth,
): BankCardWithdrawals {
    val byCard = groupCardActivity(posted)
    var confirmed = 0.0
    var estimated = 0.0
    for (card in cards) {
        if (card.field("type") != "credit" || card.field("linkedBankAccountId") != bankId) continue
        val activity = collectCardActivity(card, byCard[accountId(card)].orEmpty())
        val months = activity.charges.keys.filterTo(mutableSetOf()) { it in currentMonth..throughMonth }
        val confirmedMonths = card.optJSONObject("confirmedBillings")?.keys()?.asSequence()
            ?.mapNotNull(::parseMonth)?.filter { it <= throughMonth }?.toList().orEmpty()
        months.addAll(confirmedMonths)
        for (month in months) {
            val actual = confirmedCardCharge(card, month)
            val gross = actual ?: activity.charges.getOrDefault(month, 0.0)
            val remaining = (gross - activity.settled(month)).coerceAtLeast(0.0)
            if (actual != null) confirmed += remaining else if (month >= currentMonth) estimated += remaining
        }
    }
    return BankCardWithdrawals(confirmed, estimated)
}
