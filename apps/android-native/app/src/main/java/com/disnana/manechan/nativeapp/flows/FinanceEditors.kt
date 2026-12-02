package com.disnana.manechan.nativeapp.flows

import android.text.InputType
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.disnana.manechan.nativeapp.R
import com.disnana.manechan.nativeapp.data.FinanceConflictException
import com.disnana.manechan.nativeapp.data.FinanceDomain
import com.disnana.manechan.nativeapp.data.FinanceRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private val editorDateLabel = DateTimeFormatter.ofPattern("yyyy年M月d日（E）", Locale.JAPAN)
private val maxExactYen = 9_007_199_254_740_991L
private val incomeTaxDescriptions = mapOf(
    "salary" to "勤務先から受け取る給与・賞与",
    "business" to "事業として営む活動から得た所得",
    "miscellaneous" to "公的年金など。他の所得区分に当てはまらないもの",
    "dividend" to "株式の配当や預貯金の利子をまとめて記録",
    "temporary" to "懸賞の賞金など、対価の性質を持たない一時的な所得",
    "non_taxable" to "非課税と確認した収入や贈与の記録用",
)
private val accountingSubjects = listOf(
    "消耗品費", "通信費", "旅費交通費", "地代家賃", "水道光熱費", "接待交際費", "会議費",
    "新聞図書費", "外注費", "広告宣伝費", "支払手数料", "損害保険料", "租税公課", "雑費",
)
private fun digits(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC)
    .filter { it in '0'..'9' }.take(16)
private fun JSONObject.putOrRemove(key: String, value: String) {
    put(key, if (value.isBlank()) JSONObject.NULL else value)
}
private fun JSONObject.putAmountOrRemove(key: String, value: Number?) {
    put(key, if (value == null || value.toDouble() == 0.0) JSONObject.NULL else value)
}
private fun JSONObject.previousAmount(key: String): String = (opt(key) as? Number)
    ?.toString()?.toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString().orEmpty()
private fun enteredAmount(text: String, initial: JSONObject?, key: String): Number? =
    if (initial != null && text == initial.previousAmount(key)) initial.opt(key) as? Number else text.toLongOrNull()

data class CardPaymentDraft(val cardId: String, val statementMonth: YearMonth)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TransactionRowActions(
    transaction: JSONObject,
    repository: FinanceRepository,
    onChanged: (JSONObject) -> Unit,
    onEdit: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var confirming by remember(transaction) { mutableStateOf(false) }
    var busy by remember(transaction) { mutableStateOf(false) }
    var error by remember(transaction) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val title = transaction.field("title")
    val id = transaction.field("id")
    when {
        error != null -> FinanceError(error, onDismiss)
        confirming -> FinanceConfirm(
            "取引を削除しますか？",
            title,
            onCancel = { if (!busy) onDismiss() },
            onConfirm = {
                if (!busy) {
                    busy = true
                    scope.launch {
                        try {
                            val next = withContext(Dispatchers.IO) {
                                repository.deleteTransaction(id, expected = transaction)
                            }
                            onChanged(next)
                            onDismiss()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (conflict: FinanceConflictException) {
                            refreshAfterConflict(repository, onChanged)
                            error = conflict.message ?: "取引が変更されました。"
                        } catch (_: Exception) {
                            error = "取引を削除できませんでした。"
                        } finally {
                            busy = false
                        }
                    }
                }
            },
            busy = busy,
        )
        else -> ModalBottomSheet(onDismissRequest = onDismiss,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Text(title, Modifier.padding(horizontal = 20.dp, vertical = 10.dp), fontWeight = FontWeight.Bold)
            TextButton(onClick = {
                onDismiss()
                onEdit(id)
            }, modifier = Modifier.fillMaxWidth()) { Text("編集") }
            TextButton(onClick = { confirming = true }, modifier = Modifier.fillMaxWidth()) {
                Text("削除", color = MaterialTheme.colorScheme.error)
            }
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("キャンセル") }
        }
    }
}

