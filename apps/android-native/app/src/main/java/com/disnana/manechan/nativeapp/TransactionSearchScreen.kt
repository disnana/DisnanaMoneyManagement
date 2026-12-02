package com.disnana.manechan.nativeapp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.disnana.manechan.nativeapp.data.FinanceDomain
import com.disnana.manechan.nativeapp.flows.FinanceCard
import com.disnana.manechan.nativeapp.flows.FinanceChoices
import com.disnana.manechan.nativeapp.flows.FinanceList
import com.disnana.manechan.nativeapp.flows.FinanceSegment
import com.disnana.manechan.nativeapp.flows.LedgerControl
import com.disnana.manechan.nativeapp.flows.monthLabel
import com.disnana.manechan.nativeapp.flows.transactionDayItems
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.math.BigDecimal
import java.text.Normalizer
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

private val periods = listOf("all" to "全期間", "current" to "今月", "previous" to "先月", "quarter" to "直近3か月",
    "year" to "今年", "custom" to "日付を指定")
private val types = listOf("all" to "すべて", "expense" to "支出", "income" to "収入", "transfer" to "振替")
private val periodLabels = periods.toMap()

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
    var results by remember(state, ledger) { mutableStateOf<Map<String, List<JSONObject>>>(emptyMap()) }
    val hasFilters = query.isNotBlank() || type != "all" || period != "all"
    val ledgers = remember(state) { FinanceDomain.ledgers(state) }
    val accounts = remember(state) { FinanceDomain.rows(state, "accounts").associateBy { it.getString("id") } }
    val accountNames = remember(accounts) { accounts.mapValues { (_, account) -> account.optString("name") } }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val dismissKeyboardOnDrag = remember(keyboard) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) keyboard?.hide()
                return Offset.Zero
            }
        }
    }

    LaunchedEffect(state, ledger) {
        val rows = withContext(Dispatchers.Default) {
            val categories = mutableMapOf<String, String>()
            FinanceDomain.rows(state, "transactions").mapNotNull { row ->
                if (ledger.isNotEmpty() && FinanceDomain.transactionLedger(row, accounts, ledgers).getString("id") != ledger) {
                    return@mapNotNull null
                }
                val category = categories.getOrPut(row.optString("categoryId")) {
                    FinanceDomain.category(state, row.optString("categoryId")).getString("name")
                }
                SearchRow(row, listOf(row.optString("title"), row.optString("memo"), row.optString("counterparty"),
                    row.optString("accountingSubject"), category, accountNames[row.optString("accountId")].orEmpty(),
                    accountNames[row.optString("toAccountId")].orEmpty()))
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
                        return@withContext emptyMap()
                    }
                    val matches = indexed?.let { core ->
                        val nativeType = criteria.type.takeUnless { it == "all" }?.let { NativeTransactionType.valueOf(it.uppercase(Locale.ROOT)) }
                        core.search(criteria.query, nativeType, from.ifEmpty { null }, through.ifEmpty { null })
                            .map { rows[it].item }
                    } ?: run {
                        val needle = normalized(criteria.query)
                        rows.mapIndexedNotNull { i, row ->
                            row.item.takeIf {
                                (criteria.type == "all" || row.type == criteria.type) &&
                                    (from.isEmpty() || row.date >= from) && (through.isEmpty() || row.date <= through) &&
                                    (needle.isEmpty() || fallback[i].any { needle in it })
                            }
                        }
                    }
                    matches.groupBy { it.getString("date") }.toSortedMap(reverseOrder())
                }
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Default) { indexed?.close() }
        }
    }

    val validRange = period != "custom" || start <= end
    val selectedMonth = when (period) {
        "current" -> YearMonth.from(today)
        "previous" -> YearMonth.from(today).minusMonths(1)
        else -> null
    }
    FinanceList("取引を検索", onBack, homeStyle = true,
        listModifier = Modifier.imePadding().nestedScroll(dismissKeyboardOnDrag)) {
        item(key = "search-controls") {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                FinanceCard(border = true, homeStyle = true) {
                    SearchTextInput(query) { query = it }
                    SearchControlDivider()
                    SearchFilterRow("期間", periodLabels.getValue(period), selectedMonth?.let(::monthLabel)) {
                        focus.clearFocus()
                        picker = "period"
                    }
                    if (period == "custom") {
                        SearchControlDivider()
                        SearchFilterRow("開始日", fullSearchDate(start)) {
                            focus.clearFocus()
                            picker = "start"
                        }
                        SearchControlDivider()
                        SearchFilterRow("終了日", fullSearchDate(end)) {
                            focus.clearFocus()
                            picker = "end"
                        }
                    }
                }
                if (!validRange) {
                    Text("終了日は開始日以降を選んでください", Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    LedgerControl(state, ledger, transactionStyle = true) { selected ->
                        focus.clearFocus()
                        onActiveLedgerChange(selected.ifEmpty { null })
                    }
                }
                FinanceSegment(types, type) { type = it }
            }
        }
        if (validRange) {
            item(key = "search-result-spacing") { Spacer(Modifier.height(16.dp)) }
            if (results.isEmpty()) {
                item {
                    Text(if (hasFilters) "条件に一致する取引はありません" else "検索キーワードや絞り込み条件を指定してください",
                        Modifier.fillMaxWidth().padding(40.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center)
                }
            } else {
                transactionDayItems(results, state, accountNames, calendar = true, onEdit = onEdit, onActions = null)
            }
        }
    }
    when (picker) {
        "period" -> FinanceChoices("検索する期間", periods, period, { picker = "" }) { period = it }
        "start", "end" -> {
            val editingStart = picker == "start"
            SearchDateDialog(
                title = if (editingStart) "開始日を選ぶ" else "終了日を選ぶ",
                date = if (editingStart) start else end,
                onClose = { picker = "" },
            ) { date ->
                if (editingStart) start = date else end = date
                picker = ""
            }
        }
    }
}

