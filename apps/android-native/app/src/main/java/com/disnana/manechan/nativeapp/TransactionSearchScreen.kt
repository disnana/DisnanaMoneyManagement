package com.disnana.manechan.nativeapp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.disnana.manechan.nativeapp.data.FinanceDomain
import com.disnana.manechan.nativeapp.flows.FinanceCard
import com.disnana.manechan.nativeapp.flows.FinanceChoices
import com.disnana.manechan.nativeapp.flows.FinanceList
import com.disnana.manechan.nativeapp.flows.FinanceSegment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.math.BigDecimal
import java.text.Normalizer
import java.text.NumberFormat
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

private val periods = listOf("all" to "全期間", "current" to "今月", "previous" to "先月", "quarter" to "直近3か月",
    "year" to "今年", "custom" to "日付を指定")
private val types = listOf("all" to "すべて", "expense" to "支出", "income" to "収入", "transfer" to "振替")

private data class SearchCriteria(val query: String, val type: String, val period: String, val start: String, val end: String)
private data class SearchRow(val item: JSONObject, val labels: List<String>) {
    val date get() = item.optString("date")
    val type get() = item.optString("type")
}

private fun normalized(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.getDefault())

private fun SearchRow.nativeRow() = NativeFinanceRow(
    date = date,
    type = NativeTransactionType.valueOf(type.uppercase(Locale.ROOT)),
    amount = BigDecimal(item.get("amount").toString()).longValueExact(),
    title = labels[0], memo = labels[1], counterparty = labels[2], accountingSubject = labels[3],
    categoryName = labels[4], accountName = labels[5], destinationName = labels[6],
)