@Composable
fun TransactionEditorScreen(
    state: JSONObject,
    repository: FinanceRepository,
    transactionId: String?,
    onChanged: (JSONObject) -> Unit,
    onBack: () -> Unit,
    onAttachments: ((String) -> Unit)? = null,
    cardPayment: CardPaymentDraft? = null,
    presetAccountId: String? = null,
    activeLedgerId: String? = null,
    onSaved: (LocalDate, String, String) -> Unit,
) {
    val accountRows = remember(state) { FinanceDomain.rows(state, "accounts") }
    val accountsById = remember(accountRows) { accountRows.associateBy { it.field("id") } }
    val ledgers = remember(state) { FinanceDomain.ledgers(state) }
    val activeLedger = remember(ledgers, activeLedgerId) { ledgers.find { it.field("id") == activeLedgerId } }
    val paymentCard = cardPayment?.let { accountsById[it.cardId] }?.takeIf {
        it.field("type") == "credit" && transactionId == null
    }
    if (cardPayment != null && paymentCard == null) {
        FinanceEditorPage("カードの支払いを記録", onBack) { Text("対象のカードが見つかりません") }
        return
    }
    val draftAccount = remember(accountRows, ledgers, activeLedgerId, paymentCard, presetAccountId) {
        if (paymentCard != null) {
            accountRows.find { it.field("id") == paymentCard.field("linkedBankAccountId") && it.field("type") == "bank" }
                ?: accountRows.firstOrNull { it.field("type") == "bank" }
        } else {
            presetAccountId?.let(accountsById::get) ?: accountRows.firstOrNull {
                activeLedger != null && FinanceDomain.accountLedger(it, ledgers).field("id") == activeLedgerId
            } ?: accountRows.firstOrNull()
        }
    }
    val opened = rememberSaveable(transactionId) {
        val id = transactionId ?: return@rememberSaveable ""
        val transactions = state.optJSONArray("transactions") ?: return@rememberSaveable ""
        (0 until transactions.length()).firstNotNullOfOrNull { index ->
            transactions.getJSONObject(index).takeIf { it.field("id") == id }
        }?.toString().orEmpty()
    }
    val existing: JSONObject? = remember(opened) { opened.takeIf(String::isNotEmpty)?.let { JSONObject(it) } }
    if (transactionId != null && existing == null) {
        FinanceEditorPage("取引を編集", onBack) { Text("取引が見つかりません") }
        return
    }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val paymentKey = cardPayment?.let { "${it.cardId}:${it.statementMonth}" }.orEmpty()
    val paymentAmount = if (paymentCard != null && cardPayment != null) remember(paymentKey, state) {
        val due = cardStatement(paymentCard, FinanceDomain.rows(state, "transactions"), 0.0, cardPayment.statementMonth).remaining
        if (due in 1.0..maxExactYen.toDouble()) due.roundToLong().toString() else ""
    } else ""
    var draftId by rememberSaveable(transactionId, paymentKey) { mutableStateOf(transactionId ?: "tx_${UUID.randomUUID()}") }
    var kind by rememberSaveable(transactionId, paymentKey) {
        mutableStateOf(existing?.field("type")?.ifBlank { "expense" } ?: if (paymentCard != null) "transfer" else "expense")
    }
    val categories = remember(state, kind) { FinanceDomain.categories(state, kind) }
    var dateText by rememberSaveable(transactionId) { mutableStateOf(existing?.field("date")?.ifBlank { LocalDate.now().toString() } ?: LocalDate.now().toString()) }
    val date = runCatching { LocalDate.parse(dateText) }.getOrElse { LocalDate.now() }
    var category by rememberSaveable(transactionId, paymentKey) {
        mutableStateOf(existing?.field("categoryId") ?: categories.firstOrNull()?.field("id").orEmpty())
    }
    var accountId by rememberSaveable(transactionId, paymentKey, presetAccountId) {
        mutableStateOf(existing?.field("accountId") ?: draftAccount?.field("id").orEmpty())
    }
    var toAccount by rememberSaveable(transactionId, paymentKey) {
        mutableStateOf(existing?.field("toAccountId") ?: paymentCard?.field("id").orEmpty())
    }
    val initialLedger = remember(existing, accountsById, ledgers, activeLedger, paymentKey) {
        if (existing == null) {
            if (paymentCard == null) activeLedger?.field("id").orEmpty() else ""
        } else FinanceDomain.transactionLedger(existing, accountsById, ledgers).field("id")
    }
    var ledgerId by rememberSaveable(transactionId, paymentKey) { mutableStateOf(initialLedger) }
    var amount by rememberSaveable(transactionId, paymentKey) { mutableStateOf(existing?.previousAmount("amount") ?: paymentAmount) }
    var points by rememberSaveable(transactionId) { mutableStateOf(existing?.previousAmount("pointUsed").orEmpty()) }
    var transferFee by rememberSaveable(transactionId) { mutableStateOf(existing?.previousAmount("transferFee").orEmpty()) }
    var title by rememberSaveable(transactionId, paymentKey) {
        mutableStateOf(existing?.field("title") ?: if (paymentCard != null && cardPayment != null)
            "${paymentCard.field("name")} ${monthLabel(cardPayment.statementMonth)}の支払い" else "")
    }
    var memo by rememberSaveable(transactionId, paymentKey) { mutableStateOf(existing?.field("memo").orEmpty()) }
    var usage by rememberSaveable(transactionId, paymentKey, presetAccountId) {
        mutableStateOf(existing?.field("scope")?.ifBlank { "personal" } ?:
            if (paymentCard == null && (activeLedger?.field("kind") == "business" || draftAccount?.field("usageScope") == "business"))
                "business" else "personal")
    }
    var incomeTaxCategory by rememberSaveable(transactionId) { mutableStateOf(existing?.field("incomeTaxCategory").orEmpty()) }
    var withholding by rememberSaveable(transactionId) { mutableStateOf(existing?.previousAmount("withholdingTax").orEmpty()) }
    val selectedIncomeTaxCategory = incomeTaxCategory.ifEmpty { if (usage == "business") "business" else "" }
    val initialBusinessRatio = remember(existing) { existing?.previousAmount("businessRatio").orEmpty().ifEmpty { "100" } }
    var ratio by rememberSaveable(transactionId) { mutableStateOf(initialBusinessRatio) }
    var subject by rememberSaveable(transactionId) { mutableStateOf(existing?.field("accountingSubject").orEmpty()) }
    var counterparty by rememberSaveable(transactionId) { mutableStateOf(existing?.field("counterparty").orEmpty()) }
    var advance by rememberSaveable(transactionId) { mutableStateOf(existing?.optJSONObject("advance") != null) }
    var advanceFor by rememberSaveable(transactionId) { mutableStateOf(existing?.optJSONObject("advance")?.field("for").orEmpty()) }
    var choosing by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshedConflict by remember { mutableStateOf(false) }

    val transferAccounts = remember(accountRows) { accountRows.filter { it.field("type") != "debit" } }
    val from = remember(accountRows, accountId) { accountRows.find { it.field("id") == accountId } }
    val to = remember(accountRows, toAccount) { accountRows.find { it.field("id") == toAccount } }
    val ledger = remember(ledgerId, accountId, usage, accountsById, ledgers) {
        FinanceDomain.transactionLedger(
            JSONObject().put("accountId", accountId).put("ledgerId", ledgerId).put("scope", usage),
            accountsById, ledgers,
        )
    }
    val targetBillingMonth = when {
        kind != "transfer" || to?.field("type") != "credit" -> ""
        existing != null && existing.field("toAccountId") == toAccount -> existing.field("targetBillingMonth")
        paymentCard != null && cardPayment != null && paymentCard.field("id") == toAccount -> cardPayment.statementMonth.toString()
        else -> ""
    }
    val categoryDetails = remember(state, category) {
        category.takeIf { it.isNotBlank() }?.let { FinanceDomain.category(state, it) }
    }
    val categoryName = categoryDetails?.field("name")
    val businessExpense = kind == "expense" && usage == "business" && !advance
    val accountingSubject = subject.ifBlank { categoryDetails?.field("defaultAccountingSubject").orEmpty() }
    val businessRatio = ratio.toDoubleOrNull()?.takeIf(Double::isFinite)?.coerceIn(0.0, 100.0)?.roundToInt() ?: 0
    val enteredPoints = enteredAmount(points, existing, "pointUsed")
    val paidPoints = enteredPoints?.toDouble() ?: 0.0
    val showPoints = kind == "expense" || kind == "transfer" && to?.field("type") == "credit"
    val typeName = transactionTypes.toMap()[kind] ?: "支出"
    BackHandler(enabled = busy) {}

    fun save(keepEditing: Boolean) {
        if (busy) return
        val entered = enteredAmount(amount, existing, "amount")
        val value = entered?.toDouble()
        val fee = enteredAmount(transferFee, existing, "transferFee")
        val tax = enteredAmount(withholding, existing, "withholdingTax")
        val problem = when {
            from == null -> "口座を選択してください"
            from.field("type") == "debit" && accountRows.none { it.field("id") == from.field("linkedBankAccountId") } ->
                "デビットカードの引落口座を設定してください"
            kind == "transfer" && (to == null || accountId == toAccount || from.field("type") == "debit" || to.field("type") == "debit") ->
                "出金元と異なる入金先を選択してください"
            kind != "transfer" && category.isBlank() -> "カテゴリを選んでください"
            value == null || !value.isFinite() || value <= 0 || value > maxExactYen -> "金額を入力してください"
            showPoints && paidPoints > value -> "ポイント充当額は合計金額以下で入力してください"
            kind == "income" && withholding.isNotEmpty() && withholding != existing?.previousAmount("withholdingTax") &&
                (tax == null || tax.toDouble() > maxExactYen) -> "源泉徴収税額を確認してください"
            else -> null
        }
        if (problem != null) { error = problem; return }

        val selected = if (kind == "transfer") "transfer" else category
        val fallbackTitle = FinanceDomain.category(state, selected).field("name").ifBlank { typeName }
        val record = existing?.let { JSONObject(it.toString()) } ?: JSONObject()
        record.put("id", draftId).put("type", kind).put("amount", entered).put("date", dateText).put("categoryId", selected)
            .put("accountId", accountId).put("title", title.trim().ifBlank { fallbackTitle })
        record.putOrRemove("memo", memo.trim())
        record.put("ledgerId", ledger.field("id"))
        record.putOrRemove("toAccountId", if (kind == "transfer") toAccount else "")
        record.putOrRemove("targetBillingMonth", targetBillingMonth)
        record.put("isPrepayment", when {
            targetBillingMonth.isBlank() -> JSONObject.NULL
            existing != null && existing.field("toAccountId") == toAccount -> existing.opt("isPrepayment") ?: JSONObject.NULL
            paymentCard != null -> targetBillingMonth > dateText.take(7)
            else -> JSONObject.NULL
        })
        record.putAmountOrRemove("transferFee", if (kind == "transfer") fee else null)
        record.putAmountOrRemove("pointUsed", if (showPoints) enteredPoints else null)
        record.putOrRemove("incomeTaxCategory", if (kind == "income") selectedIncomeTaxCategory else "")
        record.putAmountOrRemove("withholdingTax", if (kind == "income") tax else null)
        record.put("businessRatio", if (businessExpense) businessRatio else JSONObject.NULL)
        record.putOrRemove("accountingSubject", if (businessExpense) accountingSubject else "")
        record.putOrRemove("counterparty", counterparty.trim())
        record.putOrRemove("scope", if (kind == "expense" && advance) "personal" else usage)
        if (kind == "expense" && advance) {
            val data = record.optJSONObject("advance") ?: JSONObject()
            data.put("for", advanceFor.trim().ifBlank { "未設定" })
            record.put("advance", data)
        } else record.put("advance", JSONObject.NULL)
        focus.clearFocus()
        busy = true
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { repository.upsertTransaction(record, expected = existing) }
                onChanged(saved)
                onSaved(date, record.getString("type"), record.getString("ledgerId"))
                if (keepEditing) {
                    draftId = "tx_${UUID.randomUUID()}"
                    amount = ""; points = ""; transferFee = ""; title = ""; memo = ""; advanceFor = ""; advance = false
                } else onBack()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (conflict: FinanceConflictException) {
                refreshedConflict = refreshAfterConflict(repository, onChanged)
                error = conflict.message
            } catch (_: Exception) {
                error = "取引を保存できませんでした。入力内容と端末の空き容量を確認してください。"
            } finally { busy = false }
        }
    }

    val pageTitle = if (paymentCard != null) "カードの支払いを記録"
        else "${typeName}を${if (existing == null) "記録" else "編集"}"
    FinanceEditorPage(pageTitle, { if (!busy) onBack() }, {
        if (existing != null) FinanceIconAction("取引を削除", Glyph.Delete, { if (!busy) confirmDelete = true })
        FinanceIconAction(if (existing == null) "取引を登録" else "取引を保存", Glyph.Check, { save(false) })
    }) {
        if (paymentCard == null) FinanceSegment(transactionTypes, kind) { next ->
            if (kind != next) {
                kind = next
                category = FinanceDomain.categories(state, next).firstOrNull()?.field("id").orEmpty()
                if (next == "transfer") {
                    val fromId = transferAccounts.find { it.field("id") == accountId }?.field("id")
                        ?: transferAccounts.firstOrNull()?.field("id").orEmpty()
                    accountId = fromId
                    if (toAccount == fromId || transferAccounts.none { it.field("id") == toAccount }) {
                        toAccount = transferAccounts.firstOrNull { it.field("id") != fromId }?.field("id").orEmpty()
                    }
                } else toAccount = ""
            }
        }
        FinanceCard {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                FinanceIconAction("前の日", Glyph.Left, { dateText = date.minusDays(1).toString() }, outlined = false)
                TextButton(onClick = {
                    focus.clearFocus()
                    choosing = "date"
                }, modifier = Modifier.weight(1f)) { Text(date.format(editorDateLabel), fontWeight = FontWeight.SemiBold) }
                FinanceIconAction("次の日", Glyph.Right, { dateText = date.plusDays(1).toString() }, outlined = false)
            }
        }
        FinanceCard {
            if (kind != "transfer") FinanceField("カテゴリ", categoryName ?: "選択", Glyph.Receipt, onClick = { choosing = "category" })
            FinanceField(
                when (kind) { "income" -> "入金先"; "transfer" -> "出金元"; else -> "支払い方法" },
                from?.field("name") ?: "選択", Glyph.Wallet, from?.let { accountTypeName(it.field("type")) },
                { choosing = "from" },
            )
            if (kind == "transfer") FinanceField("入金先", to?.field("name") ?: "選択", Glyph.Bank,
                to?.let { accountTypeName(it.field("type")) }, { choosing = "to" })
            FinanceField("家計グループ", ledger.field("name"), Glyph.Group, onClick = { choosing = "ledger" })
            if (targetBillingMonth.isNotBlank()) {
                val billed = runCatching { YearMonth.parse(targetBillingMonth) }.getOrNull()
                if (billed != null) Text("${monthLabel(billed)}の請求への支払い",
                    Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            }
            if (kind == "expense" && from != null && from.field("type") == "credit") {
                val billed = cardBillingMonth(from, date)
                Text("${billed.year}年${billed.monthValue}月分の請求", Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            }
        }
        FinanceCard {
            FinanceInput(if (kind == "transfer" && to?.field("type") == "credit") "カードへの支払総額" else "金額",
                amount, { amount = digits(it) }, Glyph.Yen, "0", numeric = true, amountStyle = true)
            if (showPoints) {
                FinanceInput("うちポイント充当（任意）", points, { points = digits(it) }, Glyph.Yen, "0", "円", numeric = true)
                if (paidPoints > 0) {
                    val remaining = (enteredAmount(amount, existing, "amount")?.toDouble() ?: 0.0) - paidPoints
                    val guidance = if (remaining < 0) "ポイント充当額は合計金額以下で入力してください"
                    else "${if (kind == "transfer") "口座からの出金額" else "実支払額"} ${yen(remaining)}"
                    Text(guidance, Modifier.padding(horizontal = 16.dp), color = if (remaining < 0) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                }
            }
            if (kind == "transfer") FinanceInput("振替手数料（任意）", transferFee, { transferFee = digits(it) }, Glyph.Yen, "0", "円", numeric = true)
            FinanceInput("取引内容（任意）", title, { title = it }, Glyph.Text, "取引の名前")
            FinanceInput("メモ（任意）", memo, { memo = it }, Glyph.Text, "補足があれば入力", oneLine = false)
        }
        if (kind != "transfer") FinanceCard {
            Box(Modifier.padding(8.dp)) {
                FinanceSegment(listOf("personal" to "個人", "business" to "事業"), usage, prominent = true) { usage = it }
            }
            if (kind == "income") {
                IncomeTaxCategoryField(selectedIncomeTaxCategory, enabled = !busy) {
                    focus.clearFocus()
                    choosing = "incomeTax"
                }
                FinanceInput("源泉徴収税額", withholding, { withholding = digits(it) }, Glyph.Text,
                    "明細に記載の税額", unit = "円", numeric = true, optional = true, iconResource = R.drawable.settings_description)
            }
            if (usage == "business" && !businessExpense) TransactionCounterpartyField(counterparty) { counterparty = it }
        }
        if (businessExpense) {
            BusinessExpenseBreakdown(accountingSubject, ratio, businessRatio,
                enteredAmount(amount, existing, "amount")?.toDouble(), onSubject = {
                    focus.clearFocus()
                    choosing = "accountingSubject"
                }, onRatio = { value ->
                    ratio = digits(value).toLongOrNull()?.coerceAtMost(100L)?.toString().orEmpty()
                },
            ) { TransactionCounterpartyField(counterparty) { counterparty = it } }
        }
        if (kind == "expense") FinanceCard {
            FinanceSwitch("立て替え（あとで回収）", advance) { advance = it }
            if (advance) FinanceInput("立て替えた相手（任意）", advanceFor, { advanceFor = it }, Glyph.Text, "例：田中さん")
        }
        if (existing != null && onAttachments != null) FinanceCard {
            FinanceField("添付画像", "確認・追加", Glyph.Attachment, onClick = {
                if (!busy) {
                    val changed = kind != existing.field("type") || dateText != existing.field("date") ||
                        category != existing.field("categoryId") || accountId != existing.field("accountId") ||
                        toAccount != existing.field("toAccountId") || ledgerId != initialLedger ||
                        amount != existing.previousAmount("amount") || points != existing.previousAmount("pointUsed") ||
                        transferFee != existing.previousAmount("transferFee") || title != existing.field("title") ||
                        memo != existing.field("memo") || usage != existing.field("scope").ifBlank { "personal" } ||
                        incomeTaxCategory != existing.field("incomeTaxCategory") || withholding != existing.previousAmount("withholdingTax") ||
                        ratio != initialBusinessRatio || subject != existing.field("accountingSubject") ||
                        counterparty != existing.field("counterparty") ||
                        advance != (existing.optJSONObject("advance") != null) ||
                        advanceFor != existing.optJSONObject("advance")?.field("for").orEmpty()
                    if (changed) error = "変更を保存してから、添付画像を開いてください。"
                    else onAttachments(existing.field("id"))
                }
            })
        }
        if (existing == null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { save(false) }, enabled = !busy, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text("登録") }
                if (paymentCard == null) OutlinedButton(
                    onClick = { save(true) }, enabled = !busy, modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                ) { Text("続けて登録", maxLines = 1) }
            }
        }
    }

    fun closePicker() { choosing = null }
    fun chooseAccount(rows: List<JSONObject>) = rows.map { it.field("id") to it.field("name") }
    when (choosing) {
        "date" -> FinanceDateDialog(date, ::closePicker) { dateText = it.toString() }
        "incomeTax" -> IncomeTaxCategoryPicker(selectedIncomeTaxCategory, ::closePicker) { incomeTaxCategory = it }
        "accountingSubject" -> FinanceChoices("勘定科目", accountingSubjects.map { it to it }, accountingSubject, ::closePicker) { subject = it }
        "category" -> FinanceChoices("カテゴリ", categories.map { it.field("id") to it.field("name") }, category, ::closePicker) { category = it }
        "from" -> FinanceChoices("口座を選ぶ", chooseAccount(if (kind == "transfer") transferAccounts.filter { it.field("id") != toAccount } else accountRows),
            accountId, ::closePicker) { accountId = it }
        "to" -> FinanceChoices("入金先", chooseAccount(transferAccounts.filter { it.field("id") != accountId }),
            toAccount, ::closePicker) { toAccount = it }
        "ledger" -> FinanceChoices("家計グループ", chooseAccount(ledgers), ledger.field("id"), ::closePicker) {
            ledgerId = it
            usage = if (ledgers.find { row -> row.field("id") == it }?.field("kind") == "business") "business" else "personal"
        }
    }
    if (confirmDelete && existing != null) FinanceConfirm("取引を削除しますか？", existing.field("title"),
        { confirmDelete = false }, {
            if (!busy) {
                confirmDelete = false; busy = true
                scope.launch {
                    try {
                        onChanged(withContext(Dispatchers.IO) { repository.deleteTransaction(existing.field("id"), expected = existing) })
                        onBack()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (conflict: FinanceConflictException) {
                        refreshedConflict = refreshAfterConflict(repository, onChanged)
                        error = conflict.message
                    } catch (_: Exception) { error = "取引を削除できませんでした。"
                    } finally { busy = false }
                }
            }
        })
    FinanceError(error) {
        error = null
        if (refreshedConflict) onBack()
    }
}

