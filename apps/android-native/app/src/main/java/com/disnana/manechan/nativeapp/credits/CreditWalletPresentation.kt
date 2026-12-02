package com.disnana.manechan.nativeapp.credits

import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val jstDate = DateTimeFormatter.ofPattern("uuuu/M/d HH:mm", Locale.JAPAN)
    .withZone(ZoneId.of("Asia/Tokyo"))

internal data class CreditExpiryRow(val expiresAtMillis: Long?, val amount: Long)

internal fun creditExpiryRows(lots: List<CreditLot>): List<CreditExpiryRow> {
    val grouped = mutableMapOf<Long?, Long>()
    for (lot in lots) {
        val expiry = lot.expiresAtMillis?.takeIf { it > 0L }
        grouped[expiry] = Math.addExact(grouped[expiry] ?: 0L, lot.amount)
    }
    return grouped.entries.sortedBy { it.key ?: Long.MAX_VALUE }.map { (at, amount) -> CreditExpiryRow(at, amount) }
}

internal fun creditAmountText(amount: Long): String = "${NumberFormat.getIntegerInstance(Locale.JAPAN).format(amount)} CR"

internal fun creditDateText(atMillis: Long): String = jstDate.format(Instant.ofEpochMilli(atMillis))

internal fun CreditHistoryRow.titleText(): String = when (kind) {
    CreditKind.Grant -> "付与"
    CreditKind.Spend -> "消費"
    CreditKind.Reverse -> "返金に伴う調整"
    CreditKind.Expire -> "有効期限切れ"
}

internal fun CreditHistoryRow.signedAmountText(): String =
    (if (kind == CreditKind.Grant) "+" else "−") + creditAmountText(amount)
