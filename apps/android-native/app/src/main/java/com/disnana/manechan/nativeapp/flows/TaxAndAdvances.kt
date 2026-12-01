package com.disnana.manechan.nativeapp.flows

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.disnana.manechan.nativeapp.data.FinanceConflictException
import com.disnana.manechan.nativeapp.data.FinanceDomain
import com.disnana.manechan.nativeapp.data.FinanceRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.Writer
import java.math.BigDecimal
import java.text.Normalizer
import java.text.NumberFormat
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor

private val incomeLabels = mapOf(
    "salary" to "給与所得",
    "business" to "事業所得",
    "miscellaneous" to "雑所得",
    "dividend" to "配当・利子所得",
    "temporary" to "一時所得",
    "non_taxable" to "非課税・贈与等",
)

private val receiptMethodLabels = mapOf(
    "bank_transfer" to "銀行振込",
    "stripe_payout" to "Stripe経由・為替入金",
    "foreign_fx" to "外貨プラットフォーム受取",
    "cash" to "現金",
    "amazon_gift" to "Amazonギフト券",
    "other_gift" to "その他ギフト券・商品券",
    "points" to "ポイント・電子残高付与",
    "crypto" to "暗号資産",
    "other" to "その他（現物支給・謝礼等）",
)

private data class TaxIncome(var amount: Double = 0.0, var withholding: Double = 0.0, var count: Int = 0)
private data class TaxExpense(var gross: Double = 0.0, var deductible: Double = 0.0, var count: Int = 0)
private data class TaxSummary(
    val totalIncome: Double,
    val withholding: Double,
    val businessIncome: Double,
    val deductibleExpense: Double,
    val incomeByCategory: List<Map.Entry<String, TaxIncome>>,
    val expensesBySubject: List<Map.Entry<String, TaxExpense>>,
) {
    val businessNet: Double get() = businessIncome - deductibleExpense
    val nonTaxableIncome: Double get() = incomeByCategory.firstOrNull { it.key == "non_taxable" }?.value?.amount ?: 0.0
}

private data class TaxSnapshot(
    val state: JSONObject,
    val ledgerId: String?,
    val year: Int,
    val rows: List<JSONObject>,
    val summary: TaxSummary,
)

private data class TaxExemption(val amount: Long = 0L, val year: Int? = null)
private data class AdvanceSelection(val row: JSONObject, val expectedState: JSONObject)