@Composable
private fun BusinessExpenseBreakdown(
    subject: String, ratio: String, percentage: Int, gross: Double?,
    onSubject: () -> Unit, onRatio: (String) -> Unit, counterparty: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val validGross = gross?.takeIf { it in 1.0..maxExactYen.toDouble() && it % 1.0 == 0.0 }
    var ratioFocused by remember { mutableStateOf(false) }
    FinanceCard(border = true) {
        Text("経費の内訳", Modifier.padding(horizontal = 14.dp, vertical = 10.dp).semantics { heading() },
            fontSize = 15.sp, fontWeight = FontWeight.Bold)
        FinanceField("勘定科目", subject.ifBlank { "選択する" }, null, onClick = onSubject)
        HorizontalDivider(color = colors.outline, thickness = Dp.Hairline)
        Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("事業で使った割合", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text("0〜100%", color = colors.onSurfaceVariant, fontSize = 12.sp)
            }
            val shape = RoundedCornerShape(8.dp)
            Row(Modifier.background(colors.surfaceVariant, shape)
                .border(1.dp, if (ratioFocused) colors.primary else colors.outline, shape)
                .padding(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.guide_pie_chart), contentDescription = null,
                    tint = colors.onSurfaceVariant, modifier = Modifier.size(16.dp))
                BasicTextField(ratio, onRatio,
                    Modifier.widthIn(min = 50.dp, max = 54.dp).heightIn(min = 46.dp)
                        .onFocusChanged { ratioFocused = it.isFocused }.semantics { contentDescription = "事業で使った割合" },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface, fontSize = 19.sp,
                        fontWeight = FontWeight.Bold, textAlign = TextAlign.Right, fontFeatureSettings = "tnum"),
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    cursorBrush = SolidColor(colors.primary),
                    decorationBox = { field -> Box(contentAlignment = Alignment.Center) { field() } },
                )
                Text("%", color = colors.onSurfaceVariant, fontSize = 14.sp)
            }
        }
        HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = colors.outline, thickness = Dp.Hairline)
        Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("経費算入額", color = colors.onSurfaceVariant, fontSize = 13.sp)
                if (validGross != null) Text("${yen(validGross)} × $percentage%", color = colors.onSurfaceVariant, fontSize = 12.sp)
            }
            Text(validGross?.let { yen((it * (percentage / 100.0)).roundToLong().toDouble()) } ?: "—",
                Modifier.semantics { liveRegion = LiveRegionMode.Polite }, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"))
        }
        HorizontalDivider(color = colors.outline, thickness = Dp.Hairline)
        counterparty()
    }
}

