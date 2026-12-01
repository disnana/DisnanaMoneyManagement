package com.disnana.manechan.nativeapp.receipt

import java.text.Normalizer
import java.time.LocalDate
import java.time.format.DateTimeParseException

internal enum class ReceiptImportMode { Merchant, Items }

internal data class ReceiptItemEdit(val name: String, val amount: String, val included: Boolean = true)
internal data class ReceiptExpenseItem(val title: String, val amount: Long)

internal data class ReceiptImportDraft(
    val mode: ReceiptImportMode,
    val merchant: String,
    val date: String?,
    val total: Long,
    val entries: List<ReceiptExpenseItem>,
    val memo: String?,
)

internal fun canImportReceipt(document: ReceiptDocument): Boolean =
    (document.status == ReceiptDocumentStatus.Success || document.status == ReceiptDocumentStatus.Partial) &&
        document.currency == "JPY" && document.documentType != "atm_statement"

internal fun initialReceiptItems(document: ReceiptDocument): List<ReceiptItemEdit> = document.items.map {
    ReceiptItemEdit(it.name.orEmpty(), it.amountMinor?.toString().orEmpty())
}

internal fun normalizeReceiptItemAmount(value: String): String = normalizeReceiptPostingAmount(value).take(15)

internal fun normalizeReceiptPostingAmount(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFKC).filter { it in '0'..'9' }

internal fun receiptPostingYen(value: String): Long? {
    if (value.isEmpty() || value.any { it !in '0'..'9' }) return null
    return value.trimStart('0').ifEmpty { "0" }.toLongOrNull()?.takeIf { it <= maxExactInteger }
}

internal fun receiptPostingPoints(value: String, grossYen: Long): Long? =
    receiptPostingYen(value.ifEmpty { "0" })?.takeIf { it <= grossYen }

/** Exclusion retains a source slot, so changing the visible list cannot shift another item's edit. */
internal fun receiptImportDraft(
    document: ReceiptDocument,
    mode: ReceiptImportMode,
    edits: List<ReceiptItemEdit>,
): ReceiptImportDraft? {
    if (!canImportReceipt(document) || edits.size != document.items.size) return null
    val merchant = document.merchant.orEmpty()
    val memo = if (mode == ReceiptImportMode.Merchant) edits.asSequence()
        .filter { it.included }.map { it.name.receiptTrim() }.filter { it.isNotEmpty() }
        .joinToString(" / ").takeIf { it.isNotEmpty() } else null
    val unchangedAmounts = edits.withIndex().all { (index, item) ->
        item.included && item.amount == document.items[index].amountMinor?.toString().orEmpty()
    }
    val printedTotal = document.totalMinor
    if (mode == ReceiptImportMode.Merchant && unchangedAmounts && printedTotal != null &&
        printedTotal in 1..maxExactInteger
    ) {
        return ReceiptImportDraft(mode, merchant, document.date, printedTotal, emptyList(), memo)
    }

    val entries = mutableListOf<ReceiptExpenseItem>()
    var total = 0L
    for ((index, item) in edits.withIndex()) {
        if (!item.included) continue
        val amount = receiptPostingYen(item.amount) ?: return null
        if (amount > maxExactInteger - total) return null
        if (amount == 0L) continue
        val title = item.name.receiptTrim().ifEmpty { "商品 ${index + 1}" }
        entries += ReceiptExpenseItem(title, amount)
        total += amount
    }
    if (total == 0L) return null
    return ReceiptImportDraft(
        mode, merchant, document.date, total,
        if (mode == ReceiptImportMode.Items) entries.toList() else emptyList(), memo,
    )
}

private val receiptDateFormat = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")

internal fun receiptExpenseDate(value: String?): LocalDate? {
    if (value == null || !receiptDateFormat.matches(value) || value.startsWith("0000-")) return null
    return try {
        LocalDate.parse(value)
    } catch (_: DateTimeParseException) {
        null
    }
}

internal fun defaultReceiptExpenseDate(draft: ReceiptImportDraft, localToday: LocalDate): LocalDate =
    receiptExpenseDate(draft.date) ?: localToday

internal data class ReceiptExpenseCategory(val id: String, val name: String, val defaultAccountingSubject: String?)

/** Only editor-supplied choices from the current visible, ordered expense categories can be used. */
internal fun receiptExpenseCategories(
    draft: ReceiptImportDraft,
    visibleExpenseCategories: List<ReceiptExpenseCategory>,
    baseCategoryId: String? = null,
    itemCategoryIds: Map<Int, String> = emptyMap(),
): List<ReceiptExpenseCategory>? {
    val categories = visibleExpenseCategories.associateBy { it.id }
    val base = if (baseCategoryId == null) visibleExpenseCategories.firstOrNull() else categories[baseCategoryId]
    base ?: return null
    if (itemCategoryIds.keys.any { it !in draft.entries.indices }) return null
    if (draft.mode == ReceiptImportMode.Merchant) return listOf(base)
    return draft.entries.indices.map { index ->
        val id = itemCategoryIds[index]
        if (id == null) base else categories[id] ?: return null
    }
}

private fun String.receiptTrim(): String = trim { character ->
    character in '\u0009'..'\u000D' || character == '\u0020' || character == '\u00A0' ||
        character == '\u1680' || character in '\u2000'..'\u200A' || character == '\u2028' ||
        character == '\u2029' || character == '\u202F' || character == '\u205F' ||
        character == '\u3000' || character == '\uFEFF'
}
