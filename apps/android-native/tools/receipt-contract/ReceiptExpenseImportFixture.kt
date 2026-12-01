package com.disnana.manechan.nativeapp.receipt

import com.disnana.manechan.nativeapp.data.FinanceDomain
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

private val receipt = ReceiptDocument(
    emptyList(), "itemized_receipt", ReceiptDocumentStatus.Success, null, "みどり文具店", "2026-11-24",
    "JPY", null, null, null, 850L, listOf(ReceiptItem("ノート", 540L), ReceiptItem("ペン", 360L)), emptyList(),
)

fun main() {
    val initial = initialReceiptItems(receipt)
    val grouped = checkNotNull(receiptImportDraft(receipt, ReceiptImportMode.Merchant, initial))
    check(grouped.total == 850L && grouped.entries.isEmpty() && grouped.memo == "ノート / ペン")
    check(receiptImportDraft(receipt.copy(items = emptyList()), ReceiptImportMode.Merchant, emptyList())?.total == 850L)

    val reduced = listOf(ReceiptItemEdit("方眼ノート", "510"), initial[1].copy(included = false))
    val recalculated = checkNotNull(receiptImportDraft(receipt, ReceiptImportMode.Merchant, reduced))
    check(recalculated.total == 510L && recalculated.memo == "方眼ノート")
    check(receiptImportDraft(receipt, ReceiptImportMode.Merchant, reduced.map { it.copy(included = false) }) == null)

    val corrected = listOf(ReceiptItemEdit("手帳", "600"), initial[1])
    val split = checkNotNull(receiptImportDraft(receipt, ReceiptImportMode.Items, corrected))
    check(split.total == 960L && split.entries == listOf(ReceiptExpenseItem("手帳", 600), ReceiptExpenseItem("ペン", 360)))
    check(split.memo == null)
    check(receiptImportDraft(receipt, ReceiptImportMode.Items, listOf(corrected[0], initial[1].copy(amount = ""))) == null)
    check(receiptImportDraft(receipt, ReceiptImportMode.Items, listOf(corrected[0], ReceiptItemEdit("ペン", "", false)))?.total == 600L)

    val partial = receipt.copy(status = ReceiptDocumentStatus.Partial, items = listOf(ReceiptItem("ペン", null)))
    val partialItems = initialReceiptItems(partial)
    check(receiptImportDraft(partial, ReceiptImportMode.Merchant, partialItems)?.total == 850L)
    check(receiptImportDraft(partial, ReceiptImportMode.Items, partialItems) == null)
    check(receiptImportDraft(partial.copy(currency = "USD"), ReceiptImportMode.Merchant, partialItems) == null)
    check(receiptImportDraft(partial.copy(status = ReceiptDocumentStatus.Unreadable), ReceiptImportMode.Merchant, partialItems) == null)
    check(receiptImportDraft(receipt.copy(documentType = "atm_statement"), ReceiptImportMode.Merchant, initial) == null)

    val renamed = receiptImportDraft(receipt, ReceiptImportMode.Merchant, listOf(initial[0].copy(name = "\uFEFF文具\u3000"), initial[1]))
    check(renamed?.total == 850L && renamed.memo == "文具 / ペン")
    val fallbackTitle = receiptImportDraft(receipt, ReceiptImportMode.Items, listOf(ReceiptItemEdit("gratis", "0"), ReceiptItemEdit("  ", "360")))
    check(fallbackTitle?.entries == listOf(ReceiptExpenseItem("商品 2", 360)))
    check(receiptImportDraft(receipt, ReceiptImportMode.Items, listOf(initial[1])) == null)
    for (invalidAmount in listOf("8,500", "800.5", "１２３", "-800", "+800", " 800", "9223372036854775808")) {
        check(receiptImportDraft(receipt, ReceiptImportMode.Items, listOf(initial[0].copy(amount = invalidAmount), initial[1])) == null)
    }
    check(normalizeReceiptItemAmount("１２,３４５円") == "12345")
    val atLimit = listOf(initial[0].copy(amount = maxExactInteger.toString()), initial[1].copy(amount = "0"))
    check(receiptImportDraft(receipt, ReceiptImportMode.Items, atLimit)?.total == maxExactInteger)
    check(receiptImportDraft(receipt, ReceiptImportMode.Items, listOf(atLimit[0], atLimit[1].copy(amount = "1"))) == null)

    check(receiptExpenseDate("2024-02-29") == LocalDate.of(2024, 2, 29))
    check(receiptExpenseDate("0001-01-01") == LocalDate.of(1, 1, 1))
    for (invalidDate in listOf(null, "", "2026-02-29", "2024-02-30", "2024-2-29", "2024-12-01\n", "0000-01-01")) {
        check(receiptExpenseDate(invalidDate) == null)
    }
    val today = LocalDate.of(2026, 12, 1)
    check(defaultReceiptExpenseDate(grouped, today) == LocalDate.of(2026, 11, 24))
    check(defaultReceiptExpenseDate(grouped.copy(date = "2026-02-29"), today) == today)

    val everyday = ReceiptExpenseCategory("daily", "日用品", null)
    val supplies = ReceiptExpenseCategory("supplies", "消耗品", "消耗品費")
    val options = listOf(everyday, supplies)
    check(receiptExpenseCategories(grouped, options) == listOf(everyday))
    check(receiptExpenseCategories(split, options, "daily", mapOf(1 to "supplies")) == options)
    check(receiptExpenseCategories(split, options, "supplies") == listOf(supplies, supplies))
    check(receiptExpenseCategories(split, options, "removed") == null)
    check(receiptExpenseCategories(split, options, "daily", mapOf(1 to "income")) == null)
    check(receiptExpenseCategories(split, options, "daily", mapOf(2 to "supplies")) == null)
    check(receiptExpenseCategories(grouped, emptyList()) == null)
    val safeYen = maxExactInteger.toString()
    check(normalizeReceiptPostingAmount("９,００７,１９９,２５４,７４０,９９１円") == safeYen)
    check(normalizeReceiptItemAmount(safeYen).length == 15)
    check(receiptPostingYen(safeYen) == maxExactInteger)
    check(receiptPostingYen("0".repeat(30) + safeYen) == maxExactInteger)
    check(receiptPostingYen("9007199254740992") == null)
    check(receiptPostingYen("1.25") == null)
    check(receiptPostingPoints("851", 850) == null)
    check(receiptPostingPoints("-1", 850) == null)
    check(receiptPostingPoints(safeYen, maxExactInteger) == maxExactInteger)

    val gross = grouped.total
    for ((input, expectedCash) in listOf("" to gross, "250" to 600L, "850" to 0L)) {
        val points = checkNotNull(receiptPostingPoints(input, gross))
        val account = JSONObject().put("id", "cash").put("name", "現金").put("type", "cash").put("initialBalance", 1000)
        val row = JSONObject().put("id", "expense").put("type", "expense").put("amount", gross)
            .put("accountId", "cash").put("date", "2026-11-24").put("categoryId", "daily").put("title", "文具店")
            .put("pointUsed", points.takeIf { it > 0 })
        if (input.isEmpty()) check(!row.has("pointUsed")) else check(row.getLong("pointUsed") == points)
        check(row.getLong("amount") == gross)
        val state = FinanceDomain.emptyState().put("accounts", JSONArray(listOf(account)))
            .put("transactions", JSONArray(listOf(row)))
        check(FinanceDomain.balances(state)["cash"] == 1000.0 - expectedCash)
    }
    println("PASS Expo-matched receipt import, precise yen/date/category, gross receipts and zero/partial/full point payments")
}
