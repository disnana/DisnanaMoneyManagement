package com.disnana.manechan.nativeapp.flows

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import com.disnana.manechan.nativeapp.data.FinanceDomain
import com.disnana.manechan.nativeapp.data.FinanceRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat
import java.time.YearMonth
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.PI

private enum class AnalyticsMode(val label: String, val kind: String, val trend: Boolean) {
    ExpenseBreakdown("支出内訳", "expense", false),
    IncomeBreakdown("収入内訳", "income", false),
    ExpenseTrend("支出推移", "expense", true),
    IncomeTrend("収入推移", "income", true);

    val kindLabel get() = if (kind == "income") "収入" else "支出"
}

private data class AnalyticsCategory(val id: String, val name: String, val color: Color, val amount: Double)

@Composable
internal fun AnalyticsScreen(
    state: JSONObject,
    data: FinanceTabData,
    month: String,
    onMonthChange: (String) -> Unit,
    ledgerId: String? = null,
    onLedgerChange: ((String?) -> Unit)? = null,
    onTransaction: ((String) -> Unit)? = null,
    onPlanning: (() -> Unit)? = null,
    haptics: Boolean = true,
) {
    var modeKey by rememberSaveable { mutableStateOf(AnalyticsMode.ExpenseBreakdown.name) }
    var categoryId by rememberSaveable { mutableStateOf<String?>(null) }
    var customOrder by rememberSaveable { mutableStateOf(false) }
    val mode = AnalyticsMode.valueOf(modeKey)
    val selectedMonth = remember(month) { runCatching { YearMonth.parse(month) }.getOrElse { YearMonth.now() } }
    val selectedMonthKey = selectedMonth.toString()
    val byKind = data.analyticsByKind[mode.kind].orEmpty()
    val currentRows = data.monthAnalyticsByKind[mode.kind].orEmpty()
    val color = MaterialTheme.colorScheme.primary
    val breakdown = remember(currentRows, state, color) {
        currentRows.groupBy(AnalyticsEntry::categoryId).map { (id, rows) ->
            val category = FinanceDomain.category(state, id)
            AnalyticsCategory(id, analyticsCategoryName(category, id), analyticsColor(category.optString("color"), color),
                rows.sumOf(AnalyticsEntry::amount))
        }
    }
    val selectedId = categoryId
    if (selectedId != null) {
        BackHandler { categoryId = null }
        AnalyticsCategoryScreen(
            state, selectedId, selectedMonth, onMonthChange, currentRows, onTransaction, onBack = { categoryId = null },
            swipeOwner = Triple(ledgerId, mode, selectedId), haptics = haptics,
        )
        return
    }
    val kindLabel = mode.kindLabel
    val total = currentRows.sumOf(AnalyticsEntry::amount)
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
            .monthHorizontalSwipe(selectedMonth, ledgerId to mode, haptics) { onMonthChange(it.toString()) }
            .padding(horizontal = 16.dp),
    ) {
        if (onLedgerChange != null) {
            item {
                AnalyticsLedgerFilter(state, ledgerId, onLedgerChange)
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                AnalyticsMode.entries.chunked(2).forEach { options ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        options.forEach { option ->
                            FilterChip(
                                selected = mode == option,
                                onClick = { modeKey = option.name },
                                label = { Text(option.label) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
        if (mode.trend) {
            item {
                AnalyticsTrend(byKind, selectedMonth, onMonthChange, kindLabel, mode.kind == "income")
            }
        } else {
            item {
                AnalyticsCard {
                    Column(Modifier.fillMaxWidth().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        AnalyticsMonthRow(selectedMonth, onMonthChange)
                        AnalyticsDonut(breakdown, kindLabel, total, selectedMonthKey, ledgerId)
                    }
                }
            }
            item {
                Row(
                    Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("カテゴリ別", style = MaterialTheme.typography.titleMedium)
                    if (onPlanning != null) TextButton(onClick = onPlanning) { Text("予算・計画") }
                }
            }
            if (breakdown.size > 1) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = !customOrder, onClick = { customOrder = false }, label = { Text("金額順") })
                        FilterChip(selected = customOrder, onClick = { customOrder = true }, label = { Text("並び順") })
                    }
                }
            }
            if (breakdown.isEmpty()) {
                item { AnalyticsEmpty("${kindLabel}データがありません") }
            } else {
                val ranks = FinanceDomain.categories(state, mode.kind)
                    .mapIndexed { index, category -> category.optString("id") to index }.toMap()
                val sorted = if (customOrder) {
                    breakdown.sortedByDescending { it.amount }.sortedBy { ranks[it.id] ?: Int.MAX_VALUE }
                } else breakdown.sortedByDescending { it.amount }
                items(sorted, key = { it.id }) { category ->
                    AnalyticsCard {
                        AnalyticsCategoryRow(category, total) { categoryId = category.id }
                    }
                }
            }
        }
    }
}

@Composable
private fun AnalyticsLedgerFilter(state: JSONObject, id: String?, select: (String?) -> Unit) {
    var showLedgers by rememberSaveable { mutableStateOf(false) }
    val ledgers = FinanceDomain.ledgers(state)
    val name = ledgers.find { it.optString("id") == id }?.optString("name") ?: "すべて"
    OutlinedButton(onClick = { showLedgers = true }) { Text("家計グループ　$name") }
    if (showLedgers) {
        AlertDialog(
            onDismissRequest = { showLedgers = false },
            title = { Text("家計グループ") },
            text = {
                Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                    TextButton(onClick = { select(null); showLedgers = false }) { Text("すべて") }
                    ledgers.forEach { ledger ->
                        TextButton(onClick = { select(ledger.optString("id")); showLedgers = false }) {
                            Text(ledger.optString("name"))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showLedgers = false }) { Text("閉じる") } },
        )
    }
}

@Composable
private fun AnalyticsCategoryScreen(
    state: JSONObject,
    categoryId: String,
    month: YearMonth,
    onMonthChange: (String) -> Unit,
    entries: List<AnalyticsEntry>,
    onTransaction: ((String) -> Unit)?,
    onBack: () -> Unit,
    swipeOwner: Any?,
    haptics: Boolean,
) {
    val name = analyticsCategoryName(FinanceDomain.category(state, categoryId), categoryId)
    val transactions = entries.filter { it.categoryId == categoryId }.sortedByDescending { it.transaction.optString("date") }
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize()
            .monthHorizontalSwipe(month, swipeOwner, haptics) { onMonthChange(it.toString()) }
            .padding(horizontal = 16.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) { Text("戻る") }
                Text(name, style = MaterialTheme.typography.titleLarge)
            }
        }
        item {
            AnalyticsMonthRow(month, onMonthChange)
            Text(analyticsMoney(transactions.sumOf(AnalyticsEntry::amount)), style = MaterialTheme.typography.headlineLarge)
        }
        if (transactions.isEmpty()) item { AnalyticsEmpty("この月の取引はありません") }
        items(transactions, key = { it.transaction.optString("id") }) { entry ->
            val row = entry.transaction
            val click = if (onTransaction == null) Modifier else Modifier.clickable(role = Role.Button) {
                onTransaction(row.optString("id"))
            }
            AnalyticsCard {
                Row(
                    Modifier.fillMaxWidth().then(click).heightIn(min = 58.dp).padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(row.optString("title").ifBlank { name }, style = MaterialTheme.typography.titleSmall)
                        Text(row.optString("date"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(analyticsMoney(entry.amount), style = MaterialTheme.typography.titleSmall)
                }
            }
        }
    }
}