@Composable
private fun TransactionCounterpartyField(value: String, onChange: (String) -> Unit) {
    FinanceInput("取引先", value, onChange, Glyph.Text, "会社名など", optional = true)
}

@Composable
private fun IncomeTaxCategoryField(selected: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    val selectedLabel = incomeLabels[selected]
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).clip(shape)
            .border(1.dp, colors.primary, shape).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "所得区分 ${selectedLabel ?: "未設定"}" }.padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("所得区分", Modifier.weight(0.3f), color = colors.onSurfaceVariant, fontSize = 14.sp)
            Text(selectedLabel ?: "選択する", Modifier.weight(0.7f), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            FinanceGlyph(Glyph.Down, colors.primary, Modifier.size(14.dp))
        }
        Text(incomeTaxDescriptions[selected] ?: "税務集計に使う区分を選べます",
            color = colors.onSurfaceVariant, fontSize = 12.sp, lineHeight = 17.sp)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun IncomeTaxCategoryPicker(selected: String, onClose: () -> Unit, onSelect: (String) -> Unit) {
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 14.dp)) {
            Text("所得区分", Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text("税務集計に使う区分です。副業の所得区分などは、収入の実態に応じて確認してください。",
                Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp)
            for ((id, label) in incomeLabels) {
                ListItem(
                    modifier = Modifier.clickable(role = Role.Button) { onSelect(id); onClose() },
                    headlineContent = { Text(label) },
                    supportingContent = { Text(incomeTaxDescriptions.getValue(id)) },
                    trailingContent = if (id == selected) {
                        { FinanceGlyph(Glyph.Check, MaterialTheme.colorScheme.primary, Modifier.size(18.dp)) }
                    } else null,
                )
            }
        }
    }
}

