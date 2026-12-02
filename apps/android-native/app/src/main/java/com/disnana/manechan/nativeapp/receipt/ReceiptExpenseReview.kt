package com.disnana.manechan.nativeapp.receipt

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.disnana.manechan.nativeapp.data.FinanceDomain
import com.disnana.manechan.nativeapp.data.FinanceRepository
import com.disnana.manechan.nativeapp.flows.FinanceSegment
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
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var editing by rememberSaveable { mutableIntStateOf(-1) }
    fun closeEditor() {
        focus.clearFocus()
        keyboard?.hide()
        editing = -1
    }

    Column(Modifier.fillMaxWidth().padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (edits.items.isNotEmpty()) {
            FinanceSegment(receiptImportModes, edits.mode.name, enabled = !busy) {
                onEdits(edits.copy(mode = ReceiptImportMode.valueOf(it)))
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                edits.items.forEachIndexed { index, item ->
                    val isOpen = editing == index && item.included
                    val title = item.name.trim().ifEmpty { "商品 ${index + 1}" }
                    fun update(value: ReceiptItemEdit) {
                        onEdits(edits.copy(items = edits.items.toMutableList().also { it[index] = value }))
                    }
                    Column(
                        Modifier.fillMaxWidth().background(colors.surface, RoundedCornerShape(12.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(start = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(title, color = if (item.included) colors.onSurface else colors.onSurfaceVariant,
                                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                val amount = receiptPostingYen(item.amount)
                                Text(
                                    when {
                                        !item.included -> "登録から除外"
                                        amount == null -> "金額未入力"
                                        else -> receiptAmount("JPY", amount)
                                    },
                                    color = colors.onSurfaceVariant, fontSize = 13.sp,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                )
                            }
                            if (item.included) ReceiptItemAction(
                                title, if (isOpen) "完了" else "修正",
                                if (isOpen) ReceiptReviewSymbol.Done else ReceiptReviewSymbol.Edit,
                                if (isOpen) "閉じる" else "修正", !busy,
                            ) {
                                if (isOpen) closeEditor()
                                else {
                                    closeEditor()
                                    editing = index
                                }
                            }
                            ReceiptItemAction(title, if (item.included) "除外" else "戻す",
                                if (item.included) ReceiptReviewSymbol.Exclude else ReceiptReviewSymbol.Restore,
                                if (item.included) "除外" else "戻す", !busy,
                            ) {
                                if (isOpen) closeEditor()
                                update(item.copy(included = !item.included))
                            }
                        }
                        if (isOpen) Column(Modifier.padding(4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ReceiptItemField("商品名", "商品名", ReceiptReviewSymbol.Name, item.name,
                                { update(item.copy(name = it.take(256))) }, !busy, multiline = true)
                            ReceiptItemField("商品金額（円）", "金額（円）", ReceiptReviewSymbol.Yen, item.amount,
                                { update(item.copy(amount = normalizeReceiptItemAmount(it))) }, !busy, multiline = false)
                        }
                    }
                }
            }
        }
        if (draft != null) {
            val count = if (edits.mode == ReceiptImportMode.Items) draft.entries.size else 1
            Row(
                Modifier.fillMaxWidth().clearAndSetSemantics {
                    contentDescription = "登録予定 ${draft.total} 円, ${count}件"
                },
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("登録する金額", Modifier.weight(1f), color = colors.onSurfaceVariant, fontSize = 13.sp)
                Text("${receiptAmount("JPY", draft.total)} · ${count}件", fontSize = 16.sp,
                    fontWeight = FontWeight.Bold, style = TextStyle(fontFeatureSettings = "tnum"))
            }
            val printed = document.totalMinor
            if (printed != null && draft.total != printed) ReceiptImportHint(
                "選んだ商品の合計です。レシート記載の合計 ${receiptAmount("JPY", printed)} と差があるので、税・値引きもご確認ください。",
            )
        } else if (edits.items.isNotEmpty()) {
            ReceiptImportHint(if (edits.items.any { it.included }) "登録する商品の金額を確認してください。" else "取り込む商品を選んでください。")
        }
        Button(
            onClick = {
                closeEditor()
                confirmed = draft
            },
            enabled = draft != null && !busy,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(disabledContainerColor = colors.primary.copy(alpha = 0.45f)),
        ) { Text("登録内容を確認", fontSize = 14.sp, fontWeight = FontWeight.Bold) }
    }
}

private val receiptImportModes = listOf(ReceiptImportMode.Merchant.name to "店舗でまとめる", ReceiptImportMode.Items.name to "商品ごと")

@Composable
private fun ReceiptItemAction(
    title: String, label: String, symbol: ReceiptReviewSymbol, operation: String, enabled: Boolean, onClick: () -> Unit,
) {
    val tint = MaterialTheme.colorScheme.primary
    Column(
        Modifier.widthIn(min = 48.dp).heightIn(min = 48.dp).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "${title}を$operation" },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        ReceiptReviewIcon(symbol, tint, Modifier.size(16.dp))
        Text(label, Modifier.clearAndSetSemantics {}, color = tint, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun ReceiptItemField(
    label: String, placeholder: String, symbol: ReceiptReviewSymbol, value: String, onValue: (String) -> Unit,
    enabled: Boolean, multiline: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val reveal = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    val keyboardInset = WindowInsets.ime.getBottom(LocalDensity.current)
    LaunchedEffect(focused, keyboardInset) {
        if (focused) reveal.bringIntoView()
    }
    BasicTextField(
        value, onValue, Modifier.fillMaxWidth().bringIntoViewRequester(reveal)
            .onFocusChanged { focused = it.isFocused }.semantics { contentDescription = label },
        enabled = enabled,
        textStyle = TextStyle(color = colors.onSurface, fontSize = 16.sp, lineHeight = 22.sp),
        cursorBrush = SolidColor(colors.primary),
        keyboardOptions = KeyboardOptions(
            keyboardType = if (multiline) KeyboardType.Text else KeyboardType.Number, imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        singleLine = !multiline,
        decorationBox = { input ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = if (multiline) 60.dp else 46.dp)
                    .background(colors.surfaceVariant, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                ReceiptReviewIcon(symbol, colors.onSurfaceVariant,
                    if (multiline) Modifier.align(Alignment.Top).padding(top = 12.dp).size(18.dp) else Modifier.size(18.dp))
                Box(
                    Modifier.weight(1f).then(if (multiline) Modifier.align(Alignment.Top).padding(vertical = 10.dp) else Modifier),
                ) {
                    if (value.isEmpty()) Text(placeholder, Modifier.clearAndSetSemantics {}, fontSize = 16.sp,
                        lineHeight = 22.sp, color = colors.onSurfaceVariant)
                    input()
                }
            }
        },
    )
}

@Composable
private fun ReceiptImportHint(message: String) {
    Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, lineHeight = 20.sp)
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