@Composable
internal fun AnalyticsMonthRow(month: YearMonth, onMonthChange: (String) -> Unit) {
    FinanceMonthHeader(month, onChange = { onMonthChange(it.toString()) }, plainSurface = true)
}

@Composable
private fun AnalyticsDonut(categories: List<AnalyticsCategory>, label: String, total: Double, month: String, ledgerId: String?) {
    val fill = MaterialTheme.colorScheme.surfaceVariant
    val positive = categories.filter { it.amount > 0 }.sortedByDescending { it.amount }
    val sum = positive.sumOf { it.amount }
    var selection by rememberSaveable(label, month, ledgerId) { mutableStateOf<String?>(null) }
    val selected = positive.find { it.id == selection }
    val selectSlice = Modifier.pointerInput(positive, selection) {
        detectTapGestures { offset ->
            val center = Offset(size.width / 2f, size.height / 2f)
            val delta = offset - center
            val distance = hypot(delta.x.toDouble(), delta.y.toDouble()).toFloat()
            val radius = minOf(size.width, size.height) / 2f
            if (distance > radius || distance < radius - 32.dp.toPx()) return@detectTapGestures
            val angle = (atan2(delta.y.toDouble(), delta.x.toDouble()) * 180 / PI + 450) % 360
            var boundary = 0.0
            val match = positive.firstOrNull { slice ->
                boundary += slice.amount / sum * 360
                angle < boundary
            }
            if (match != null) selection = match.id.takeUnless { it == selection }
        }
    }
    Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(204.dp).then(selectSlice)) {
            val stroke = 20.dp.toPx()
            val side = size.minDimension - stroke
            val topLeft = Offset(stroke / 2, stroke / 2)
            val diameter = Size(side, side)
            drawArc(fill, -90f, 360f, false, topLeft, diameter, style = Stroke(stroke))
            var start = -90f
            positive.forEach { category ->
                val sweep = (category.amount / sum * 360).toFloat()
                val alpha = if (selected == null || selected.id == category.id) 1f else 0.38f
                drawArc(category.color.copy(alpha = alpha), start, sweep, false, topLeft, diameter, style = Stroke(stroke))
                start += sweep
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 28.dp)) {
            Text(selected?.name ?: label, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(analyticsMoney(selected?.amount ?: total), style = MaterialTheme.typography.headlineSmall)
        }
    }
}