@Composable
fun AccountEditorScreen(
    state: JSONObject,
    repository: FinanceRepository,
    accountId: String?,
    onChanged: (JSONObject) -> Unit,
    onBack: () -> Unit,
    createCard: Boolean = false,
    activeLedgerId: String? = null,
) {
    val opened = rememberSaveable(accountId) {
        FinanceDomain.rows(state, "accounts").find { accountId != null && it.field("id") == accountId }?.toString().orEmpty()
    }
    val existing: JSONObject? = remember(opened) { opened.takeIf(String::isNotEmpty)?.let { JSONObject(it) } }
    if (accountId != null && existing == null) {
        FinanceEditorPage("口座の設定", onBack) { Text("口座が見つかりません") }
        return
    }
    val banks = remember(state) { FinanceDomain.rows(state, "accounts").filter { it.field("type") == "bank" } }
    val ledgers = remember(state) { FinanceDomain.ledgers(state) }
    val used = remember(state, accountId) {
        accountId != null && FinanceDomain.rows(state, "transactions").any {
            it.field("accountId") == accountId || it.field("toAccountId") == accountId
        }
    }
    val usedDebit = remember(state, accountId) {
        accountId != null && FinanceDomain.rows(state, "transactions").any { it.field("accountId") == accountId }
    }
    val selectedLedger = ledgers.find { it.field("id") == activeLedgerId }
    val scope = rememberCoroutineScope()
    val draftId = rememberSaveable(accountId, createCard) { accountId ?: "acc_${UUID.randomUUID()}" }
    var kind by rememberSaveable(accountId, createCard) { mutableStateOf(existing?.field("type") ?: if (createCard) "credit" else "bank") }
    var name by rememberSaveable(accountId) { mutableStateOf(existing?.field("name").orEmpty()) }
    var institution by rememberSaveable(accountId) { mutableStateOf(existing?.field("institution").orEmpty()) }
    var balance by rememberSaveable(accountId) { mutableStateOf(existing?.previousAmount("initialBalance").orEmpty()) }
    var ledgerId by rememberSaveable(accountId) {
        mutableStateOf(existing?.field("ledgerId")?.takeIf(String::isNotBlank) ?: selectedLedger?.field("id")
            ?: if (createCard || existing?.field("type") in setOf("credit", "debit")) {
                ledgers.firstOrNull()?.field("id").orEmpty()
            } else "")
    }
    val originalBank = existing?.field("linkedBankAccountId").orEmpty()
    var linkedBank by rememberSaveable(accountId, createCard) {
        mutableStateOf(if (existing == null && createCard) banks.firstOrNull()?.field("id").orEmpty() else originalBank)
    }
    var closingDay by rememberSaveable(accountId) {
        mutableStateOf(existing?.previousAmount("closingDay")?.ifBlank { "31" } ?: "31")
    }
    var paymentDay by rememberSaveable(accountId) {
        mutableStateOf(existing?.previousAmount("paymentDay")?.ifBlank { "27" } ?: "27")
    }
    var paymentOffset by rememberSaveable(accountId) { mutableStateOf(existing?.previousAmount("paymentMonthOffset")?.ifBlank { "1" } ?: "1") }
    var limit by rememberSaveable(accountId) { mutableStateOf(existing?.previousAmount("creditLimit").orEmpty()) }
    var warningDays by rememberSaveable(accountId) {
        mutableStateOf(existing?.previousAmount("paymentWarningDays")?.ifBlank { "0" } ?: "0")
    }
    var currency by rememberSaveable(accountId) { mutableStateOf(existing?.field("currency")?.ifBlank { "JPY" } ?: "JPY") }
    var rate by rememberSaveable(accountId) { mutableStateOf(existing?.takeIf { it.has("fxRateToJpy") }?.field("fxRateToJpy").orEmpty()) }
    var choosing by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshedConflict by remember { mutableStateOf(false) }
    val isCard = kind == "credit" || kind == "debit"
    val bank = banks.find { it.field("id") == linkedBank }
    val ledger = ledgers.find { it.field("id") == ledgerId }
    val fixedBank = existing?.field("type") == "debit" && usedDebit && banks.any { it.field("id") == originalBank }
    val focus = LocalFocusManager.current
    BackHandler(enabled = busy) {}

    fun save() {
        if (busy) return
        val initial = existing?.opt("initialBalance") as? Number
        val starting: Number? = when {
            isCard -> initial ?: 0L
            balance.isEmpty() || balance == "-" -> 0L
            else -> enteredAmount(balance, existing, "initialBalance")
        }
        val exchangeRate = rate.toDoubleOrNull()
        val creditLimit = enteredAmount(limit, existing, "creditLimit")
        val issue = when {
            name.isBlank() -> if (isCard) "カード名を入力してください" else "口座名を入力してください"
            kind == "debit" && bank == null -> "引落口座を選んでください"
            fixedBank && linkedBank != originalBank -> "記録済みの決済は現在の引落口座に紐づいています。"
            kind == "credit" && creditLimit != null && creditLimit.toDouble() !in 0.0..maxExactYen.toDouble() ->
                "利用限度額を確認してください"
            starting == null || !starting.toDouble().isFinite() || kotlin.math.abs(starting.toDouble()) > maxExactYen ->
                "開始残高を確認してください"
            kind == "credit" && closingDay.isNotBlank() && (closingDay.toIntOrNull() ?: 0) !in 1..31 -> "締め日は1日から31日で入力してください"
            kind == "credit" && paymentDay.isNotBlank() && (paymentDay.toIntOrNull() ?: 0) !in 1..31 -> "支払日は1日から31日で入力してください"
            kind == "foreign_bank" && currency != "JPY" && rate.isNotBlank() &&
                (exchangeRate == null || !exchangeRate.isFinite() || exchangeRate <= 0) -> "円換算レートを確認してください"
            else -> null
        }
        if (issue != null) { error = issue; return }
        val record = existing?.let { JSONObject(it.toString()) } ?: JSONObject()
        record.put("id", draftId).put("name", name.trim()).put("type", kind).put("initialBalance", requireNotNull(starting))
        record.putOrRemove("institution", institution.trim())
        record.putOrRemove("ledgerId", ledgerId)
        if (isCard) record.putOrRemove("linkedBankAccountId", bank?.field("id").orEmpty())
        if (kind == "credit") {
            record.put("closingDay", closingDay.toIntOrNull() ?: 31)
            record.put("paymentDay", paymentDay.toIntOrNull() ?: 27)
            record.put("paymentMonthOffset", paymentOffset.toIntOrNull()?.coerceIn(1, 2) ?: 1)
            record.putAmountOrRemove("creditLimit", creditLimit)
            record.putAmountOrRemove("paymentWarningDays", enteredAmount(warningDays, existing, "paymentWarningDays"))
        }
        if (kind == "foreign_bank") {
            record.put("currency", currency)
            if (currency == "JPY" || exchangeRate == null) record.put("fxRateToJpy", JSONObject.NULL)
            else record.put("fxRateToJpy", exchangeRate)
        }
        focus.clearFocus()
        busy = true
        scope.launch {
            try {
                onChanged(withContext(Dispatchers.IO) { repository.upsertAccount(record, expected = existing) })
                onBack()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (conflict: FinanceConflictException) {
                refreshedConflict = refreshAfterConflict(repository, onChanged)
                error = conflict.message
            } catch (_: Exception) { error = "口座を保存できませんでした。入力内容と端末の空き容量を確認してください。"
            } finally { busy = false }
        }
    }

    FinanceEditorPage(
        if (existing != null) if (isCard) "カード設定" else "口座の設定" else if (isCard) "カードを追加" else "口座を追加",
        { if (!busy) onBack() }, {
            IconButton(onClick = ::save, enabled = !busy, modifier = Modifier.size(44.dp)
                .semantics { contentDescription = "保存" }) {
                Icon(painterResource(R.drawable.account_editor_check), contentDescription = null,
                    modifier = Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
            }
        },
    ) {
        if (isCard && existing == null) {
            FinanceSegment(listOf("credit" to "クレジット", "debit" to "デビット"), kind) { kind = it }
        }
        FinanceCard {
            if (!isCard) AccountEditorChoice("種類", accountTypeName(kind),
                icon = { AccountEditorTypeBadge(kind) }, onClick = if (existing == null) ({ choosing = "type" }) else null)
            FinanceInput(if (isCard) "カード名" else "口座名", name, { name = it },
                if (isCard) Glyph.Card else Glyph.Text, if (isCard) "例：メインカード" else "例：生活費口座",
                iconResource = if (isCard) accountTypeIcon(kind) else R.drawable.account_editor_subject)
            FinanceInput(if (isCard) "発行会社" else "金融機関", institution, { institution = it },
                Glyph.Bank, if (isCard) "カード会社名" else "金融機関・サービス名", optional = true,
                iconResource = if (isCard) R.drawable.account_editor_business else accountTypeIcon("bank"))
            if (!isCard) {
                FinanceInput("開始残高", balance, { balance = startingBalanceInput(it) }, Glyph.Yen, "0", "円",
                    numeric = true, signedNumeric = true, iconResource = R.drawable.account_editor_currency_yen)
            }
            AccountEditorChoice("家計グループ", ledger?.field("name") ?: "選択",
                icon = ledger?.let { choice -> { AccountEditorLedgerBadge(choice) } }, onClick = { choosing = "ledger" })
            if (isCard) AccountEditorChoice("引落口座", bank?.field("name") ?: "未選択",
                onClick = if (fixedBank) null else ({
                    if (kind == "debit" && banks.isEmpty()) error = "登録済みの銀行口座がありません。"
                    else choosing = "bank"
                }))
        }
        if (!isCard) Text("開始残高は、記録を付け始める時点の残高です。以降の収支で増減します。",
            Modifier.padding(horizontal = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        if (kind == "credit") FinanceCard {
            AccountEditorChoice("締め日", cardDayLabel(closingDay.toIntOrNull() ?: 31),
                onClick = { choosing = "closingDay" })
            AccountEditorChoice("支払日", cardDayLabel(paymentDay.toIntOrNull() ?: 27),
                onClick = { choosing = "paymentDay" })
            AccountEditorChoice("支払月", if (paymentOffset == "2") "翌々月" else "翌月",
                onClick = { choosing = "paymentOffset" })
            FinanceInput("利用限度額", limit, { limit = digits(it) }, Glyph.Yen, "", "円",
                numeric = true, optional = true, iconResource = R.drawable.account_editor_currency_yen)
            AccountEditorChoice("支払日前の警告",
                if (warningDays.toIntOrNull()?.let { it > 0 } == true) "${warningDays}日前" else "オフ",
                detail = "期日が近づくとホームに表示", onClick = { choosing = "warningDays" })
        }
        if (fixedBank) Text("記録済みの決済は現在の引落口座に紐づいています。",
            Modifier.padding(horizontal = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        if (kind == "foreign_bank") FinanceCard {
            FinanceField("通貨", currency, Glyph.Yen, onClick = { choosing = "currency" })
            if (currency != "JPY") FinanceInput("参考円換算レート（任意）", rate, { input ->
                rate = Normalizer.normalize(input, Normalizer.Form.NFKC).filter { it in '0'..'9' || it == '.' }.take(12)
            }, Glyph.Yen, "1単位あたりの円", keyboardType = KeyboardType.Decimal)
        }
        if (existing != null) FinanceCard {
            TextButton(onClick = {
                if (used) error = "取引が記録されている口座は削除できません。"
                else confirmDelete = true
            }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(if (isCard) "このカードを削除" else "この口座を削除", color = MaterialTheme.colorScheme.error)
            }
        }
    }

    fun closePicker() { choosing = null }
    when (choosing) {
        "type" -> FinanceChoices("口座の種類", accountTypes.filter { it.first !in listOf("credit", "debit") },
            kind, ::closePicker, leading = { type -> AccountEditorTypeBadge(type) }) { kind = it }
        "ledger" -> FinanceChoices("家計グループ", ledgers.map { it.field("id") to it.field("name") }, ledgerId, ::closePicker,
            leading = { id -> LedgerIcon(ledgers.find { it.field("id") == id }, Modifier.size(20.dp)) }) { ledgerId = it }
        "bank" -> FinanceChoices("引落口座",
            banks.map { it.field("id") to it.field("name") } + if (kind == "credit") listOf("" to "指定なし") else emptyList(),
            linkedBank, ::closePicker) { linkedBank = it }
        "closingDay" -> FinanceChoices("締め日", (1..31).map { it.toString() to cardDayLabel(it) },
            closingDay, ::closePicker) { closingDay = it }
        "paymentDay" -> FinanceChoices("支払日", (1..31).map { it.toString() to cardDayLabel(it) },
            paymentDay, ::closePicker) { paymentDay = it }
        "paymentOffset" -> FinanceChoices("支払月", listOf("1" to "翌月", "2" to "翌々月"),
            paymentOffset, ::closePicker) { paymentOffset = it }
        "warningDays" -> FinanceChoices("支払日前の警告", listOf("0" to "オフ") + listOf(1, 3, 7).map {
            it.toString() to "${it}日前"
        }, warningDays, ::closePicker) { warningDays = it }
        "currency" -> FinanceChoices("通貨", listOf("JPY" to "日本円", "USD" to "米ドル", "EUR" to "ユーロ", "GBP" to "英ポンド", "AUD" to "豪ドル"),
            currency, ::closePicker) { currency = it }
    }

    if (confirmDelete && existing != null) FinanceConfirm(if (isCard) "カードを削除しますか？" else "口座を削除しますか？",
        existing.field("name"), { confirmDelete = false }, {
            if (!busy) {
                confirmDelete = false; busy = true
                scope.launch {
                    try {
                        onChanged(withContext(Dispatchers.IO) { repository.deleteAccount(existing.field("id"), expected = existing) })
                        onBack()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (conflict: FinanceConflictException) {
                        refreshedConflict = refreshAfterConflict(repository, onChanged)
                        error = conflict.message
                    } catch (_: Exception) { error = "口座を削除できませんでした。"
                    } finally { busy = false }
                }
            }
        })
    FinanceError(error) {
        error = null
        if (refreshedConflict) onBack()
    }
}

@Composable
fun CardStatementEditorScreen(
    state: JSONObject,
    repository: FinanceRepository,
    accountId: String,
    statementMonth: YearMonth,
    onChanged: (JSONObject) -> Unit,
    onBack: () -> Unit,
) {
    val monthKey = statementMonth.toString()
    val opened = rememberSaveable(accountId, monthKey) {
        FinanceDomain.rows(state, "accounts").find {
            it.field("id") == accountId && it.field("type") == "credit"
        }?.toString().orEmpty()
    }
    val current = remember(opened) { opened.takeIf(String::isNotEmpty)?.let { JSONObject(it) } }
    if (current == null || !Regex("[0-9]{4}-(0[1-9]|1[0-2])").matches(monthKey)) {
        FinanceEditorPage("確定した請求額", onBack) { Text("対象の請求月が見つかりません") }
        return
    }
    val entered = confirmedCardCharge(current, statementMonth)
    var amount by rememberSaveable(accountId, monthKey) { mutableStateOf(entered?.toLong()?.toString().orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshedConflict by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    BackHandler(enabled = busy) {}

    fun save(useEstimate: Boolean) {
        if (busy) return
        val confirmed = amount.toLongOrNull()
        if (!useEstimate && (confirmed == null || confirmed !in 0..maxExactYen)) {
            error = "確定した請求額を確認してください。"
            return
        }
        val charges = JSONObject(current.optJSONObject("confirmedBillings")?.toString() ?: "{}")
        if (useEstimate) charges.remove(monthKey) else charges.put(monthKey, confirmed)
        val patch = JSONObject().put("id", accountId).put("confirmedBillings", charges)
        focus.clearFocus()
        busy = true
        scope.launch {
            try {
                onChanged(withContext(Dispatchers.IO) { repository.upsertAccount(patch, expected = current) })
                onBack()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (conflict: FinanceConflictException) {
                refreshedConflict = refreshAfterConflict(repository, onChanged)
                error = conflict.message
            } catch (_: Exception) {
                error = "確定した請求額を保存できませんでした。"
            } finally {
                busy = false
            }
        }
    }

    FinanceEditorPage("確定した請求額", { if (!busy) onBack() }) {
        Text("${current.field("name")} · ${monthLabel(statementMonth)}支払分", fontSize = 17.sp, fontWeight = FontWeight.Bold)
        FinanceCard {
            FinanceInput("確定した請求額", amount, { amount = digits(it) }, Glyph.Yen, "0", "円", numeric = true)
        }
        Text("カード明細の請求総額を入力します。記帳済みの支払いは自動で差し引きます。ポイントを使う場合は、充当前の請求額を入力してください。",
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
        Button(onClick = { save(false) }, enabled = !busy && amount.isNotBlank(),
            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) { Text("確定額を保存") }
        if (entered != null) FinanceCard {
            TextButton(onClick = { save(true) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text("利用履歴からの見込みに戻す")
            }
        }
    }
    FinanceError(error) {
        error = null
        if (refreshedConflict) onBack()
    }
}

private suspend fun refreshAfterConflict(repository: FinanceRepository, onChanged: (JSONObject) -> Unit): Boolean =
    try {
        val current = withContext(Dispatchers.IO) { repository.load() }
        onChanged(current)
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

@Composable
private fun FinanceEditorPage(
    title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize().imePadding()) {
        FinanceToolbar(title, onBack, actions)
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp), content = content,
        )
    }
}

@Composable
private fun FinanceField(label: String, value: String, glyph: Glyph?, detail: String? = null, onClick: (() -> Unit)? = null) {
    val palette = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = 62.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Text(label, Modifier.weight(0.62f), color = palette.onSurfaceVariant, fontSize = 13.sp)
        if (glyph != null) FinanceBadge(glyph)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(value, color = palette.onSurface, fontWeight = FontWeight.SemiBold)
            if (detail != null) Text(detail, color = palette.onSurfaceVariant, fontSize = 12.sp)
        }
        if (onClick != null) FinanceGlyph(Glyph.Down, palette.onSurfaceVariant, Modifier.size(13.dp))
    }
}

@Composable
private fun AccountEditorChoice(
    label: String, value: String, icon: (@Composable () -> Unit)? = null,
    detail: String? = null, onClick: (() -> Unit)? = null,
) {
    val palette = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()
        .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
        .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.CenterStart) {
        val valueWidth = maxWidth * 0.5f
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            icon?.invoke()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (detail != null) Text(detail, color = palette.onSurfaceVariant, fontSize = 13.sp)
            }
            Text(value, Modifier.widthIn(max = valueWidth), fontSize = 16.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (onClick != null) Icon(painterResource(R.drawable.finance_account_chevron_right),
                contentDescription = null, modifier = Modifier.size(14.dp), tint = palette.onSurfaceVariant)
        }
    }
}

@Composable
private fun AccountEditorTypeBadge(type: String) {
    val tint = MaterialTheme.colorScheme.primary
    Box(Modifier.size(40.dp).background(tint.copy(alpha = 0.14f), CircleShape), contentAlignment = Alignment.Center) {
        Icon(painterResource(accountTypeIcon(type)), contentDescription = null, modifier = Modifier.size(19.2.dp), tint = tint)
    }
}

@Composable
private fun AccountEditorLedgerBadge(ledger: JSONObject) {
    val tint = ledgerColor(ledger.field("color")) ?: MaterialTheme.colorScheme.primary
    Box(Modifier.size(40.dp).background(tint.copy(alpha = 0.14f), CircleShape), contentAlignment = Alignment.Center) {
        LedgerIcon(ledger, Modifier.size(19.2.dp))
    }
}

@OptIn(ExperimentalComposeUiApi::class)
private val signedBalanceIme = PlatformTextInputInterceptor { request, next ->
    next.startInputMethod { editorInfo ->
        request.createInputConnection(editorInfo).also {
            editorInfo.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun FinanceInput(
    label: String, value: String, onChange: (String) -> Unit, glyph: Glyph,
    hint: String, unit: String? = null, numeric: Boolean = false, amountStyle: Boolean = false, oneLine: Boolean = true,
    keyboardType: KeyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text,
    optional: Boolean = false, iconResource: Int? = null, signedNumeric: Boolean = false,
) {
    val palette = MaterialTheme.colorScheme
    val textStyle = MaterialTheme.typography.bodyLarge.copy(
        color = palette.onSurface,
        fontSize = if (amountStyle) 28.sp else 16.sp,
        fontWeight = if (amountStyle) FontWeight.Bold else FontWeight.Normal,
    )
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (iconResource == null) FinanceGlyph(glyph, palette.onSurfaceVariant, Modifier.size(18.dp))
        else Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
            Icon(painterResource(iconResource), contentDescription = null, modifier = Modifier.size(16.dp),
                tint = palette.onSurfaceVariant)
        }
        Column(Modifier.weight(1f)) {
            Text(if (optional) "$label（任意）" else label, color = palette.onSurfaceVariant, fontSize = 12.sp)
            val input: @Composable () -> Unit = {
                BasicTextField(
                    value, onChange, modifier = Modifier.fillMaxWidth().heightIn(min = if (iconResource == null) 25.dp else 29.dp)
                        .semantics { contentDescription = label },
                    textStyle = textStyle, cursorBrush = SolidColor(palette.primary),
                    singleLine = oneLine, keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
                    decorationBox = { field ->
                        Box(Modifier.fillMaxWidth().padding(top = 1.dp)) {
                            if (value.isEmpty()) Text(hint, style = textStyle, color = palette.onSurfaceVariant)
                            field()
                        }
                    },
                )
            }
            if (signedNumeric) InterceptPlatformTextInput(signedBalanceIme, input) else input()
        }
        if (unit != null) Text(unit, color = palette.onSurfaceVariant, fontSize = 13.sp)
    }
}

@Composable
private fun FinanceSwitch(label: String, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 58.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = enabled, onCheckedChange = onChange, modifier = Modifier.semantics { contentDescription = label })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FinanceDateDialog(date: LocalDate, onClose: () -> Unit, onSelect: (LocalDate) -> Unit) {
    val picker = rememberDatePickerState(initialSelectedDateMillis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    DatePickerDialog(onDismissRequest = onClose, confirmButton = {
        TextButton(onClick = {
            picker.selectedDateMillis?.let { onSelect(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
            onClose()
        }) { Text("選択") }
    }, dismissButton = { TextButton(onClick = onClose) { Text("キャンセル") } }) { DatePicker(state = picker) }
}

@Composable
private fun FinanceError(message: String?, onClose: () -> Unit) {
    if (message != null) AlertDialog(onDismissRequest = onClose, text = { Text(message) },
        confirmButton = { TextButton(onClick = onClose) { Text("閉じる") } })
}