@Composable
internal fun TaxSettingsScreen(
    state: JSONObject,
    repository: FinanceRepository,
    activeLedgerId: String?,
    onLedgerChange: (String?) -> Unit,
    onState: (JSONObject) -> Unit,
    onBack: () -> Unit,
) {
    var year by rememberSaveable { mutableIntStateOf(LocalDate.now().year) }
    var showLedgers by remember { mutableStateOf(false) }
    var editing by remember(activeLedgerId, year) { mutableStateOf(false) }
    var amount by remember(activeLedgerId, year) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var savedMessage by remember { mutableStateOf("") }
    var pendingExport by remember { mutableStateOf<TaxSnapshot?>(null) }
    val ledgers = remember(state) { FinanceDomain.ledgers(state) }
    val activeLedger = ledgers.find { it.optString("id") == activeLedgerId }
    val exemption = remember(activeLedger, year) { activeLedger?.let { taxExemption(it, year) } }
    val job = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    val loaded by produceState<TaxSnapshot?>(null, state, activeLedgerId, year) {
        value = withContext(Dispatchers.Default) { taxSnapshot(state, activeLedgerId, year) }
    }
    val snapshot = loaded?.takeIf { it.state === state && it.ledgerId == activeLedgerId && it.year == year }
    val summary = snapshot?.summary
    val business = activeLedger?.optString("kind") == "business"
    val showBusinessEstimate = activeLedger == null || business
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { destination ->
        val planned = pendingExport
        pendingExport = null
        if (destination != null && planned != null && !busy) {
            busy = true
            error = ""
            savedMessage = ""
            job.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        requireNotNull(resolver.openOutputStream(destination, "wt")).bufferedWriter(Charsets.UTF_8).use {
                            writeTaxCsv(it, planned.state, planned.rows)
                        }
                    }
                }
                busy = false
                result.onSuccess { savedMessage = "CSVを保存しました。" }.onFailure { error = "CSVを保存できませんでした。" }
            }
        }
    }
    fun saveExemption(entered: Long?) {
        val ledgerId = activeLedgerId ?: return
        if (busy) return
        busy = true
        error = ""
        savedMessage = ""
        val selectedYear = year
        job.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val next = ledgers.map { source ->
                        if (source.optString("id") != ledgerId) source else {
                            val taxExemptions = JSONObject(source.optJSONObject("taxExemptions")?.toString() ?: "{}")
                            if (entered == null) taxExemptions.remove(selectedYear.toString())
                            else taxExemptions.put(selectedYear.toString(), entered)
                            JSONObject(source.toString()).put("taxExemptions", taxExemptions)
                        }
                    }
                    repository.saveMetadata(JSONObject().put("ledgers", JSONArray(next)), state)
                }
            }
            busy = false
            result.onSuccess { changed ->
                editing = false
                onState(changed)
            }.onFailure { error = safeSettingsError(it, "控除・免除額を保存できませんでした。") }
        }
    }

    BackHandler(enabled = busy) {}
    FinanceList("確定申告の準備", { if (!busy) onBack() }) {
        item {
            FinanceCard {
                ListItem(
                    headlineContent = { Text("家計グループ") },
                    trailingContent = { Text(activeLedger?.optString("name") ?: "すべて") },
                    modifier = Modifier.clickable(enabled = !busy) { showLedgers = true },
                )
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                TextButton(enabled = !busy && year > 1000, onClick = { year--; error = ""; savedMessage = "" }) { Text("前年") }
                Text("${year}年", Modifier.padding(horizontal = 18.dp), style = MaterialTheme.typography.titleLarge)
                TextButton(enabled = !busy && year < 9999, onClick = { year++; error = ""; savedMessage = "" }) { Text("翌年") }
            }
        }
        if (summary == null) {
            item { Box(Modifier.fillMaxWidth().padding(18.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
        } else {
            item {
                val hero = if (showBusinessEstimate) summary.businessNet else summary.totalIncome
                val title = if (showBusinessEstimate) "事業・雑所得の見込み（収入 − 経費）" else "年間の収入合計"
                Text(title, Modifier.fillMaxWidth(), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(yen(hero), Modifier.fillMaxWidth(), textAlign = TextAlign.Center, style = MaterialTheme.typography.headlineLarge)
            }
            item {
                FinanceCard {
                    TaxValue("事業・雑所得の収入", summary.businessIncome)
                    FinanceDivider()
                    TaxValue("経費（按分後）", summary.deductibleExpense)
                    FinanceDivider()
                    TaxValue("源泉徴収された税額", summary.withholding)
                }
            }
            if (exemption != null) item {
                val source = exemption.year
                val subtitle = when {
                    source == year -> "${year}年の設定"
                    source != null -> "${source}年の設定を引き継ぎ"
                    else -> "未設定"
                }
                val annualBase = if (business) summary.businessNet else summary.totalIncome - summary.nonTaxableIncome
                FinanceCard {
                    TaxValue("控除・免除額", exemption.amount.toDouble(), subtitle, onClick = if (busy) null else ({
                        amount = exemption.amount.toString()
                        editing = true
                        error = ""
                    }))
                    FinanceDivider()
                    TaxValue("控除後の参考額", (annualBase - exemption.amount).coerceAtLeast(0.0),
                        if (business) "事業・雑所得の見込みから計算" else "非課税区分を除いた収入から計算")
                }
            }
            if (summary.incomeByCategory.isNotEmpty()) {
                item { FinanceSection("所得区分別の収入") }
                item {
                    FinanceCard {
                        summary.incomeByCategory.forEachIndexed { index, (key, value) ->
                            val details = "${value.count}件" +
                                if (value.withholding > 0) " · 源泉 ${yen(value.withholding)}" else ""
                            if (index > 0) FinanceDivider()
                            TaxValue(incomeLabels[key] ?: key, value.amount, details)
                        }
                    }
                }
            }
            if (summary.expensesBySubject.isNotEmpty()) {
                item { FinanceSection("勘定科目別の経費") }
                items(summary.expensesBySubject, key = { it.key }) { (subject, value) ->
                    FinanceCard { TaxValue(subject, value.deductible, "${value.count}件 · 支払 ${yen(value.gross)}") }
                }
            } else {
                item {
                    Text("この年の事業経費はまだありません。取引の記録で「事業」を選ぶと集計されます。",
                        Modifier.fillMaxWidth().padding(14.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                Button(
                    enabled = !busy && pendingExport == null,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val planned = snapshot ?: return@Button
                        val suffix = activeLedgerId?.replace(Regex("[^a-zA-Z0-9_-]"), "_")?.let { "-$it" }.orEmpty()
                        pendingExport = planned
                        export.launch("kakeibo-$year$suffix.csv")
                    },
                ) { Text("${year}年の取引を CSV で書き出す") }
            }
        }
        if (error.isNotEmpty() && !editing) item { Text(error, color = MaterialTheme.colorScheme.error) }
        if (savedMessage.isNotEmpty()) item { Text(savedMessage, color = MaterialTheme.colorScheme.primary) }
    }

    if (showLedgers) FinanceChoices(
        title = "家計グループ",
        choices = listOf("" to "すべて") + ledgers.map { it.getString("id") to it.getString("name") },
        selected = activeLedgerId.orEmpty(),
        onClose = { showLedgers = false },
        onSelect = { onLedgerChange(it.ifEmpty { null }); error = ""; savedMessage = "" },
    )
    if (editing && exemption != null) {
        AlertDialog(
            onDismissRequest = { if (!busy) editing = false },
            title = { Text("${year}年の控除・免除額") },
            text = {
                FinanceCard {
                    OutlinedTextField(
                        value = amount,
                        onValueChange = { amount = Normalizer.normalize(it, Normalizer.Form.NFKC).filter { char -> char in '0'..'9' }.take(15) },
                        label = { Text("控除・免除額（円）") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true, enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (exemption.year == year) {
                        TextButton(onClick = { saveExemption(null) }, enabled = !busy) { Text("この年の設定を解除") }
                    }
                    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(4.dp))
                }
            },
            confirmButton = { TextButton(enabled = !busy && amount.isNotEmpty(), onClick = { amount.toLongOrNull()?.let(::saveExemption) }) {
                Text("保存")
            } },
            dismissButton = { TextButton(enabled = !busy, onClick = { editing = false }) { Text("キャンセル") } },
        )
    }
}

@Composable
internal fun AdvancesSettingsScreen(
    state: JSONObject,
    repository: FinanceRepository,
    onState: (JSONObject) -> Unit,
    onBack: () -> Unit,
) {
    val pending = remember(state) {
        FinanceDomain.rows(state, "transactions").filter { tx ->
            tx.optString("type") == "expense" && truthy(tx.opt("advance")) && !truthy(tx.optJSONObject("advance")?.opt("reimbursedAt"))
        }.sortedByDescending { it.optString("date") }
    }
    val byPerson = remember(pending) {
        pending.groupingBy { it.optJSONObject("advance")?.optString("for")?.trim().orEmpty().ifEmpty { "未設定" } }
            .fold(0.0) { sum, transaction -> sum + amount(transaction) }.entries.sortedByDescending { it.value }
    }
    val accounts = remember(state) { FinanceDomain.rows(state, "accounts").associateBy { it.getString("id") } }
    var selected by remember { mutableStateOf<AdvanceSelection?>(null) }
    var accountPicker by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val job = rememberCoroutineScope()

    fun collect(selection: AdvanceSelection, account: String) {
        if (busy) return
        busy = true
        error = ""
        job.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    repository.reimburseAdvance(
                        selection.row.getString("id"), account, LocalDate.now().toString(), selection.expectedState,
                    )
                }
            }
            busy = false
            result.onSuccess { changed -> selected = null; onState(changed) }
                .onFailure { error = safeSettingsError(it, "この立替を回収できませんでした。") }
        }
    }

    BackHandler(enabled = busy) {}
    FinanceList("立て替え", { if (!busy) onBack() }) {
        if (busy) item { Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
        if (error.isNotEmpty()) item { Text(error, color = MaterialTheme.colorScheme.error) }
        if (pending.isEmpty()) {
            item { Text("回収待ちの立て替えはありません", Modifier.fillMaxWidth().padding(28.dp),
                textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        } else {
            item {
                FinanceCard {
                    TaxValue("回収待ち合計", pending.sumOf(::amount))
                    byPerson.forEach { (person, amount) -> FinanceDivider(); TaxValue(person, amount) }
                }
            }
            item { FinanceSection("明細（タップで回収済みにする）") }
            items(pending, key = { it.getString("id") }) { tx ->
                val person = tx.optJSONObject("advance")?.optString("for").orEmpty()
                val account = accounts[tx.optString("accountId")]?.optString("name").orEmpty()
                val subtitle = listOf(tx.optString("date"), person, account).filter(String::isNotBlank).joinToString(" · ")
                FinanceCard {
                    TaxValue(tx.optString("title").ifBlank { "立て替え" }, amount(tx), subtitle, onClick = if (busy) null else ({
                        selected = AdvanceSelection(tx, state)
                        error = ""
                    }))
                }
            }
        }
    }
    selected?.let { selection ->
        val tx = selection.row
        if (accountPicker) {
            FinanceChoices(
                "回収した口座", accounts.values.map { it.getString("id") to it.getString("name") }, "",
                onClose = { accountPicker = false },
            ) { account -> collect(selection, account) }
        } else if (!busy && error.isEmpty()) {
            val person = tx.optJSONObject("advance")?.optString("for").orEmpty()
            AlertDialog(
                onDismissRequest = { selected = null }, title = { Text("回収済みにしますか？") },
                text = { Text((if (person.isNotBlank()) "${person}から " else "") + "${yen(amount(tx))} を回収しました。") },
                confirmButton = { TextButton(enabled = accounts.isNotEmpty(), onClick = { accountPicker = true }) { Text("口座を選ぶ") } },
                dismissButton = { TextButton(onClick = { selected = null }) { Text("キャンセル") } },
            )
        }
    }
}

@Composable
private fun TaxValue(label: String, amount: Double, detail: String? = null, onClick: (() -> Unit)? = null) {
    val modifier = if (onClick == null) Modifier else Modifier.clickable(onClick = onClick)
    ListItem(
        headlineContent = { Text(label) },
        supportingContent = detail?.let { line -> { Text(line) } },
        trailingContent = { Text(yen(amount), style = MaterialTheme.typography.titleSmall) },
        modifier = modifier,
    )
}

private fun safeSettingsError(failure: Throwable, fallback: String): String =
    if (failure is FinanceConflictException) failure.message ?: fallback else fallback

private fun amount(row: JSONObject): Double = row.getDouble("amount")

private fun truthy(value: Any?): Boolean = when (value) {
    null, JSONObject.NULL -> false
    is Boolean -> value
    is String -> value.isNotEmpty()
    is Number -> value.toDouble().let { it != 0.0 && !it.isNaN() }
    else -> true
}

private fun taxSnapshot(state: JSONObject, ledgerId: String?, year: Int): TaxSnapshot {
    val ledgers = FinanceDomain.ledgers(state)
    val accounts = FinanceDomain.rows(state, "accounts").associateBy { it.getString("id") }
    val rows = FinanceDomain.rows(state, "transactions").filter { tx ->
        tx.optString("date").take(4) == year.toString() &&
            (ledgerId == null || FinanceDomain.transactionLedger(tx, accounts, ledgers).optString("id") == ledgerId)
    }
    return TaxSnapshot(state, ledgerId, year, rows, computeAnnualTax(rows))
}

private fun taxExemption(ledger: JSONObject, year: Int): TaxExemption {
    val entries = ledger.optJSONObject("taxExemptions") ?: return TaxExemption()
    val result = entries.keys().asSequence().mapNotNull { key ->
        val source = key.toIntOrNull()?.takeIf { key.length == 4 && key.all { digit -> digit in '0'..'9' } && it <= year }
            ?: return@mapNotNull null
        val value = (entries.opt(key) as? Number)?.toDouble() ?: return@mapNotNull null
        if (!value.isFinite() || value < 0.0 || value > 9_007_199_254_740_991.0 || value != floor(value)) return@mapNotNull null
        TaxExemption(value.toLong(), source)
    }.maxByOrNull { it.year ?: 0 }
    return result ?: TaxExemption()
}

private fun computeAnnualTax(transactions: List<JSONObject>): TaxSummary {
    var totalIncome = 0.0
    var withholding = 0.0
    var businessIncome = 0.0
    var deductibleExpense = 0.0
    val incomes = linkedMapOf<String, TaxIncome>()
    val subjects = linkedMapOf<String, TaxExpense>()
    val defaults = mutableMapOf<String, String>()
    val standardCategoriesOnly = JSONObject()
    fun addExpense(subject: String, gross: Double, deductible: Double) {
        deductibleExpense += deductible
        subjects.getOrPut(subject) { TaxExpense() }.apply {
            this.gross += gross
            this.deductible += deductible
            count++
        }
    }

    transactions.forEach { tx ->
        val value = amount(tx)
        val business = tx.optString("scope") == "business"
        when (tx.optString("type")) {
            "income" -> {
                if (truthy(tx.opt("reimbursementOf"))) return@forEach
                val key = FinanceDomain.string(tx, "incomeTaxCategory") ?: "miscellaneous"
                val tax = tx.optDouble("withholdingTax", 0.0)
                totalIncome += value
                withholding += tax
                incomes.getOrPut(key) { TaxIncome() }.apply {
                    this.amount += value
                    this.withholding += tax
                    count++
                }
                if (key == "business" || key == "miscellaneous") businessIncome += value
            }
            "expense" -> {
                if (truthy(tx.opt("advance"))) return@forEach
                val deductible = deductible(tx)
                if (deductible > 0.0 || business) {
                    val subject = FinanceDomain.string(tx, "accountingSubject") ?: defaults.getOrPut(tx.getString("categoryId")) {
                        FinanceDomain.string(FinanceDomain.category(standardCategoriesOnly, tx.getString("categoryId")),
                            "defaultAccountingSubject") ?: "雑費"
                    }
                    addExpense(subject, value, deductible)
                }
            }
            "transfer" -> if (business) {
                val fee = transferFees(tx)
                if (fee > 0.0) addExpense("支払手数料", fee, fee)
            }
        }
    }
    return TaxSummary(totalIncome, withholding, businessIncome, deductibleExpense,
        incomes.entries.sortedByDescending { it.value.amount }, subjects.entries.sortedByDescending { it.value.deductible })
}

private fun transferFees(tx: JSONObject): Double =
    tx.optDouble("transferFee", 0.0) + tx.optDouble("platformTransferFee", 0.0) + tx.optDouble("fxConversionFee", 0.0)

private fun businessRatio(tx: JSONObject): Double = tx.optDouble("businessRatio", if (tx.optString("scope") == "business") 100.0 else 0.0)

private fun deductible(tx: JSONObject): Double = when (tx.optString("type")) {
    "transfer" -> if (tx.optString("scope") == "business") transferFees(tx) else 0.0
    "expense" -> businessRatio(tx).let { if (it <= 0.0) 0.0 else roundLikeJs(amount(tx) * (it / 100.0)) }
    else -> 0.0
}

private fun roundLikeJs(value: Double): Double {
    if (!value.isFinite()) return value
    val down = floor(value)
    return if (value - down < 0.5) down else down + 1.0
}

private fun yen(value: Double): String = (if (value < 0) "-¥" else "¥") +
    NumberFormat.getIntegerInstance(Locale.JAPAN).format(abs(roundLikeJs(value)))

private val taxCsvHeader = listOf(
    "日付", "種別", "区分(個人/事業)", "タイトル", "カテゴリ", "勘定科目", "取引先・支払元", "出金/入金元口座", "振替先口座",
    "金額(円)", "ポイント充当(円)", "実支払・請求額(円)", "振替手数料(円)", "第1段階移行手数料(円)",
    "第2段階為替・Stripe手数料(円)", "銀行純入金額(円)", "外貨通貨", "外貨額面", "適用為替レート", "家事按分率(%)",
    "事業経費算入額(円)", "所得区分", "受取形態", "源泉徴収税額(円)", "メモ",
)

private fun Writer.writeCsvRow(cells: List<String>) = write(cells.joinToString(",") { "\"" + it.replace("\"", "\"\"") + "\"" })

private fun csvNumber(value: Double): String {
    if (!value.isFinite()) return if (value.isNaN()) "NaN" else if (value > 0) "Infinity" else "-Infinity"
    val decimal = BigDecimal.valueOf(value).stripTrailingZeros()
    return if (value == 0.0 || (abs(value) >= 0.000001 && abs(value) < 1e21)) decimal.toPlainString()
    else decimal.toString().replace('E', 'e')
}

private fun writeTaxCsv(out: Writer, state: JSONObject, transactions: List<JSONObject>) {
    val accounts = FinanceDomain.rows(state, "accounts").associate { it.getString("id") to it.getString("name") }
    val categories = mutableMapOf<String, String>()
    out.write("\uFEFF")
    out.writeCsvRow(taxCsvHeader)
    transactions.sortedBy { it.optString("date") }.forEach { tx ->
        val type = tx.getString("type")
        val sign = if (type == "expense") -1 else 1
        val value = amount(tx)
        val points = tx.optDouble("pointUsed", 0.0)
        val effective = if (type == "expense" || (type == "transfer" && points > 0.0)) (value - points).coerceAtLeast(0.0) else value
        fun text(key: String) = FinanceDomain.string(tx, key).orEmpty()
        fun number(key: String, missing: String = "0") = (tx.opt(key) as? Number)?.toDouble()?.let(::csvNumber) ?: missing
        val category = categories.getOrPut(tx.getString("categoryId")) { FinanceDomain.category(state, tx.getString("categoryId")).getString("name") }
        out.write("\r\n")
        out.writeCsvRow(listOf(
            tx.getString("date"),
            when (type) { "income" -> "収入"; "expense" -> "支出"; else -> "振替" },
            if (tx.optString("scope") == "business") "事業・経費" else "プライベート",
            tx.getString("title"), category, text("accountingSubject"), text("counterparty"),
            accounts[tx.getString("accountId")] ?: "不明な口座",
            text("toAccountId").takeIf(String::isNotEmpty)?.let { accounts[it] ?: "不明な口座" }.orEmpty(),
            csvNumber(sign * value), csvNumber(points), csvNumber(sign * effective),
            number("transferFee"), number("platformTransferFee"), number("fxConversionFee"), number("netJpyAmount", ""),
            text("foreignCurrency"), number("foreignGrossAmount", ""), number("fxRate", ""),
            csvNumber(businessRatio(tx)), csvNumber(deductible(tx)),
            incomeLabels[text("incomeTaxCategory")].orEmpty(), receiptMethodLabels[text("receiptMethod")].orEmpty(),
            number("withholdingTax"), text("memo"),
        ))
    }
}