private fun fullSearchDate(raw: String): String =
    LocalDate.parse(raw).let { "${it.year}年${it.monthValue}月${it.dayOfMonth}日" }

@Composable
private fun SearchTextInput(query: String, onChange: (String) -> Unit) {
    val palette = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, color = palette.onSurface)
    BasicTextField(query, onChange, Modifier.fillMaxWidth().semantics { contentDescription = "検索キーワード" },
        textStyle = style, cursorBrush = SolidColor(palette.primary), singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        decorationBox = { field ->
            Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) Text("内容・メモ・カテゴリ・口座", style = style, color = palette.onSurfaceVariant)
                field()
            }
        },
    )
}

@Composable
private fun SearchControlDivider() {
    val palette = MaterialTheme.colorScheme
    val divider = if (palette.background.luminance() < 0.5f) palette.outlineVariant else Color.Transparent
    HorizontalDivider(Modifier.padding(start = 16.dp), thickness = Dp.Hairline, color = divider)
}

@Composable
private fun SearchFilterRow(title: String, choice: String, subtitle: String? = null, onClick: () -> Unit) {
    val palette = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 64.dp)
        .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, color = palette.onSurfaceVariant, fontSize = 13.sp)
        }
        Text(choice, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Icon(painterResource(R.drawable.guide_chevron_right), contentDescription = null, modifier = Modifier.size(14.dp),
            tint = palette.onSurfaceVariant)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchDateDialog(title: String, date: String, onClose: () -> Unit, onSelect: (String) -> Unit) {
    val initial = LocalDate.parse(date).toEpochDay() * 86_400_000L
    val picker = rememberDatePickerState(initialSelectedDateMillis = initial)
    DatePickerDialog(onDismissRequest = onClose, confirmButton = {
        TextButton(onClick = {
            picker.selectedDateMillis?.let { onSelect(LocalDate.ofEpochDay(it / 86_400_000L).toString()) }
        }) { Text("適用") }
    }, dismissButton = { TextButton(onClick = onClose) { Text("キャンセル") } }) {
        DatePicker(picker, title = {
            Text(title, Modifier.padding(start = 24.dp, top = 16.dp, end = 12.dp), fontWeight = FontWeight.SemiBold)
        })
    }
}