@Composable
internal fun TransactionSearchScreen(
    state: JSONObject,
    activeLedgerId: String?,
    onActiveLedgerChange: (String?) -> Unit,
    onEdit: (String) -> Unit,
    onBack: () -> Unit,
) {
    val today = LocalDate.now()
    var query by rememberSaveable { mutableStateOf("") }
    var type by rememberSaveable { mutableStateOf("all") }
    var period by rememberSaveable { mutableStateOf("all") }
    var start by rememberSaveable { mutableStateOf(today.withDayOfMonth(1).toString()) }
    var end by rememberSaveable { mutableStateOf(today.toString()) }
    val ledger = activeLedgerId.orEmpty()
    var picker by remember { mutableStateOf("") }
    var results by remember(state, ledger) { mutableStateOf<List<JSONObject>>(emptyList()) }
    val hasFilters = query.isNotBlank() || type != "all" || period != "all"
    val ledgers = remember(state) { FinanceDomain.ledgers(state) }
    val ledgerOptions = listOf("" to "すべての家計グループ") + ledgers.map { it.getString("id") to it.getString("name") }

    LaunchedEffect(state, ledger) {
        val rows = withContext(Dispatchers.Default) {
            val accounts = FinanceDomain.rows(state, "accounts").associateBy { it.getString("id") }
            val categories = mutableMapOf<String, String>()
            FinanceDomain.rows(state, "transactions").mapNotNull { row ->
                if (ledger.isNotEmpty() && FinanceDomain.transactionLedger(row, accounts, ledgers).getString("id") != ledger) {
                    return@mapNotNull null
                }
                val category = categories.getOrPut(row.optString("categoryId")) {
                    FinanceDomain.category(state, row.optString("categoryId")).getString("name")
                }
                SearchRow(row, listOf(row.optString("title"), row.optString("memo"), row.optString("counterparty"),
                    row.optString("accountingSubject"), category, accounts[row.optString("accountId")]?.optString("name").orEmpty(),
                    accounts[row.optString("toAccountId")]?.optString("name").orEmpty()))
            }
        }
        var indexed: NativeCore? = null
        try {
            withContext(Dispatchers.Default) {
                // Fractional legacy amounts remain valid and follow the Kotlin path.
                if (NativeCore.isAvailable) indexed = runCatching { NativeCore(rows.map(SearchRow::nativeRow)) }.getOrNull()
            }
            val fallback by lazy { rows.map { row -> row.labels.map(::normalized) } }
            snapshotFlow { SearchCriteria(query.trim(), type, period, start, end) }.collectLatest { criteria ->
                results = withContext(Dispatchers.Default) {
                    val month = YearMonth.from(today)
                    val range = when (criteria.period) {
                        "current" -> month.atDay(1).toString() to month.atEndOfMonth().toString()
                        "previous" -> month.minusMonths(1).let { it.atDay(1).toString() to it.atEndOfMonth().toString() }
                        "year" -> today.withDayOfYear(1).toString() to LocalDate.of(today.year, 12, 31).toString()
                        "quarter" -> month.minusMonths(2).atDay(1).toString() to today.toString()
                        "custom" -> criteria.start to criteria.end
                        else -> "" to ""
                    }
                    val (from, through) = range
                    if (from > through || (criteria.query.isEmpty() && criteria.type == "all" && criteria.period == "all")) {
                        return@withContext emptyList()
                    }
                    indexed?.let { core ->
                        val nativeType = criteria.type.takeUnless { it == "all" }?.let { NativeTransactionType.valueOf(it.uppercase(Locale.ROOT)) }
                        return@withContext core.search(criteria.query, nativeType, from.ifEmpty { null }, through.ifEmpty { null })
                            .map { rows[it].item }
                    }
                    val needle = normalized(criteria.query)
                    rows.mapIndexedNotNull { i, row ->
                        row.item.takeIf {
                            (criteria.type == "all" || row.type == criteria.type) &&
                                (from.isEmpty() || row.date >= from) && (through.isEmpty() || row.date <= through) &&
                                (needle.isEmpty() || fallback[i].any { needle in it })
                        }
                    }
                }
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Default) { indexed?.close() }
        }
    }

    FinanceList("取引を検索", onBack) {
        item {
            FinanceCard {
                TextField(value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("内容・メモ・カテゴリ・口座") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search))
                ListItem(headlineContent = { Text("期間") }, trailingContent = { Text(periods.toMap().getValue(period)) },
                    modifier = Modifier.clickable { picker = "period" })
                if (period == "custom") {
                    ListItem(headlineContent = { Text("開始日") }, trailingContent = { Text(start) }, modifier = Modifier.clickable { picker = "start" })
                    ListItem(headlineContent = { Text("終了日") }, trailingContent = { Text(end) }, modifier = Modifier.clickable { picker = "end" })
                }
            }
        }
        item {
            FinanceCard {
                ListItem(headlineContent = { Text("家計グループ") }, trailingContent = { Text(ledgerOptions.toMap()[ledger].orEmpty()) },
                    modifier = Modifier.clickable { picker = "ledger" })
            }
        }
        item { FinanceSegment(types, type) { type = it } }
        if (period == "custom" && start > end) {
            item { Text("終了日は開始日以降を選んでください", color = MaterialTheme.colorScheme.error) }
        } else if (results.isEmpty()) {
            item { Text(if (hasFilters) "条件に一致する取引はありません" else "検索キーワードや絞り込み条件を指定してください") }
        } else {
            items(results, key = { it.getString("id") }) { row ->
                FinanceCard {
                    ListItem(headlineContent = { Text(row.optString("title").ifBlank { "取引" }) },
                        supportingContent = { Text(row.optString("date")) },
                        trailingContent = { Text(NumberFormat.getCurrencyInstance(Locale.JAPAN).format(row.optDouble("amount"))) },
                        modifier = Modifier.clickable { onEdit(row.getString("id")) })
                }
            }
        }
    }
    when (picker) {
        "period" -> FinanceChoices("検索する期間", periods, period, { picker = "" }) { period = it }
        "ledger" -> FinanceChoices("家計グループ", ledgerOptions, ledger, { picker = "" }) {
            onActiveLedgerChange(it.ifEmpty { null })
        }
        "start", "end" -> SearchDateDialog(if (picker == "start") start else end, { picker = "" }) { date ->
            if (picker == "start") start = date else end = date
            picker = ""
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchDateDialog(date: String, onClose: () -> Unit, onSelect: (String) -> Unit) {
    val initial = LocalDate.parse(date).toEpochDay() * 86_400_000L
    val picker = rememberDatePickerState(initialSelectedDateMillis = initial)
    DatePickerDialog(onDismissRequest = onClose, confirmButton = {
        TextButton(onClick = {
            picker.selectedDateMillis?.let { onSelect(LocalDate.ofEpochDay(it / 86_400_000L).toString()) }
        }) { Text("確定") }
    }, dismissButton = { TextButton(onClick = onClose) { Text("キャンセル") } }) {
        DatePicker(picker)
    }
}
