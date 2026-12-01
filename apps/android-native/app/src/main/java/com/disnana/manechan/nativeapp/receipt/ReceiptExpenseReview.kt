package com.disnana.manechan.nativeapp.receipt

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.disnana.manechan.nativeapp.data.FinanceDomain
import com.disnana.manechan.nativeapp.data.FinanceRepository
import java.time.LocalDate
import org.json.JSONObject

internal class ReceiptFinanceTarget(
    val state: JSONObject,
    val repository: FinanceRepository,
    val activeLedgerId: String?,
    val onChanged: (JSONObject) -> Unit,
)

internal data class ReceiptReviewEdits(
    val items: List<ReceiptItemEdit>,
    val mode: ReceiptImportMode = ReceiptImportMode.Merchant,
)

@Composable
internal fun ReceiptExpenseReview(
    document: ReceiptDocument,
    finance: ReceiptFinanceTarget,
    edits: ReceiptReviewEdits,
    onEdits: (ReceiptReviewEdits) -> Unit,
    busy: Boolean,
    onPost: (List<JSONObject>, JSONObject, JSONObject, List<JSONObject>) -> Unit,
) {
    var confirmed by remember { mutableStateOf<ReceiptImportDraft?>(null) }
    val draft = receiptImportDraft(document, edits.mode, edits.items)
    if (confirmed != null) {
        ReceiptExpensePosting(requireNotNull(confirmed), finance, busy, onPost) { confirmed = null }
        return
    }
    Text("支出を登録する前に、元のレシートと見比べてください。")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((mode, label) in listOf(ReceiptImportMode.Merchant to "店舗でまとめる", ReceiptImportMode.Items to "品目ごと")) {
            if (mode == edits.mode) Button(onClick = {}, enabled = false) { Text(label) }
            else OutlinedButton(onClick = { onEdits(edits.copy(mode = mode)) }, enabled = !busy) { Text(label) }
        }
    }
    for ((index, item) in edits.items.withIndex()) {
        fun update(value: ReceiptItemEdit) {
            onEdits(edits.copy(items = edits.items.toMutableList().also { it[index] = value }))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = item.included, onCheckedChange = { update(item.copy(included = it)) }, enabled = !busy)
            Text("品目 ${index + 1} を含める")
        }
        if (item.included) {
            OutlinedTextField(item.name, { update(item.copy(name = it.take(256))) }, Modifier.fillMaxWidth(),
                label = { Text("品目名") }, enabled = !busy, singleLine = true)
            OutlinedTextField(item.amount, { update(item.copy(amount = normalizeReceiptItemAmount(it))) }, Modifier.fillMaxWidth(),
                label = { Text("金額（円）") }, enabled = !busy, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        }
    }
    if (draft == null) Text("含める品目と金額を確認してください。")
    else {
        Text("登録予定 ${draft.total} 円")
        if (document.totalMinor != null && draft.total != document.totalMinor) {
            Text("印字された合計 ${document.totalMinor} 円と異なります。値引きや税額を確認してください。")
        }
    }
    Button(enabled = draft != null && !busy, onClick = { confirmed = draft }) { Text("登録内容を確認") }
}