@Composable
private fun AnalyticsCategoryRow(category: AnalyticsCategory, total: Double, onClick: () -> Unit) {
    val share = if (total > 0) (category.amount / total).coerceIn(0.0, 1.0) else 0.0
    val fill = MaterialTheme.colorScheme.surfaceVariant
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick, role = Role.Button).heightIn(min = 58.dp).padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(12.dp).background(category.color, RoundedCornerShape(100)))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(category.name, style = MaterialTheme.typography.titleSmall)
            Box(Modifier.fillMaxWidth().height(5.dp).background(fill, RoundedCornerShape(100))) {
                if (share > 0) Box(Modifier.fillMaxWidth(share.toFloat()).height(5.dp).background(category.color, RoundedCornerShape(100)))
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(analyticsMoney(category.amount), style = MaterialTheme.typography.titleSmall)
            Text("${(share * 100).toInt()}%", color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun AnalyticsTrend(
    entries: List<AnalyticsEntry>,
    month: YearMonth,
    onMonthChange: (String) -> Unit,
    label: String,
    income: Boolean,
) {
    val values = remember(entries, month) {
        val totals = entries.groupBy(AnalyticsEntry::month).mapValues { (_, rows) -> rows.sumOf(AnalyticsEntry::amount) }
        List(12) { month.minusMonths((11 - it).toLong()) }.map { it to (totals[it.toString()] ?: 0.0) }
    }
    var selectedKey by rememberSaveable(month.toString()) { mutableStateOf(month.toString()) }
    val selected = values.find { it.first.toString() == selectedKey } ?: values.last()
    val color = if (income) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
    val max = values.maxOf { it.second }.coerceAtLeast(0.0)
    val min = values.minOf { it.second }.coerceAtMost(0.0)
    val range = (max - min).coerceAtLeast(1.0)
    AnalyticsCard {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            AnalyticsMonthRow(month, onMonthChange)
            Text("過去12か月の$label　${analyticsMoney(values.sumOf { it.second })}")
            Text("${analyticsMonthLabel(selected.first)}の$label　${analyticsMoney(selected.second)}",
                style = MaterialTheme.typography.titleSmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                values.forEach { (key, amount) ->
                    val active = key == selected.first
                    val description = "${analyticsMonthLabel(key)}の$label ${analyticsMoney(amount)}"
                    Column(
                        Modifier.weight(1f).clickable(role = Role.Button) { selectedKey = key.toString() }
                            .semantics(mergeDescendants = true) { contentDescription = description },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Canvas(Modifier.fillMaxWidth().height(106.dp)) {
                            val baseline = if (min < 0) (max / range * size.height).toFloat() else size.height
                            val height = (abs(amount) / range * size.height).toFloat().coerceAtLeast(1.dp.toPx())
                            val top = if (amount < 0) baseline else (baseline - height).coerceAtLeast(0f)
                            drawRect(color.copy(alpha = if (active) 1f else 0.48f),
                                Offset(size.width * 0.18f, top), Size(size.width * 0.64f, height))
                        }
                        Text(key.monthValue.toString(), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
    values.asReversed().forEach { (key, amount) ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(analyticsMonthLabel(key))
            Text(analyticsMoney(amount), color = if (amount == 0.0) MaterialTheme.colorScheme.onSurfaceVariant else color)
        }
    }
}

@Composable
private fun AnalyticsEmpty(message: String) {
    AnalyticsCard {
        Text(message, Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun analyticsColor(value: String, fallback: Color): Color =
    runCatching { Color(android.graphics.Color.parseColor(value)) }.getOrDefault(fallback)

private fun analyticsCategoryName(category: JSONObject, id: String) =
    if (id == transferFeeCategory) "振替・振込手数料" else category.optString("name", "未分類")

private fun analyticsMonthLabel(month: YearMonth) = "${month.year}年${month.monthValue}月"

internal fun analyticsMoney(amount: Double): String =
    (if (amount < 0) "-¥" else "¥") + NumberFormat.getIntegerInstance(Locale.JAPAN).format(abs(Math.round(amount)))

@Composable
internal fun AnalyticsCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        content = content,
    )
}

private enum class PlanningMode(val label: String) { Budget("予算"), Savings("貯金"), Purchase("買い物試算") }
private val planningModes = PlanningMode.entries.map { it.name to it.label }
private val savingsDateLabel = DateTimeFormatter.ofPattern("uuuu年M月d日")

@Composable
fun PlanningScreen(
    state: JSONObject,
    repository: FinanceRepository,
    month: String,
    onMonthChange: (String) -> Unit,
    ledgerId: String?,
    onLedgerChange: ((String?) -> Unit)? = null,
    onChanged: (JSONObject) -> Unit,
    onBack: () -> Unit,
) {
    var modeKey by rememberSaveable { mutableStateOf(PlanningMode.Budget.name) }
    var editor by rememberSaveable { mutableStateOf<String?>(null) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var categoryId by rememberSaveable { mutableStateOf("") }
    var title by rememberSaveable { mutableStateOf("") }
    var amount by rememberSaveable { mutableStateOf("") }
    var targetDate by rememberSaveable { mutableStateOf("") }
    var monthlyContribution by rememberSaveable { mutableStateOf("") }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var saveError by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val mode = PlanningMode.valueOf(modeKey)
    val monthKey = remember(month) { runCatching { YearMonth.parse(month) }.getOrElse { YearMonth.now() } }
    val planningHeader: @Composable (Boolean, () -> Unit) -> Unit = { enabled, add ->
        SettingsTitle("予算・計画", { if (enabled) onBack() }) {
            if (mode != PlanningMode.Savings) TextButton(onClick = add, enabled = enabled) { Text("追加") }
        }
        if (onLedgerChange != null) AnalyticsLedgerFilter(state, ledgerId, { if (enabled) onLedgerChange(it) })
        FinanceSegment(planningModes, modeKey, enabled = enabled) { modeKey = it }
    }
    if (mode == PlanningMode.Purchase) {
        PurchaseScreen(state, repository, monthKey, onMonthChange, ledgerId, onChanged, planningHeader)
        return
    }
    val allBudgets = FinanceDomain.rows(state, "budgets")
    val allGoals = FinanceDomain.rows(state, "savingsGoals")
    val budgets = allBudgets.filter { FinanceDomain.string(it, "ledgerId") == ledgerId }
    val goals = allGoals.filter { ledgerId == null || FinanceDomain.string(it, "ledgerId") == ledgerId }
    val spending = remember(state, ledgerId, monthKey) {
        analyticsEntries(state, ledgerId)
            .filter { it.kind == "expense" && it.month == monthKey.toString() }
            .groupBy(AnalyticsEntry::categoryId)
            .mapValues { (_, entries) -> entries.sumOf(AnalyticsEntry::amount) }
    }
    val budgetCategories = FinanceDomain.categories(state, "expense")

    fun openBudget(row: JSONObject? = null) {
        editor = "budget"
        categoryId = row?.optString("categoryId").orEmpty()
        editId = categoryId.ifBlank { null }
        amount = row?.optString("monthlyLimit").planningMoneyInput()
        saveError = false
    }

    fun openGoal(row: JSONObject? = null, contribution: Boolean = false) {
        editor = if (contribution) "contribution" else "goal"
        editId = row?.optString("id")
        title = row?.optString("title").orEmpty()
        targetDate = row?.let { FinanceDomain.string(it, "targetDate") }.orEmpty()
        monthlyContribution = row?.optString("monthlyContribution").planningMoneyInput()
        amount = if (contribution) monthlyContribution else row?.optString("targetAmount").planningMoneyInput()
        saveError = false
    }

    fun save(key: String, rows: List<JSONObject>) {
        if (saving) return
        saving = true
        saveError = false
        scope.launch {
            try {
                val updated = withContext(Dispatchers.IO) {
                    repository.saveMetadata(JSONObject().put(key, JSONArray(rows)), expectedState = state)
                }
                onChanged(updated)
                editor = null
                confirmDelete = false
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                saveError = true
            } finally {
                saving = false
            }
        }
    }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            planningHeader(!saving) { if (mode == PlanningMode.Budget) openBudget() else openGoal() }
        }
        if (mode == PlanningMode.Budget) {
            item { AnalyticsMonthRow(monthKey, onMonthChange) }
            item {
                val limit = budgets.sumOf { it.optDouble("monthlyLimit", 0.0) }
                val spent = budgets.sumOf { spending[it.optString("categoryId")] ?: 0.0 }
                val balance = limit - spent
                AnalyticsCard {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (budgets.isNotEmpty()) {
                            Text(if (balance < 0) "月間予算の超過" else "月間予算の残り")
                            Text(analyticsMoney(abs(balance)), style = MaterialTheme.typography.headlineMedium,
                                color = if (balance < 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary)
                            Text("${analyticsMoney(spent)} 使用 / ${analyticsMoney(limit)}")
                            PlanningProgress(spent, limit)
                        } else {
                            Text("月間予算がまだありません。カテゴリごとに上限を設定できます。")
                        }
                    }
                }
            }
            items(budgets) { row ->
                val id = row.optString("categoryId")
                val limit = row.optDouble("monthlyLimit", 0.0)
                val used = spending[id] ?: 0.0
                val category = FinanceDomain.category(state, id)
                val remaining = limit - used
                AnalyticsCard {
                    Column(
                        Modifier.fillMaxWidth().clickable(role = Role.Button) { openBudget(row) }.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(category.optString("name"), style = MaterialTheme.typography.titleMedium)
                        Text("${analyticsMoney(used)} 使用 / ${analyticsMoney(limit)}")
                        PlanningProgress(used, limit)
                        Text((if (remaining < 0) "超過 " else "残り ") + analyticsMoney(abs(remaining)),
                            color = if (remaining < 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        } else {
            item {
                val saved = goals.sumOf { it.amount("currentAmount") }
                val achieved = goals.count { it.amount("currentAmount") >= it.amount("targetAmount") }
                AnalyticsCard {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("貯めた金額", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(analyticsMoney(saved), fontSize = 30.sp, fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.secondary)
                        Text("達成 $achieved / ${goals.size} 件", fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item {
                if (goals.isEmpty()) FinanceSection("貯金目標")
                else FinanceSection("貯金目標", "目標を追加") { openGoal() }
            }
            if (goals.isEmpty()) item {
                AnalyticsCard {
                    Column(
                        Modifier.fillMaxWidth().clickable(role = Role.Button) { openGoal() }.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text("貯金目標を追加", fontWeight = FontWeight.SemiBold)
                        Text("目標額を決めて、積立を記録", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                    }
                }
            }
            items(goals, key = { it.optString("id") }) { row ->
                SavingsGoalCard(row, onEdit = { openGoal(row) }, onDeposit = { openGoal(row, contribution = true) })
            }
        }
    }

    val editing = editor ?: return
    val budget = editing == "budget"
    val contributing = editing == "contribution"
    val existingBudget = if (budget) budgets.find { it.optString("categoryId") == categoryId } else null
    val existingGoal = if (budget) null else goals.find { it.optString("id") == editId }
    val entered = amount.toLongOrNull()?.takeIf { it in 1..9_007_199_254_740_991L }
    val monthly = monthlyContribution.toLongOrNull()?.takeIf { it in 1..9_007_199_254_740_991L }
    val current = existingGoal?.optDouble("currentAmount", 0.0) ?: 0.0
    val validDate = targetDate.isBlank() || (Regex("\\d{4}-\\d{2}-\\d{2}").matches(targetDate) &&
        runCatching { LocalDate.parse(targetDate) }.isSuccess)
    val valid = entered != null && when {
        budget -> categoryId.isNotEmpty() && (editId == null || existingBudget != null)
        contributing -> existingGoal != null && current % 1 == 0.0 && current + entered <= 9_007_199_254_740_991.0
        else -> (editId == null || existingGoal != null) && title.trim().isNotEmpty() && validDate &&
            (monthlyContribution.isEmpty() || monthly != null)
    }

    fun confirmSave() {
        if (!valid || entered == null) return
        if (budget) {
            val replacement = JSONObject(existingBudget?.toString() ?: "{}").put("categoryId", categoryId).put("monthlyLimit", entered)
            if (ledgerId != null) replacement.put("ledgerId", ledgerId)
            save("budgets", if (existingBudget == null) allBudgets + replacement else allBudgets.map {
                if (it === existingBudget) replacement else it
            })
        } else {
            val replacement = JSONObject(existingGoal?.toString() ?: "{}")
            if (contributing) {
                replacement.put("currentAmount", current + entered)
            } else {
                replacement.put("id", editId ?: "goal_${UUID.randomUUID()}").put("title", title.trim())
                    .put("targetAmount", entered).put("currentAmount", current)
                if (targetDate.isBlank()) replacement.remove("targetDate") else replacement.put("targetDate", targetDate)
                if (monthly == null) replacement.remove("monthlyContribution") else replacement.put("monthlyContribution", monthly)
                if (ledgerId != null) replacement.put("ledgerId", ledgerId)
            }
            save("savingsGoals", if (existingGoal == null) allGoals + replacement else allGoals.map {
                if (it === existingGoal) replacement else it
            })
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { if (!saving) confirmDelete = false },
            title = { Text(if (budget) "予算を削除しますか？" else "貯金目標を削除しますか？") },
            text = { Text(if (saveError) "変更を保存できませんでした" else "記録済みの取引はそのまま残ります。") },
            confirmButton = {
                TextButton(enabled = !saving, onClick = {
                    if (budget && existingBudget != null) save("budgets", allBudgets.filterNot { it === existingBudget })
                    if (!budget && existingGoal != null) save("savingsGoals", allGoals.filterNot { it === existingGoal })
                }) { Text("削除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(enabled = !saving, onClick = { confirmDelete = false }) { Text("キャンセル") } },
        )
    } else {
        AlertDialog(
            onDismissRequest = { if (!saving) editor = null },
            title = {
                Text(when {
                    budget && existingBudget != null -> "予算を編集"
                    budget -> "予算を追加"
                    contributing -> "積立を記録"
                    existingGoal != null -> "貯金目標を編集"
                    else -> "貯金目標を追加"
                })
            },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (budget) {
                        var choosing by rememberSaveable { mutableStateOf(false) }
                        Box {
                            val name = if (categoryId.isEmpty()) "カテゴリを選択" else FinanceDomain.category(state, categoryId).optString("name")
                            OutlinedButton(onClick = { choosing = true }, enabled = editId == null) { Text(name) }
                            DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }, modifier = Modifier.heightIn(max = 260.dp)) {
                                budgetCategories.forEach { category ->
                                    DropdownMenuItem(text = { Text(category.optString("name")) }, onClick = {
                                        val id = category.optString("id")
                                        categoryId = id
                                        amount = budgets.find { it.optString("categoryId") == id }?.optString("monthlyLimit")
                                            .planningMoneyInput()
                                        choosing = false
                                    })
                                }
                            }
                        }
                    } else if (!contributing) {
                        OutlinedTextField(title, { title = it.take(80) }, label = { Text("目標名") }, singleLine = true)
                    }
                    PlanningAmount(
                        amount,
                        { amount = it },
                        if (budget) "毎月の上限（円）" else if (contributing) "積立額（円）" else "目標額（円）",
                    )
                    if (!budget && !contributing) {
                        OutlinedTextField(targetDate, { targetDate = it.take(10) }, label = { Text("目標日（任意）") },
                            placeholder = { Text("YYYY-MM-DD") }, singleLine = true, isError = !validDate)
                        PlanningAmount(monthlyContribution, { monthlyContribution = it }, "毎月の積立予定（任意）")
                    }
                    if (!contributing && (existingBudget != null || existingGoal != null)) {
                        TextButton(onClick = { saveError = false; confirmDelete = true }, enabled = !saving) {
                            Text("削除", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    if (saveError) Text("変更を保存できませんでした", color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(onClick = ::confirmSave, enabled = valid && !saving) {
                    Text(if (contributing) "積立を記録" else "保存")
                }
            },
            dismissButton = { TextButton(onClick = { editor = null }, enabled = !saving) { Text("キャンセル") } },
        )
    }
}

@Composable
private fun SavingsGoalCard(row: JSONObject, onEdit: () -> Unit, onDeposit: () -> Unit) {
    val target = row.amount("targetAmount")
    val current = row.amount("currentAmount")
    val contribution = row.amount("monthlyContribution")
    val deadline = FinanceDomain.string(row, "targetDate")
    val today = LocalDate.now()
    val plan = remember(target, current, contribution, deadline, today) {
        planSavings(target, current, contribution, deadline, today)
    }
    val displayedDeadline = remember(deadline) {
        deadline?.let { runCatching { LocalDate.parse(it).format(savingsDateLabel) }.getOrDefault(it) }
    }
    val palette = MaterialTheme.colorScheme
    val warning = if (plan.overdue) palette.error else palette.onSurface
    AnalyticsCard {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FinanceBadge(Glyph.Plan)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(row.field("title"), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    displayedDeadline?.let { Text("目標日 $it", color = palette.onSurfaceVariant, fontSize = 12.sp) }
                }
                TextButton(onClick = onEdit) { Text("編集") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom) {
                Text(analyticsMoney(current), color = palette.secondary, fontSize = 23.sp, fontWeight = FontWeight.ExtraBold)
                Text("目標 ${analyticsMoney(target)}", color = palette.onSurfaceVariant, fontSize = 13.sp)
            }
            PlanningProgress(current, target, if (plan.overdue) palette.error else palette.primary)
            val remaining = if (plan.remaining > 0) "残り ${analyticsMoney(plan.remaining)}" else "目標達成"
            Text(remaining + if (plan.overdue) " · 目標日を経過" else "", color = warning, fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold)
            if (plan.remaining > 0) {
                plan.monthlyRequired?.let { required ->
                    val shortfall = plan.monthlyShortfall ?: 0.0
                    val shortage = if (shortfall > 0 && contribution > 0) {
                        " · 積立予定より月 ${analyticsMoney(shortfall)} 不足"
                    } else ""
                    Text("目標日まで月 ${analyticsMoney(required)}$shortage",
                        color = if (shortfall > 0) palette.error else palette.onSurfaceVariant, fontSize = 13.sp)
                }
                plan.monthsToGoal?.let {
                    Text("毎月 ${analyticsMoney(contribution)} の予定 · あと $it か月",
                        color = palette.onSurfaceVariant, fontSize = 13.sp)
                }
            }
            TextButton(onClick = onDeposit, modifier = Modifier.fillMaxWidth()) { Text("積立を記録") }
        }
    }
}

@Composable
private fun PlanningProgress(
    amount: Double,
    target: Double,
    color: Color = if (amount > target) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
) {
    val share = if (target > 0) (amount / target).coerceIn(0.0, 1.0).toFloat() else 0f
    Box(
        Modifier.fillMaxWidth().height(6.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(100)),
    ) {
        if (share > 0f) Box(Modifier.fillMaxWidth(share).height(6.dp).background(color, RoundedCornerShape(100)))
    }
}

@Composable
private fun PlanningAmount(value: String, onChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(Normalizer.normalize(it, Normalizer.Form.NFKC).filter { char -> char in '0'..'9' }.take(16)) },
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
    )
}

private fun String?.planningMoneyInput() = this?.toDoubleOrNull()?.let { Math.round(it).toString() }.orEmpty()
