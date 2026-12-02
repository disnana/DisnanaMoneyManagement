package com.disnana.manechan.nativeapp.flows

import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor

internal fun roundLikeJs(value: Double): Double {
    if (!value.isFinite()) return value
    val down = floor(value)
    return if (value - down < 0.5) down else down + 1.0
}

internal fun yen(value: Number): String {
    val amount = value.toDouble()
    val formatted = yenMagnitude(amount)
    return if (amount < 0) "-¥$formatted" else "¥$formatted"
}

// NumberFormat is mutable. Each calling thread retains its own formatter.
private val yenFormatter = object : ThreadLocal<NumberFormat>() {
    override fun initialValue(): NumberFormat = NumberFormat.getIntegerInstance(Locale.JAPAN)
}

private fun yenMagnitude(amount: Double): String =
    requireNotNull(yenFormatter.get()).format(abs(roundLikeJs(amount)))

internal fun transactionListAmount(type: String, amount: Double): String {
    if (amount == 0.0) return yen(0)
    val prefix = when (type) {
        "income" -> "+"
        "expense" -> "-"
        else -> ""
    }
    return "${prefix}¥${yenMagnitude(amount)}"
}

internal fun transactionPointDetail(type: String, amount: Double, points: Double, transferFees: Double): String {
    if (points <= 0) return ""
    val effective = when (type) {
        "expense", "transfer" -> (amount - points).coerceAtLeast(0.0)
        else -> amount
    }
    val label = if (type == "transfer") "出金" else "実支払"
    val outflow = effective + if (type == "transfer") transferFees else 0.0
    return "ポイント充当 ${yen(points)} · $label ${yen(outflow)}"
}