@Composable
private fun ReceiptExpensePosting(
    draft: ReceiptImportDraft,
    finance: ReceiptFinanceTarget,
    busy: Boolean,
    onPost: (List<JSONObject>, JSONObject, JSONObject, List<JSONObject>) -> Unit,
    onBack: () -> Unit,
) {
    val accountOptions = FinanceDomain.rows(finance.state, "accounts")
    val ledgerOptions = FinanceDomain.ledgers(finance.state)
    val categoryOptions = FinanceDomain.categories(finance.state, "expense")
    fun JSONObject.id() = getString("id")
    val startingAccount = accountOptions.firstOrNull { FinanceDomain.accountLedger(it, ledgerOptions).id() == finance.activeLedgerId }
        ?: accountOptions.firstOrNull()
    var accountId by remember(draft) { mutableStateOf(startingAccount?.id()) }
    var ledgerId by remember(draft) { mutableStateOf(ledgerOptions.firstOrNull { it.id() == finance.activeLedgerId }?.id()) }
    var categoryId by remember(draft) { mutableStateOf(categoryOptions.firstOrNull()?.id()) }
    var itemCategories by remember(draft) { mutableStateOf<Map<Int, String>>(emptyMap()) }
    var date by remember(draft) { mutableStateOf(defaultReceiptExpenseDate(draft, LocalDate.now()).toString()) }
    var title by remember(draft) { mutableStateOf(draft.merchant) }
    var memo by remember(draft) { mutableStateOf(draft.memo.orEmpty()) }
    var amount by remember(draft) { mutableStateOf(draft.total.toString()) }
    var points by remember(draft) { mutableStateOf("") }
    val grouped = draft.mode == ReceiptImportMode.Merchant
    val account = accountOptions.firstOrNull { it.id() == accountId }
    val ledger = if (ledgerId == null) account?.let { FinanceDomain.accountLedger(it, ledgerOptions) }
        else ledgerOptions.firstOrNull { it.id() == ledgerId }
    val categoryList = categoryOptions.map { ReceiptExpenseCategory(it.id(), it.optString("name"), FinanceDomain.string(it, "defaultAccountingSubject")) }
    val selected = categoryId?.let { receiptExpenseCategories(draft, categoryList, it, itemCategories) }
    val acceptedDate = receiptExpenseDate(date)
    val acceptedAmount = receiptPostingYen(amount)?.takeIf { it > 0 }
    val acceptedPoints = if (grouped) acceptedAmount?.let { receiptPostingPoints(points, it) } else 0L
    val linked = account?.let { FinanceDomain.string(it, "linkedBankAccountId") }
    val usableAccount = account != null && (account.optString("type") != "debit" ||
        accountOptions.any { it.id() == linked && it.optString("type") == "bank" })

    Text("支出の登録", style = MaterialTheme.typography.titleLarge)
    ReceiptChoice("口座", accountId, accountOptions, busy) { accountId = it }
    ReceiptChoice("家計グループ", ledger?.id(), ledgerOptions, busy) { ledgerId = it }
    ReceiptChoice("カテゴリ", categoryId, categoryOptions, busy) { categoryId = it }
    OutlinedTextField(date, { date = it.take(10) }, Modifier.fillMaxWidth(), label = { Text("日付（YYYY-MM-DD）") },
        enabled = !busy, singleLine = true, isError = acceptedDate == null)
    if (grouped) {
        OutlinedTextField(title, { title = it.take(256) }, Modifier.fillMaxWidth(), label = { Text("取引の名前") }, enabled = !busy, singleLine = true)
        OutlinedTextField(amount, { amount = normalizeReceiptPostingAmount(it) }, Modifier.fillMaxWidth(), label = { Text("金額（円）") },
            enabled = !busy, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        OutlinedTextField(
            points, { points = normalizeReceiptPostingAmount(it) }, Modifier.fillMaxWidth(),
            label = { Text("うちポイント充当（円・任意）") }, enabled = !busy, singleLine = true,
            isError = points.isNotEmpty() && acceptedPoints == null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        if (points.isNotEmpty() && acceptedPoints == null) {
            Text("ポイント充当額は合計金額以下で入力してください。", color = MaterialTheme.colorScheme.error)
        } else if (acceptedAmount != null && acceptedPoints != null && acceptedPoints > 0) {
            Text("実支払額 ${receiptAmount("JPY", acceptedAmount - acceptedPoints)}")
        }
    } else {
        for ((index, item) in draft.entries.withIndex()) {
            ReceiptChoice("${item.title} · ${item.amount} 円", itemCategories[index] ?: categoryId, categoryOptions, busy) {
                itemCategories = itemCategories + (index to it)
            }
        }
    }
    OutlinedTextField(memo, { memo = it.take(1024) }, Modifier.fillMaxWidth(), label = { Text("メモ") }, enabled = !busy)
    if (!usableAccount) Text("口座とデビットカードの引落口座を確認してください。")
    if (selected == null) Text("カテゴリを確認してください。")
    OutlinedButton(onClick = onBack, enabled = !busy) { Text("明細の編集に戻る") }
    Button(
        enabled = !busy && usableAccount && ledger != null && selected != null &&
            acceptedDate != null && acceptedAmount != null && acceptedPoints != null,
        onClick = {
            if (!usableAccount || account == null || ledger == null || selected == null ||
                acceptedDate == null || acceptedAmount == null || acceptedPoints == null
            ) return@Button
            val business = ledger.optString("kind") == "business"
            val rows = selected.mapIndexed { index, category ->
                val entry = draft.entries.getOrNull(index)
                JSONObject().put("type", "expense").put("date", acceptedDate.toString())
                    .put("amount", entry?.amount ?: acceptedAmount).put("title", entry?.title ?: title.trim().ifEmpty { category.name })
                    .put("categoryId", category.id).put("accountId", account.id()).put("ledgerId", ledger.id())
                    .put("scope", if (business) "business" else "personal")
                    .put("pointUsed", acceptedPoints.takeIf { it > 0 })
                    .put("counterparty", draft.merchant.trim().takeIf { it.isNotEmpty() })
                    .put("memo", memo.trim().takeIf { it.isNotEmpty() })
                    .apply {
                        if (business) put("businessRatio", 100).put("accountingSubject", category.defaultAccountingSubject)
                    }
            }
            val selectedIds = selected.map { it.id }.toSet() + categoryId
            val categories = categoryOptions.filter { it.id() in selectedIds }
            onPost(rows, account, ledger, categories)
        },
    ) { Text("支出を登録") }
}

@Composable
private fun ReceiptChoice(label: String, selected: String?, options: List<JSONObject>, busy: Boolean, onSelected: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val name = options.firstOrNull { it.optString("id") == selected }?.optString("name") ?: "選択してください"
    Column {
        OutlinedButton(onClick = { expanded = true }, enabled = !busy && options.isNotEmpty()) { Text("$label · $name") }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            for (option in options) DropdownMenuItem(text = { Text(option.optString("name")) }, onClick = {
                expanded = false
                onSelected(option.getString("id"))
            })
        }
    }
}
