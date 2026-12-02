package com.disnana.manechan.nativeapp.flows

import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.disnana.manechan.nativeapp.R
import com.disnana.manechan.nativeapp.data.FinanceDomain
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

internal val FinanceCardShape = RoundedCornerShape(20.dp)
private val japanese = Locale.JAPAN
private val dayLabel = DateTimeFormatter.ofPattern("M月d日（E）", japanese)
private val homeDayLabel = DateTimeFormatter.ofPattern("M/d (E)", japanese)
internal val transactionTypes = listOf("income" to "収入", "expense" to "支出", "transfer" to "振替")
private val transactionFilterOptions = listOf("all" to "すべて", "expense" to "支出", "income" to "収入", "transfer" to "振替")
internal val accountTypes = listOf(
    "bank" to "銀行口座", "cash" to "現金・財布", "emoney" to "電子マネー・QR",
    "investment" to "証券・貯蓄口座", "psp" to "決済サービス (Stripe等)",
    "foreign_bank" to "外貨・海外受取口座", "credit" to "クレジットカード",
    "debit" to "デビットカード",
)

internal fun accountTypeName(type: String): String = accountTypes.toMap()[type] ?: "口座"
internal fun monthLabel(month: YearMonth) = "${month.year}年${month.monthValue}月"
private fun onMonth(row: JSONObject, month: YearMonth) = row.field("date").startsWith("$month-")
private fun paymentCard(row: JSONObject) = row.field("type") in listOf("credit", "debit")
@Composable
internal fun HomeScreen(
    state: JSONObject,
    data: FinanceTabData,
    month: YearMonth,
    onMonthChange: (YearMonth) -> Unit,
    onTransactions: () -> Unit,
    onAccounts: () -> Unit,
    onEdit: (String) -> Unit,
    onSettings: () -> Unit,
    onOpenAccount: (String) -> Unit = { onAccounts() },
    onPlanning: (() -> Unit)? = null,
    activeLedgerId: String? = null,
    onActiveLedgerChange: (String?) -> Unit = {},
    haptics: Boolean = true,
    onRowActions: ((JSONObject) -> Unit)? = null,
) {
    val palette = MaterialTheme.colorScheme
    val today = LocalDate.now()
    val balances = data.balances
    val ledger = activeLedgerId.orEmpty()
    var revealedMonth by rememberSaveable { mutableStateOf<String?>(null) }
    val revealAll = revealedMonth == month.toString()
    val changeMonth: (YearMonth) -> Unit = { selected ->
        if (selected != month) revealedMonth = null
        onMonthChange(selected)
    }
    var hidden by rememberSaveable { mutableStateOf(false) }
    val shownAccounts = data.accounts
    val ordinaryAccounts = shownAccounts.filter {
        it.field("type") != "credit" && (it.field("type") != "debit" ||
            it.field("linkedBankAccountId").isBlank() || (balances[accountId(it)] ?: 0.0) != 0.0)
    }
    val cards = shownAccounts.filter { it.field("type") == "credit" }
    val statements = data.statements
    val total = shownAccounts.sumOf { balances[accountId(it)] ?: 0.0 }
    val recent = data.recent
    val accountNames = remember(state) { accountNames(state) }


    FinanceList(
        "ホーム",
        homeStyle = true,
        listModifier = Modifier.monthHorizontalSwipe(month, ledger, haptics, changeMonth),
        actions = {
            if (onPlanning != null) HomeHeaderAction("予算・計画", settings = false, onClick = onPlanning)
            HomeHeaderAction("設定", settings = true, onClick = onSettings)
        },
    ) {
        item {
            FinanceCard(border = true, homeStyle = true, fill = palette.primary.copy(alpha = 0.04f).over(palette.surface)) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val fontScale = LocalDensity.current.fontScale
                        val title: @Composable () -> Unit = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("現在の総資産", Modifier.semantics { heading() }, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                IconButton(onClick = { hidden = !hidden }, modifier = Modifier.size(48.dp).semantics {
                                    contentDescription = if (hidden) "総資産を表示" else "総資産を隠す"
                                }) {
                                    FinanceGlyph(if (hidden) Glyph.VisibilityOff else Glyph.Visibility, palette.onSurfaceVariant, Modifier.size(17.dp))
                                }
                            }
                        }
                        if (maxWidth < 250.dp || fontScale >= 1.4f) {
                            Column(horizontalAlignment = Alignment.Start) {
                                title()
                                LedgerControl(state, ledger, homeStyle = true) { onActiveLedgerChange(it.takeIf(String::isNotBlank)) }
                            }
                        } else {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                title()
                                LedgerControl(state, ledger, homeStyle = true) { onActiveLedgerChange(it.takeIf(String::isNotBlank)) }
                            }
                        }
                    }
                    BasicText(
                        if (hidden) "¥・・・・・・" else yen(total),
                        modifier = Modifier.fillMaxWidth().semantics {
                            if (hidden) contentDescription = "総資産は非表示"
                        },
                        style = TextStyle(
                            color = if (hidden) palette.onSurface else amountColor(total),
                            fontSize = 37.sp, lineHeight = 47.sp, fontWeight = FontWeight.ExtraBold, fontFeatureSettings = "tnum",
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        autoSize = TextAutoSize.StepBased(12.sp, 37.sp, 0.25.sp),
                    )
                }
            }
        }
        item {
            Column(Modifier.padding(top = 16.dp)) {
                HomeSectionTitle("月の収支")
                Spacer(Modifier.height(8.dp))
                CashFlowCard(month, data.monthTotals, changeMonth, homeStyle = true)
            }
        }
        item {
            Column {
                HomeSectionTitle("口座別残高", "口座を見る", onAction = onAccounts)
                FinanceCard(border = true, homeStyle = true) {
                    val visible = if (revealAll) ordinaryAccounts else ordinaryAccounts.take(4)
                    if (visible.isEmpty()) EmptyFinanceRow("この家計グループに表示する口座がありません")
                    visible.forEachIndexed { index, account ->
                        if (index > 0) FinanceDivider()
                        FinanceAccountRow(account, balances[accountId(account)] ?: 0.0, homeStyle = true) {
                            onOpenAccount(accountId(account))
                        }
                    }
                    if (ordinaryAccounts.size > 4) {
                        FinanceDivider()
                        TextButton(onClick = { revealedMonth = if (revealAll) null else month.toString() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(if (revealAll) "口座を折りたたむ" else "残りの${ordinaryAccounts.size - 4}件を表示")
                        }
                    }
                }
            }
        }
        if (cards.isNotEmpty()) {
            item {
                Column(Modifier.padding(top = 16.dp)) {
                    HomeSectionTitle("カードの支払い")
                    Spacer(Modifier.height(8.dp))
                    FinanceCard(border = true, homeStyle = true) {
                        cards.forEachIndexed { index, account ->
                            if (index > 0) FinanceDivider()
                            val statement = statements.getValue(accountId(account))
                            val warning = paymentWarning(account, month, statement.remaining, today) ?:
                                paymentWarning(account, month.plusMonths(1), statement.nextRemaining, today)
                            FinanceAccountRow(account, -statement.remaining, "${monthLabel(month)}分の残額", warning, homeStyle = true) {
                                onOpenAccount(accountId(account))
                            }
                        }
                    }
                }
            }
        }
        item {
            Column {
                HomeSectionTitle("最近の取引", "すべて見る", onAction = onTransactions)
                FinanceCard {
                    if (recent.isEmpty()) EmptyFinanceRow("この月の取引はまだありません")
                    recent.forEach { tx ->
                        FinanceTransactionRow(state, accountNames, tx, true, false, homeStyle = true, onActions = onRowActions) {
                            onEdit(tx.field("id"))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun TransactionsScreen(
    state: JSONObject,
    data: FinanceTabData,
    month: YearMonth,
    onMonthChange: (YearMonth) -> Unit,
    onEdit: (String) -> Unit,
    onReceipt: (() -> Unit)? = null,
    onSearch: (() -> Unit)? = null,
    filter: String,
    onFilterChange: (String) -> Unit,
    activeLedgerId: String? = null,
    onActiveLedgerChange: (String?) -> Unit = {},
    haptics: Boolean = true,
    onRowActions: ((JSONObject) -> Unit)? = null,
) {
    val ledger = activeLedgerId.orEmpty()
    var calendar by rememberSaveable { mutableStateOf(false) }
    var pickedDay by rememberSaveable { mutableStateOf("") }
    val today = LocalDate.now()
    val selected = selectedCalendarDate(month, pickedDay, today)
    val day = selected.toString()
    val days = remember(data, calendar, day, filter) {
        when {
            calendar -> data.days[day]?.let { mapOf(day to it) }.orEmpty()
            filter == "all" -> data.days
            else -> data.days.mapValues { (_, rows) -> rows.filter { it.field("type") == filter } }
                .filterValues { it.isNotEmpty() }
        }
    }

    FinanceList(
        "取引",
        listModifier = Modifier.monthHorizontalSwipe(month, Triple(ledger, calendar, filter), haptics, onMonthChange),
        itemSpacing = 0.dp,
        actions = {
            Row(Modifier.padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onReceipt != null) TransactionHeaderAction("レシートを読み取る", Glyph.Scanner, haptics, onClick = onReceipt)
                if (onSearch != null) TransactionHeaderAction("取引を検索", Glyph.Search, haptics, onClick = onSearch)
                Row(Modifier.selectableGroup()) {
                    TransactionHeaderAction("一覧表示", Glyph.List, haptics, selected = !calendar) {
                        calendar = false
                        pickedDay = ""
                    }
                    TransactionHeaderAction("カレンダー表示", Glyph.Calendar, haptics, selected = calendar) { calendar = true }
                }
            }
        },
    ) {
        item {
            Row(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 10.dp), horizontalArrangement = Arrangement.End) {
                LedgerControl(state, ledger, transactionStyle = true) { onActiveLedgerChange(it.takeIf(String::isNotBlank)) }
            }
        }
        if (!calendar) item {
            FinanceSegment(transactionFilterOptions, filter, prominent = true, onSelect = onFilterChange)
            Spacer(Modifier.height(16.dp))
        }
        item {
            CashFlowCard(month, data.monthTotals, onMonthChange, showNetSign = false)
            Spacer(Modifier.height(16.dp))
        }
        if (calendar) item {
            TransactionCalendar(month, data.transactionDayTotals, selected, today, haptics) { pickedDay = it.toString() }
            Spacer(Modifier.height(10.dp))
        }
        if (days.isEmpty()) item {
            Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
                Text(if (calendar) "この日の取引はありません" else "${monthLabel(month)}の該当する取引はありません",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        transactionDayItems(
            days, state, data.accountNames, calendar, onEdit, onRowActions,
            totals = if (calendar || filter == "all") data.transactionDayTotals else emptyMap(),
            categories = data.transactionCategories,
        )
    }
}

@Composable
private fun TransactionHeaderAction(
    label: String,
    glyph: Glyph,
    haptics: Boolean,
    selected: Boolean? = null,
    onClick: () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    val view = LocalView.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val click: () -> Unit = {
        if (haptics) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        onClick()
    }
    val action = if (selected == null) {
        Modifier.clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = click)
    } else {
        Modifier.selectable(selected, interactionSource = interaction, indication = null, role = Role.Button, onClick = click)
    }
    Box(
        Modifier.size(44.dp)
            .background(if (selected == true || pressed) palette.surfaceVariant else Color.Transparent, RoundedCornerShape(12.dp))
            .then(action)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        FinanceGlyph(glyph, if (selected == true) palette.primary else palette.onSurface, Modifier.size(20.dp))
    }
}

@Composable
internal fun AccountsScreen(
    state: JSONObject,
    data: FinanceTabData,
    month: YearMonth,
    onEdit: (String?) -> Unit,
    onSettings: () -> Unit,
    onReorder: suspend (List<String>, List<String>) -> Unit,
    onAddCard: (() -> Unit)? = null,
    activeLedgerId: String? = null,
    onActiveLedgerChange: (String?) -> Unit = {},
) {
    val ledger = activeLedgerId.orEmpty()
    val allAccounts = remember(state) { FinanceDomain.rows(state, "accounts") }
    val allIds = remember(allAccounts) { allAccounts.map(::accountId) }
    val names = remember(allAccounts) { allAccounts.associate { accountId(it) to it.field("name") } }
    val accounts = data.accounts
    val balances = data.balances
    val cashAccounts = accounts.filterNot(::paymentCard)
    val cards = accounts.filter(::paymentCard)
    val total = cashAccounts.sumOf { balances[accountId(it)] ?: 0.0 }
    var originalOrder by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val sorting = originalOrder != null

    fun saveOrder(order: List<String>, close: Boolean = false) {
        if (saving) return
        error = false
        if (order == allIds) {
            if (close) originalOrder = null
            return
        }
        saving = true
        scope.launch {
            try {
                onReorder(order, allIds)
                if (close) originalOrder = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = true
            } finally {
                saving = false
            }
        }
    }

    val cancel: () -> Unit = { originalOrder?.let { saveOrder(it, close = true) } }
    BackHandler(enabled = sorting, onBack = cancel)
    FinanceList("口座", actions = { HomeHeaderAction("設定", settings = true, onClick = onSettings) }) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                if (sorting) {
                    Text("並べ替え", Modifier.weight(1f).padding(start = 4.dp),
                        fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    TextButton(onClick = cancel, enabled = !saving) { Text("キャンセル") }
                    TextButton(onClick = {
                        error = false
                        originalOrder = null
                    }, enabled = !saving) { Text("完了") }
                } else {
                    LedgerControl(state, ledger) { onActiveLedgerChange(it.takeIf(String::isNotBlank)) }
                    if (cashAccounts.size > 1 || cards.size > 1) {
                        TextButton(onClick = { originalOrder = ArrayList(allIds) }) { Text("並べ替え") }
                    }
                }
            }
        }
        if (error) item {
            Text("並べ替えを保存できませんでした。もう一度お試しください。", color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        if (!sorting) item {
            FinanceCard(fill = MaterialTheme.colorScheme.primaryContainer, border = true) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("口座残高の合計", Modifier.weight(1f).semantics { heading() },
                        fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text(yen(total), color = amountColor(total), fontWeight = FontWeight.ExtraBold, fontSize = 23.sp)
                }
            }
        }
        item { HomeSectionTitle("口座", if (sorting) null else "口座を追加", compact = true) { onEdit(null) } }
        item {
            AccountSummaryList(cashAccounts, names, balances, empty = "この家計グループに口座がありません",
                sorting = sorting, enabled = !saving, onEdit = onEdit, allIds = allIds, onOrderChanged = { saveOrder(it) })
        }
        item { HomeSectionTitle("カード", if (sorting || onAddCard == null) null else "カードを追加", compact = true, onAction = onAddCard) }
        item {
            AccountSummaryList(cards, names, balances, empty = "この家計グループにカードがありません",
                sorting = sorting, enabled = !saving, onEdit = onEdit, allIds = allIds, onOrderChanged = { saveOrder(it) },
                billingAmounts = data.statements.mapValues { (_, statement) -> statement.remaining },
                billLabel = "${monthLabel(month)}分の残額")
        }
    }
}

@Composable
fun AccountDetailScreen(
    state: JSONObject,
    accountId: String,
    month: YearMonth,
    onEditAccount: (String) -> Unit,
    onEditTransaction: (String) -> Unit,
    onBack: () -> Unit,
    onMoveLedger: suspend (JSONObject, String) -> Unit,
    onMonthChange: ((YearMonth) -> Unit)? = null,
    onEditBilling: ((String, YearMonth) -> Unit)? = null,
    onRecordPayment: ((String, YearMonth) -> Unit)? = null,
    onRecordExpense: ((String) -> Unit)? = null,
    haptics: Boolean = true,
    onRowActions: ((JSONObject) -> Unit)? = null,
) {
    val accounts = remember(state) { FinanceDomain.rows(state, "accounts") }
    val account = accounts.find { it.field("id") == accountId }
    if (account == null) {
        FinanceList("口座", onBack) { item { EmptyFinanceRow("口座が見つかりません") } }
        return
    }
    val accountNames = remember(accounts) { accounts.associate { it.field("id") to it.field("name") } }
    val today = LocalDate.now()
    val balance = remember(state, accountId, today) { currentBalances(state, today)[accountId] ?: 0.0 }
    val all = remember(state) { FinanceDomain.rows(state, "transactions") }
    val accountRows = remember(all, accountId) {
        all.filter { it.field("accountId") == accountId || it.field("toAccountId") == accountId }
    }
    val monthRows = remember(accountRows, month) { accountRows.filter { onMonth(it, month) } }
    val days = remember(monthRows) { monthRows.groupBy { it.field("date") }.toSortedMap(compareByDescending<String> { it }) }
    val debit = account.field("type") == "debit"
    val card = paymentCard(account)
    val bank = accounts.find { it.field("id") == account.field("linkedBankAccountId") && it.field("type") == "bank" }
    val ledgers = remember(state) { FinanceDomain.orderedLedgers(state).associateBy { it.field("id") } }
    val ledger = remember(state, account) { FinanceDomain.accountLedger(account, FinanceDomain.ledgers(state)) }
    val scope = rememberCoroutineScope()
    var choosingLedger by rememberSaveable(accountId) { mutableStateOf(false) }
    var savingLedger by remember(accountId) { mutableStateOf(false) }
    var ledgerError by rememberSaveable(accountId) { mutableStateOf(false) }
    BackHandler(enabled = savingLedger) {}
    val statement = remember(account, accountRows, month, balance) {
        if (account.field("type") == "credit") cardStatement(account, accountRows, balance, month) else null
    }
    val palette = MaterialTheme.colorScheme
    FinanceList(
        account.field("name"),
        onBack = { if (!savingLedger) onBack() },
        homeStyle = true,
        listModifier = Modifier.monthHorizontalSwipe(month, accountId, haptics, onMonthChange),
    ) {
        if (statement != null) {
            item {
                CreditStatementCard(
                    account, statement, today, onMonthChange,
                    onEditBilling?.let { edit -> { if (!savingLedger) edit(accountId, month) } },
                    onRecordPayment?.let { record -> { if (!savingLedger) record(accountId, month) } },
                )
            }
            item {
                Spacer(Modifier.height(16.dp))
                CreditUsageCard(statement)
            }
        } else {
            item {
                val numbers = if (debit) monthRows.filter { it.field("type") == "expense" && it.field("accountId") == accountId }
                    .sumOf(::effectiveExpense) else balance
                FinanceCard(border = true) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val tint = palette.primary
                            Box(Modifier.size(36.dp).background(tint.copy(alpha = 0.14f), CircleShape),
                                contentAlignment = Alignment.Center) {
                                Icon(painterResource(accountTypeIcon(account.field("type"))), contentDescription = null,
                                    tint = tint, modifier = Modifier.size(17.3.dp))
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(if (debit) "選択月の利用額" else "現在の残高",
                                    Modifier.semantics { heading() }, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                Text(accountTypeName(account.field("type")), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                            }
                        }
                        AccountDetailAmount(yen(numbers), amountColor(if (debit) -numbers else numbers),
                            Modifier.fillMaxWidth(), fontSize = 34, weight = FontWeight.ExtraBold)
                    }
                }
            }
            item {
                Spacer(Modifier.height(16.dp))
                AccountDetailMonthBar(month, onMonthChange)
            }
        }
        item {
            Spacer(Modifier.height(16.dp))
            AccountDetailHeading(if (card) "カード情報" else "口座情報") {
                if (!savingLedger) onEditAccount(accountId)
            }
        }
        item {
            FinanceCard(border = true) {
                val tint = ledgerColor(ledger.field("color")) ?: palette.primary
                AccountInformationRow("家計グループ", ledger.field("name"), leading = {
                    Box(Modifier.size(32.dp).background(tint.copy(alpha = 0.14f), CircleShape),
                        contentAlignment = Alignment.Center) {
                        LedgerIcon(ledger, Modifier.size(15.4.dp))
                    }
                }, onClick = { choosingLedger = true }, enabled = !savingLedger)
                if (card) {
                    FinanceDivider()
                    AccountInformationRow("引落口座", bank?.field("name") ?: "未設定")
                    if (onRecordExpense != null) {
                        FinanceDivider()
                        AccountInformationRow("このカードで支出を記録", enabled = !savingLedger) { onRecordExpense(accountId) }
                    }
                }
            }
            if (ledgerError) {
                Text("家計グループを変更できませんでした。もう一度お試しください。",
                    Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    color = palette.error, fontSize = 13.sp)
            }
        }
        item {
            Spacer(Modifier.height(16.dp))
            AccountDetailHeading("取引履歴")
        }
        if (days.isEmpty()) item {
            Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
                Text("この月の取引はありません", color = palette.onSurfaceVariant)
            }
        }
        // The account history uses the same inset day groups as the transaction calendar.
        transactionDayItems(days, state, accountNames, calendar = true,
            onEdit = { id -> if (!savingLedger) onEditTransaction(id) },
            onActions = onRowActions?.let { actions -> { row -> if (!savingLedger) actions(row) } })
    }
    val currentLedger = ledger.field("id")
    if (choosingLedger) LedgerChoiceSheet(
        ledgers.values.toList(), currentLedger,
        onClose = { choosingLedger = false },
    ) { selected ->
        if (!savingLedger && selected != currentLedger) {
            savingLedger = true
            ledgerError = false
            scope.launch {
                try {
                    onMoveLedger(account, selected)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    ledgerError = true
                } finally {
                    savingLedger = false
                }
            }
        }
    }
}

@Composable
private fun AccountDetailHeading(title: String, onSettings: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
        Text(title, Modifier.semantics { heading() }, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        if (onSettings != null) Text("設定", Modifier.clickable(role = Role.Button, onClick = onSettings),
            color = MaterialTheme.colorScheme.primary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun AccountDetailMonthBar(month: YearMonth, onChange: ((YearMonth) -> Unit)?) {
    var selectingMonth by rememberSaveable { mutableStateOf(false) }
    if (onChange == null) {
        Box(Modifier.fillMaxWidth().heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
            Text(monthLabel(month), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
        return
    }
    HomeMonthActions(month, onChange, actionSize = 44.dp) { selectingMonth = true }
    if (selectingMonth) FinanceMonthPicker(month, onCancel = { selectingMonth = false }) { selected ->
        selectingMonth = false
        onChange(selected)
    }
}

@Composable
private fun AccountDetailAmount(
    amount: String, color: Color, modifier: Modifier = Modifier, fontSize: Int = 16,
    weight: FontWeight = FontWeight.Bold,
) {
    BasicText(amount, modifier,
        style = TextStyle(color = color, fontWeight = weight, fontSize = fontSize.sp, fontFeatureSettings = "tnum"),
        autoSize = TextAutoSize.StepBased(11.sp, fontSize.sp, 0.5.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun AccountInformationRow(
    label: String, value: String = "", leading: (@Composable () -> Unit)? = null,
    enabled: Boolean = true, onClick: (() -> Unit)? = null,
) {
    val palette = MaterialTheme.colorScheme
    BoxWithConstraints(
        Modifier.fillMaxWidth().then(if (onClick == null) Modifier else Modifier.clickable(
            enabled = enabled, role = Role.Button, onClick = onClick,
        )).heightIn(min = 52.dp).padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val valueWidth = maxWidth * 0.5f
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            leading?.invoke()
            Text(label, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (value.isNotBlank()) Text(value, Modifier.widthIn(max = valueWidth), fontWeight = FontWeight.Bold,
                fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (onClick != null) Icon(painterResource(R.drawable.finance_account_chevron_right), contentDescription = null,
                modifier = Modifier.size(14.dp), tint = palette.onSurfaceVariant)
        }
    }
}

@Composable
private fun CreditStatementCard(
    account: JSONObject,
    statement: CardStatement,
    today: LocalDate,
    onMonthChange: ((YearMonth) -> Unit)?,
    onEdit: (() -> Unit)?,
    onRecord: (() -> Unit)?,
) {
    val palette = MaterialTheme.colorScheme
    val paid = statement.gross > 0 && statement.remaining == 0.0
    val nextMonth = statement.month.plusMonths(1)
    val nextAmount = yen(statement.nextRemaining)
    FinanceCard(border = true) {
        FinanceMonthHeader(statement.month, onMonthChange, homeStyle = true)
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("支払残額", Modifier.semantics { heading() }, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text(
                    if (paid) "支払い済み" else if (statement.confirmed) "確定" else "見込み",
                    Modifier.background(if (paid) palette.primary.copy(alpha = .1f) else palette.surfaceVariant,
                        RoundedCornerShape(8.dp)).padding(horizontal = 9.dp, vertical = 4.dp),
                    color = if (paid) palette.primary else palette.onSurfaceVariant,
                    fontSize = 12.sp, fontWeight = FontWeight.Bold,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AccountDetailAmount(yen(statement.remaining), amountColor(-statement.remaining),
                    Modifier.fillMaxWidth(), fontSize = 36, weight = FontWeight.ExtraBold)
                Text("${cardDayLabel(account.optInt("paymentDay", 27).coerceIn(1, 31))}払い · ${cardCycleLabel(account, statement.month)}",
                    color = palette.onSurfaceVariant, fontSize = 13.sp)
                paymentWarning(account, statement.month, statement.remaining, today)?.let {
                    Text(it, color = palette.error, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
            if (statement.settled > 0) Text("請求額 ${yen(statement.gross)} · 支払い記帳済み ${yen(statement.settled)}",
                color = palette.onSurfaceVariant, fontSize = 13.sp)
            if ((onRecord != null && statement.remaining > 0) || onEdit != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (onRecord != null && statement.remaining > 0) Button(
                        onClick = onRecord, modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                        shape = RoundedCornerShape(10.dp),
                    ) { Text("支払いを記録", fontSize = 14.sp, fontWeight = FontWeight.Bold) }
                    if (onEdit != null) TextButton(onClick = onEdit) {
                        Text(if (statement.confirmed) "確定額を編集" else "確定額を入力",
                            fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        HorizontalDivider(thickness = Dp.Hairline, color = palette.outline)
        BoxWithConstraints(
            Modifier.fillMaxWidth().background(palette.surfaceVariant)
                .then(if (onMonthChange == null) Modifier else Modifier.clickable(role = Role.Button) {
                    onMonthChange(nextMonth)
                }.semantics { contentDescription = "翌月の支払残額 ${monthLabel(nextMonth)} $nextAmount" })
                .heightIn(min = 56.dp).padding(14.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            val balanceWidth = maxWidth * 0.36f
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(32.dp).background(palette.primary.copy(alpha = 0.14f), CircleShape),
                    contentAlignment = Alignment.Center) {
                    FinanceGlyph(Glyph.Calendar, palette.primary, Modifier.size(15.4.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("翌月の支払残額", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text("${monthLabel(nextMonth)} · ${if (statement.nextConfirmed) "確定" else "見込み"}",
                        color = palette.onSurfaceVariant, fontSize = 12.sp)
                    paymentWarning(account, nextMonth, statement.nextRemaining, today)?.let {
                        Text(it, color = palette.error, fontSize = 12.sp)
                    }
                }
                AccountDetailAmount(nextAmount, palette.onSurface, Modifier.widthIn(max = balanceWidth))
                if (onMonthChange != null) Icon(painterResource(R.drawable.finance_account_chevron_right),
                    contentDescription = null, modifier = Modifier.size(12.dp), tint = palette.primary)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CreditUsageCard(statement: CardStatement) {
    val palette = MaterialTheme.colorScheme
    FinanceCard(border = true) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("カードの利用状況", Modifier.semantics { heading() }, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            if (statement.limit > 0) {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("現在の利用可能額", Modifier.padding(end = 5.dp), color = palette.onSurfaceVariant, fontSize = 13.sp)
                        AccountDetailAmount(yen((statement.limit - statement.unpaid).coerceAtLeast(0.0)), amountColor(0.0))
                    }
                    val progress = roundLikeJs(statement.unpaid / statement.limit * 100).toInt().coerceIn(0, 100).toFloat()
                    Box(Modifier.fillMaxWidth().height(6.dp).background(palette.surfaceVariant, CircleShape)
                        .semantics {
                            contentDescription = "利用枠の使用率"
                            progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..100f)
                        }) {
                        if (progress > 0f) {
                            Box(Modifier.fillMaxWidth(progress / 100f).height(6.dp).background(palette.primary, CircleShape))
                        }
                    }
                    Text("利用枠 ${yen(statement.limit)}", color = palette.onSurfaceVariant, fontSize = 12.sp)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (statement.limit > 0) HorizontalDivider(thickness = Dp.Hairline, color = palette.outline)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("現在の未払い残高", color = palette.onSurfaceVariant, fontSize = 12.sp)
                        AccountDetailAmount(yen(statement.unpaid), amountColor(-statement.unpaid), fontSize = 17)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("${statement.month.monthValue}月のカード利用額", color = palette.onSurfaceVariant, fontSize = 12.sp)
                        AccountDetailAmount(yen(statement.usage), palette.onSurface, fontSize = 17)
                    }
                }
            }
        }
    }
}

@Composable
private fun FinanceAccountRow(
    account: JSONObject, balance: Double, valueLabel: String? = null, warning: String? = null,
    homeStyle: Boolean = false, onClick: () -> Unit,
) {
    val type = account.field("type")
    val detail = listOf(accountTypeName(type), account.field("institution"), valueLabel.orEmpty())
        .filter { it.isNotBlank() }.joinToString(" · ") + warning?.let { "\n$it" }.orEmpty()
    FinanceValueRow(account.field("name"), detail, yen(balance), amountColor(balance),
        if (paymentCard(account)) Glyph.Card else if (type == "bank" || type == "foreign_bank") Glyph.Bank else Glyph.Wallet,
        onClick, homeStyle = homeStyle, badgeTone = if (homeStyle) when (type) {
            "credit" -> Color(0xFF8167BF)
            "bank", "foreign_bank" -> MaterialTheme.colorScheme.secondary
            else -> MaterialTheme.colorScheme.primary
        } else MaterialTheme.colorScheme.primary)
}

private fun accountNames(state: JSONObject): Map<String, String> =
    FinanceDomain.rows(state, "accounts").associate { it.field("id") to it.field("name") }

@Composable
internal fun FinanceTransactionRow(
    state: JSONObject, accountNames: Map<String, String>, tx: JSONObject, showDate: Boolean, showMemo: Boolean,
    homeStyle: Boolean = false, listStyle: Boolean = false, onActions: ((JSONObject) -> Unit)? = null,
    projectedCategory: JSONObject? = null, onClick: () -> Unit,
) {
    val category = projectedCategory ?: remember(state, tx) { FinanceDomain.category(state, tx.field("categoryId")) }
    val type = tx.field("type")
    val account = accountNames[tx.field("accountId")] ?: "口座"
    val destination = tx.field("toAccountId")
    val other = if (destination.isBlank()) "" else accountNames[destination] ?: "口座"
    val amount = tx.amount()
    val subtitle = when {
        type == "transfer" -> "$account → $other"
        showMemo -> "$account · ${category.field("name")}"
        else -> "${category.field("name")} · $account"
    }
    val date = if (showDate) dateOf(tx)?.format(if (homeStyle) homeDayLabel else dayLabel)?.plus(" · ").orEmpty() else ""
    val memo = if (showMemo) tx.field("memo").trim() else ""
    val fees = if (type == "transfer") {
        tx.amount("transferFee") + tx.amount("platformTransferFee") + tx.amount("fxConversionFee")
    } else 0.0
    val pointDetail = transactionPointDetail(type, amount, tx.amount("pointUsed"), fees)
    val detail = when {
        pointDetail.isEmpty() -> memo
        memo.isEmpty() -> pointDetail
        else -> "$pointDetail\n$memo"
    }
    val colors = MaterialTheme.colorScheme
    val useCategoryBadge = homeStyle || listStyle
    val categoryIcon = FinanceDomain.string(category, "icon") ?: tx.field("categoryId")
    val badgeTone = if (useCategoryBadge) remember(category, colors.primary) {
        runCatching { Color(android.graphics.Color.parseColor(category.field("color"))) }.getOrDefault(colors.primary)
    } else colors.primary
    val amountTint = when {
        amount == 0.0 || type == "income" -> colors.secondary
        type == "expense" -> colors.error
        else -> colors.onSurface
    }
    FinanceValueRow(
        tx.field("title").ifBlank { category.field("name") },
        "$date$subtitle",
        transactionListAmount(type, amount),
        amountTint,
        when {
            type == "transfer" -> Glyph.Transfer
            categoryIcon == "food" -> Glyph.Food
            useCategoryBadge && categoryIcon == "salary" -> Glyph.Payments
            useCategoryBadge && type == "income" -> Glyph.Money
            else -> Glyph.Receipt
        },
        onClick, homeStyle = useCategoryBadge, transactionStyle = useCategoryBadge,
        badgeTone = badgeTone,
        onLongClick = onActions?.let { show -> { show(tx) } },
        detail = detail,
    )
}

@Composable
private fun FinanceValueRow(
    title: String, subtitle: String, value: String, valueColor: Color, glyph: Glyph, onClick: () -> Unit,
    homeStyle: Boolean = false, transactionStyle: Boolean = false, badgeTone: Color = MaterialTheme.colorScheme.primary,
    onLongClick: (() -> Unit)? = null,
    detail: String = "",
) {
    Row(
        Modifier.fillMaxWidth().then(
            if (onLongClick == null) Modifier.clickable(role = if (homeStyle) Role.Button else null, onClick = onClick)
            else Modifier.combinedClickable(role = Role.Button, onClick = onClick,
                onLongClickLabel = "取引の操作", onLongClick = onLongClick, hapticFeedbackEnabled = false),
        )
            .heightIn(min = if (transactionStyle) 64.dp else if (homeStyle) 60.dp else 62.dp)
            .padding(horizontal = if (transactionStyle) 16.dp else 12.dp, vertical = if (homeStyle) 8.dp else 9.dp),
        horizontalArrangement = Arrangement.spacedBy(if (transactionStyle) 12.dp else if (homeStyle) 9.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (homeStyle) {
            val filled = transactionStyle && MaterialTheme.colorScheme.background.luminance() < 0.5f
            val size = if (transactionStyle) 40.dp else 36.dp
            val ink = if (!filled) badgeTone else if (badgeTone.luminance() > 0.179f) Color.Black else Color.White
            Box(Modifier.size(size).background(if (filled) badgeTone else badgeTone.copy(alpha = 0.14f), CircleShape),
                contentAlignment = Alignment.Center) { FinanceGlyph(glyph, ink, Modifier.size(size * 0.48f)) }
        } else FinanceBadge(glyph)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (homeStyle) Text(title, fontSize = if (transactionStyle) 16.sp else 15.sp,
                lineHeight = 20.sp, fontWeight = if (transactionStyle) FontWeight.SemiBold else FontWeight.Bold,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            else Text(title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotEmpty()) Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = if (transactionStyle) 13.sp else 12.sp, lineHeight = 17.sp,
                maxLines = if (transactionStyle) 1 else if (homeStyle) 2 else Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis)
            if (detail.isNotEmpty()) Text(detail, Modifier.padding(top = 2.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, lineHeight = 18.sp,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (homeStyle) Text(value, color = valueColor, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1,
            style = TextStyle(fontFeatureSettings = "tnum"))
        else Text(value, color = valueColor, fontWeight = FontWeight.Bold, maxLines = 1)
        if (!transactionStyle) FinanceGlyph(Glyph.Right, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.size(12.dp))
    }
}

@Composable
private fun CashFlowCard(
    month: YearMonth, stats: CashFlow, onChange: (YearMonth) -> Unit,
    showNetSign: Boolean = true, homeStyle: Boolean = false,
) {
    FinanceCard(border = true, homeStyle = homeStyle) {
        FinanceMonthHeader(month, onChange, homeStyle = true)
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 11.dp)) {
            FinanceMoneyStat("収入", stats.income, stats.income)
            FinanceMoneyStat("支出", stats.expense, -stats.expense)
            FinanceMoneyStat("収支", stats.net, stats.net, plus = showNetSign && stats.net > 0)
        }
    }
}

@Composable
internal fun FinanceMonthHeader(
    month: YearMonth,
    onChange: ((YearMonth) -> Unit)?,
    homeStyle: Boolean = false,
    plainSurface: Boolean = false,
    actionSize: Dp = 48.dp,
) {
    var picker by rememberSaveable { mutableStateOf(false) }
    if (homeStyle && onChange != null) {
        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer)) {
            HomeMonthActions(month, onChange, actionSize) { picker = true }
            HorizontalDivider(thickness = Dp.Hairline, color = MaterialTheme.colorScheme.outline)
        }
    } else Row(
        Modifier.fillMaxWidth().then(
            if (plainSurface) Modifier else Modifier.background(MaterialTheme.colorScheme.surfaceVariant),
        ),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        if (onChange != null) FinanceIconAction("前の月", Glyph.Left, { onChange(month.minusMonths(1)) }, outlined = false)
        TextButton(enabled = onChange != null, onClick = { picker = true }) {
            Text(monthLabel(month), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
        }
        if (onChange != null) FinanceIconAction("次の月", Glyph.Right, { onChange(month.plusMonths(1)) }, outlined = false)
    }
    if (picker && onChange != null) {
        FinanceMonthPicker(month, onCancel = { picker = false }) { selected ->
            picker = false
            onChange(selected)
        }
    }
}

@Composable
private fun FinanceMonthPicker(month: YearMonth, onCancel: () -> Unit, onApply: (YearMonth) -> Unit) {
    val colors = MaterialTheme.colorScheme
    var year by rememberSaveable { mutableIntStateOf(month.year) }
    var selectedMonth by rememberSaveable { mutableIntStateOf(month.monthValue) }
    var yearPage by rememberSaveable { mutableStateOf<Int?>(null) }
    val firstYear = yearPage
    val choosingYear = firstYear != null
    val caption = if (firstYear == null) "${year}年" else "$firstYear〜${firstYear + 11}年"

    fun step(direction: Int) {
        if (firstYear == null) year = (year + direction).coerceIn(1, 9999)
        else yearPage = (firstYear + direction * 12).coerceIn(1, 9988)
    }

    Dialog(onDismissRequest = onCancel) {
        Surface(shape = RoundedCornerShape(28.dp), color = colors.surface, modifier = Modifier.widthIn(max = 360.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(
                    Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("年月を選ぶ", Modifier.semantics { heading() }, fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold, color = colors.onSurfaceVariant)
                    Text(monthLabel(YearMonth.of(year, selectedMonth)), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.ExtraBold, style = TextStyle(fontFeatureSettings = "tnum"))
                    Row(
                        Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        MonthPickerStep(if (choosingYear) "前の12年" else "前年", Glyph.Left,
                            enabled = (firstYear ?: year) > 1, onClick = { step(-1) })
                        Row(
                            Modifier.weight(1f).heightIn(min = 48.dp)
                                .clickable(role = Role.Button) { yearPage = if (choosingYear) null else (year - 10).coerceIn(1, 9988) }
                                .semantics {
                                    contentDescription = if (choosingYear) "月の選択に戻る" else "${year}年。年を変更"
                                    stateDescription = if (choosingYear) "年を選択中" else "月を選択中"
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                        ) {
                            Text(caption, Modifier.clearAndSetSemantics {}, fontSize = 16.sp,
                                fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            FinanceGlyph(Glyph.Down, colors.primary, Modifier.size(12.dp).rotate(if (choosingYear) 180f else 0f))
                        }
                        MonthPickerStep(if (choosingYear) "次の12年" else "翌年", Glyph.Right,
                            enabled = if (firstYear == null) year < 9999 else firstYear < 9988, onClick = { step(1) })
                    }
                    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        repeat(3) { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                repeat(4) { column ->
                                    val offset = row * 4 + column
                                    val value = (firstYear ?: 1) + offset
                                    val selected = if (choosingYear) value == year else value == selectedMonth
                                    Box(
                                        Modifier.weight(1f).heightIn(min = 48.dp)
                                            .background(if (selected) colors.primary else Color.Transparent, CircleShape)
                                            .selectable(selected = selected, role = Role.Button, onClick = {
                                                if (choosingYear) {
                                                    year = value
                                                    yearPage = null
                                                } else selectedMonth = value
                                            }),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text("$value${if (choosingYear) "年" else "月"}", fontSize = 15.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (selected) colors.onPrimary else colors.onSurface)
                                    }
                                }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) { Text("キャンセル") }
                    Button(onClick = { onApply(YearMonth.of(year, selectedMonth)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("適用") }
                }
            }
        }
    }
}

@Composable
private fun MonthPickerStep(label: String, glyph: Glyph, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp).semantics { contentDescription = label }) {
        val colors = MaterialTheme.colorScheme
        FinanceGlyph(glyph, if (enabled) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.38f), Modifier.size(17.dp))
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.FinanceMoneyStat(
    label: String, amount: Double, colorAmount: Double, plus: Boolean = false,
) {
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            lineHeight = 16.sp, fontWeight = FontWeight.SemiBold)
        val value = (if (plus) "+" else "") + yen(amount)
        BasicText(value, style = TextStyle(color = amountColor(colorAmount), fontSize = 16.sp, lineHeight = 20.sp,
            fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"), maxLines = 1,
            autoSize = TextAutoSize.StepBased(10.sp, 16.sp, 0.25.sp))
    }
}

@Composable
internal fun LedgerControl(
    state: JSONObject, ledger: String, homeStyle: Boolean = false, transactionStyle: Boolean = false,
    onChange: (String) -> Unit,
) {
    var selecting by rememberSaveable { mutableStateOf(false) }
    val ledgers = remember(state) { FinanceDomain.orderedLedgers(state) }
    val selectedLedger = remember(ledgers, ledger) { ledgers.firstOrNull { it.getString("id") == ledger } }
    val label = selectedLedger?.getString("name") ?: "すべて"
    if (homeStyle) {
        val palette = MaterialTheme.colorScheme
        Box(
            Modifier.heightIn(min = 48.dp).clickable(role = Role.Button) { selecting = true }
                .semantics { contentDescription = "家計グループ: $label" },
            contentAlignment = Alignment.Center,
        ) {
            Surface(Modifier.heightIn(min = 32.dp), shape = CircleShape, color = palette.surfaceVariant) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LedgerIcon(selectedLedger, Modifier.size(13.dp))
                    Text(label, Modifier.widthIn(max = 120.dp), fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    FinanceGlyph(Glyph.Down, palette.onSurfaceVariant, Modifier.size(10.dp))
                }
            }
        }
    } else Surface(modifier = Modifier.heightIn(min = 36.dp), shape = CircleShape, color = MaterialTheme.colorScheme.surfaceVariant,
        onClick = { selecting = true }) {
        Row(Modifier.padding(horizontal = if (transactionStyle) 14.dp else 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (transactionStyle) 7.dp else 6.dp)) {
            LedgerIcon(selectedLedger, Modifier.size(14.dp))
            Text(label, modifier = if (transactionStyle) Modifier.widthIn(max = 200.dp) else Modifier,
                fontSize = if (transactionStyle) 15.sp else 13.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            FinanceGlyph(Glyph.Down, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.size(if (transactionStyle) 11.dp else 12.dp))
        }
    }
    if (selecting) LedgerChoiceSheet(ledgers, ledger, onClose = { selecting = false }, allLabel = "すべて", onSelect = onChange)
}

@Composable
internal fun FinanceList(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable () -> Unit = {},
    homeStyle: Boolean = false,
    listModifier: Modifier = Modifier,
    itemSpacing: Dp = if (homeStyle) 0.dp else 10.dp,
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        FinanceToolbar(title, onBack, actions)
        LazyColumn(
            modifier = listModifier.fillMaxWidth().weight(1f),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp,
                top = if (homeStyle) 16.dp else 8.dp, bottom = if (homeStyle) 48.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(itemSpacing),
            content = content,
        )
    }
}

@Composable
internal fun FinanceToolbar(title: String, onBack: (() -> Unit)? = null, actions: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) ManeBackButton(onBack, outlined = false)
        Text(title, Modifier.weight(1f).padding(start = if (onBack == null) 4.dp else 6.dp).semantics { heading() },
            maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 20.sp, fontWeight = FontWeight.Medium)
        actions()
    }
}

@Composable
internal fun FinanceSection(title: String, action: String? = null, onAction: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 32.dp).padding(start = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(title, Modifier.semantics { heading() }, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        if (action != null && onAction != null) TextButton(onClick = onAction) { Text(action) }
    }
}

@Composable
internal fun FinanceCard(
    border: Boolean = false,
    fill: Color = MaterialTheme.colorScheme.surface,
    homeStyle: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier = Modifier.fillMaxWidth(), shape = FinanceCardShape, color = fill,
        border = if (border) BorderStroke(if (homeStyle) Dp.Hairline else 0.5.dp, MaterialTheme.colorScheme.outline) else null) {
        Column(content = content)
    }
}

@Composable
private fun EmptyFinanceRow(text: String) {
    Text(text, Modifier.fillMaxWidth().padding(14.dp), color = MaterialTheme.colorScheme.onSurface,
        fontSize = 14.sp, fontWeight = FontWeight.Medium)
}

@Composable
internal fun FinanceDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
}

@Composable
internal fun FinanceSegment(
    options: List<Pair<String, String>>, selected: String, prominent: Boolean = false,
    enabled: Boolean = true, onSelect: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val activeIndex = options.indexOfFirst { it.first == selected }
    val separatorWidth = with(LocalDensity.current) { 2.toDp() }
    Row(Modifier.fillMaxWidth().background(colors.surfaceVariant, CircleShape).padding(3.dp).selectableGroup()) {
        options.forEachIndexed { index, (value, label) ->
            val active = index == activeIndex
            val separator = index > 0 && index != activeIndex && index - 1 != activeIndex
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(separatorWidth).height(20.dp).background(
                    if (separator) colors.onSurfaceVariant.copy(alpha = 0.35f) else Color.Transparent,
                ))
                Surface(
                    modifier = Modifier.weight(1f).heightIn(min = 36.dp)
                        .selectable(selected = active, enabled = enabled, role = Role.RadioButton, onClick = { onSelect(value) })
                        .semantics { contentDescription = label },
                    shape = CircleShape,
                    shadowElevation = if (active && !dark) 2.dp else 0.dp,
                    color = when {
                        !active -> Color.Transparent
                        prominent -> colors.primary
                        dark -> Color.White.copy(alpha = 0.2f)
                        else -> colors.surface
                    },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(label, modifier = Modifier.clearAndSetSemantics {}, color = when {
                            !active -> colors.onSurfaceVariant
                            prominent -> colors.onPrimary
                            else -> colors.onSurface
                        }, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium, fontSize = 14.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FinanceChoices(
    title: String, choices: List<Pair<String, String>>, selected: String,
    onClose: () -> Unit,
    leading: (@Composable (String) -> Unit)? = null,
    onSelect: (String) -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onClose, containerColor = MaterialTheme.colorScheme.surface) {
        Text(title, Modifier.padding(horizontal = 20.dp, vertical = 8.dp).semantics { heading() },
            fontSize = 18.sp, fontWeight = FontWeight.Bold)
        LazyColumn(Modifier.heightIn(max = 460.dp).padding(horizontal = 12.dp)) {
            items(choices, key = { it.first }) { (value, label) ->
                Row(
                    Modifier.fillMaxWidth().background(
                        if (selected == value) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent,
                        RoundedCornerShape(12.dp),
                    ).clickable { onSelect(value); onClose() }.padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (leading != null) {
                        leading(value)
                        Spacer(Modifier.width(10.dp))
                    }
                    Text(label, Modifier.weight(1f), fontWeight = if (selected == value) FontWeight.Bold else FontWeight.Normal)
                    if (selected == value) FinanceGlyph(Glyph.Check, MaterialTheme.colorScheme.primary, Modifier.size(18.dp))
                }
            }
        }
        Spacer(Modifier.size(14.dp))
    }
}

@Composable
internal fun FinanceConfirm(title: String, detail: String, onCancel: () -> Unit, onConfirm: () -> Unit, busy: Boolean = false) {
    AlertDialog(onDismissRequest = onCancel, title = { Text(title) }, text = { Text(detail) },
        dismissButton = { TextButton(onClick = onCancel, enabled = !busy) { Text("キャンセル") } },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !busy) {
                if (busy) Text("削除中…") else Text("削除", color = MaterialTheme.colorScheme.error)
            }
        })
}

@Composable
internal fun amountColor(value: Double): Color {
    val palette = MaterialTheme.colorScheme
    return when {
        value < 0 -> palette.error
        palette.surface.red < 0.5f -> Color(0xFF78B9FF)
        else -> Color(0xFF0759AF)
    }
}

private fun Color.over(background: Color): Color = Color(
    red * alpha + background.red * (1 - alpha),
    green * alpha + background.green * (1 - alpha),
    blue * alpha + background.blue * (1 - alpha),
)

internal enum class Glyph(val drawable: Int? = null) {
    Left, Right, Down, Check, Delete, Settings,
    Search(R.drawable.guide_search), Calendar(R.drawable.guide_calendar_month),
    List(R.drawable.transaction_view_list), Scanner(R.drawable.transaction_document_scanner), Receipt,
    Wallet, Bank, Card, Visibility, VisibilityOff,
    Food(R.drawable.finance_category_restaurant), Payments(R.drawable.finance_category_payments),
    Money, Transfer, Group, Plan, Text, Yen, Attachment,
}

@Composable
internal fun FinanceBadge(glyph: Glyph) {
    Box(Modifier.size(38.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), CircleShape),
        contentAlignment = Alignment.Center) {
        FinanceGlyph(glyph, MaterialTheme.colorScheme.primary, Modifier.size(18.dp))
    }
}

@Composable
internal fun FinanceIconAction(
    label: String, glyph: Glyph, onClick: () -> Unit, outlined: Boolean = true, selected: Boolean = false,
) {
    IconButton(onClick = onClick, modifier = Modifier.size(44.dp).semantics { contentDescription = label }) {
        val palette = MaterialTheme.colorScheme
        Surface(
            shape = if (outlined) CircleShape else RoundedCornerShape(12.dp),
            color = if (outlined || selected) palette.surfaceVariant else Color.Transparent,
            border = if (outlined) BorderStroke(0.5.dp, palette.outline) else null,
            modifier = Modifier.size(if (outlined) 39.dp else 44.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                FinanceGlyph(glyph, if (outlined || selected) palette.primary else palette.onSurface, Modifier.size(20.dp))
            }
        }
    }
}

@Composable
internal fun FinanceGlyph(glyph: Glyph, tint: Color, modifier: Modifier = Modifier) {
    val drawable = glyph.drawable
    if (drawable != null) {
        Icon(painterResource(drawable), contentDescription = null, modifier = modifier, tint = tint)
        return
    }
    Canvas(modifier) {
        val unit = size.minDimension / 24
        fun point(x: Float, y: Float) = Offset(x * unit, y * unit)
        fun line(x: Int, y: Int, x2: Int, y2: Int) = drawLine(tint, point(x.toFloat(), y.toFloat()),
            point(x2.toFloat(), y2.toFloat()), strokeWidth = 1.8f * unit, cap = StrokeCap.Round)
        fun rect(x: Int, y: Int, w: Int, h: Int, radius: Float = 2f) =
            drawRoundRect(tint, point(x.toFloat(), y.toFloat()), Size(w * unit, h * unit), CornerRadius(radius * unit), style = Stroke(1.7f * unit))
        when (glyph) {
            Glyph.Left -> { line(14, 5, 7, 12); line(7, 12, 14, 19) }
            Glyph.Right -> { line(9, 5, 16, 12); line(16, 12, 9, 19) }
            Glyph.Down -> { line(5, 9, 12, 16); line(12, 16, 19, 9) }
            Glyph.Check -> { line(4, 12, 9, 17); line(9, 17, 20, 6) }
            Glyph.Delete -> { line(4, 6, 20, 6); line(9, 3, 15, 3); rect(6, 6, 12, 15); line(10, 9, 10, 17); line(14, 9, 14, 17) }
            Glyph.Settings -> {
                drawCircle(tint, 7.0f * unit, point(12f, 12f), style = Stroke(2f * unit))
                drawCircle(tint, 2.6f * unit, point(12f, 12f), style = Stroke(1.6f * unit))
                for (index in 0..7) {
                    val angle = PI * index / 4
                    val dx = cos(angle).toFloat()
                    val dy = sin(angle).toFloat()
                    drawLine(tint, point(12 + 7 * dx, 12 + 7 * dy), point(12 + 10 * dx, 12 + 10 * dy), 2.5f * unit, StrokeCap.Round)
                }
            }
            Glyph.Search, Glyph.Calendar, Glyph.List, Glyph.Scanner, Glyph.Food, Glyph.Payments -> Unit
            Glyph.Receipt, Glyph.Plan, Glyph.Text -> {
                if (glyph != Glyph.Text) rect(5, 3, 14, 18, 1f)
                line(8, 8, 16, 8); line(8, 12, 16, 12); line(8, 16, 14, 16)
            }
            Glyph.Bank -> {
                line(3, 8, 12, 3); line(12, 3, 21, 8); line(3, 8, 21, 8)
                for (x in listOf(7, 12, 17)) line(x, 11, x, 17)
                line(3, 20, 21, 20)
            }
            Glyph.Wallet, Glyph.Card -> {
                rect(3, 6, 18, 13)
                if (glyph == Glyph.Wallet) rect(14, 10, 7, 5) else line(4, 10, 20, 10)
            }
            Glyph.Visibility, Glyph.VisibilityOff -> {
                drawOval(tint, point(2f, 6f), Size(20 * unit, 12 * unit), style = Stroke(1.6f * unit))
                drawCircle(tint, 2.6f * unit, point(12f, 12f), style = Stroke(1.6f * unit))
                if (glyph == Glyph.VisibilityOff) line(3, 3, 21, 21)
            }
            Glyph.Money -> {
                rect(6, 5, 15, 11, 1f)
                drawCircle(tint, 2.5f * unit, point(13.5f, 10.5f))
                line(3, 9, 3, 19); line(3, 19, 18, 19)
            }
            Glyph.Transfer -> { line(3, 8, 21, 8); line(17, 4, 21, 8); line(21, 16, 3, 16); line(3, 16, 7, 20) }
            Glyph.Group -> { rect(4, 4, 7, 7, 1f); rect(13, 4, 7, 7, 1f); rect(4, 13, 7, 7, 1f); rect(13, 13, 7, 7, 1f) }
            Glyph.Attachment -> {
                drawArc(tint, 180f, 180f, false, point(7f, 2f), Size(10 * unit, 10 * unit), style = Stroke(1.8f * unit))
                drawArc(tint, 0f, 180f, false, point(7f, 12f), Size(10 * unit, 10 * unit), style = Stroke(1.8f * unit))
                line(7, 7, 7, 17); line(17, 7, 17, 17); line(12, 7, 12, 17)
            }
            Glyph.Yen -> { line(6, 4, 12, 11); line(18, 4, 12, 11); line(6, 11, 18, 11); line(6, 15, 18, 15); line(12, 11, 12, 21) }
        }
    }
}

@Composable
private fun HomeHeaderAction(label: String, settings: Boolean, onClick: () -> Unit) {
    val palette = MaterialTheme.colorScheme
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp).semantics { contentDescription = label }) {
        Surface(
            modifier = Modifier.size(44.dp), shape = CircleShape,
            color = palette.surfaceVariant, border = BorderStroke(1.dp, palette.outline),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(21.dp)) {
                    val unit = size.minDimension / 24
                    val stroke = Stroke(2.15f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    fun point(x: Float, y: Float) = Offset(x * unit, y * unit)
                    if (settings) {
                        val gear = Path()
                        for (i in 0 until 32) {
                            val angle = 2 * PI * i / 32 - PI / 16
                            val radius = if (i % 4 in 1..2) 10.3f else 7.8f
                            val p = point(12f + radius * cos(angle).toFloat(), 12f + radius * sin(angle).toFloat())
                            if (i == 0) gear.moveTo(p.x, p.y) else gear.lineTo(p.x, p.y)
                        }
                        gear.close()
                        drawPath(gear, palette.primary, style = stroke)
                        drawCircle(palette.primary, radius = 3.2f * unit, center = point(12f, 12f), style = stroke)
                    } else {
                        val clip = Path().apply {
                            moveTo(8f * unit, 4f * unit)
                            lineTo(8f * unit, 7f * unit)
                            lineTo(16f * unit, 7f * unit)
                            lineTo(16f * unit, 4f * unit)
                        }
                        drawRoundRect(palette.primary, topLeft = point(4f, 4f), size = Size(16 * unit, 17 * unit), style = stroke)
                        drawPath(clip, palette.primary, style = stroke)
                        drawLine(palette.primary, point(8f, 12f), point(16f, 12f), stroke.width, StrokeCap.Round)
                        drawLine(palette.primary, point(8f, 16f), point(14f, 16f), stroke.width, StrokeCap.Round)
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeSectionTitle(
    title: String, action: String? = null, compact: Boolean = false, onAction: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title, Modifier.weight(1f).semantics { heading() },
            fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold,
        )
        if (action != null && onAction != null) {
            Box(
                Modifier.heightIn(min = if (compact) 30.dp else 48.dp).widthIn(min = 48.dp).clickable(role = Role.Button, onClick = onAction),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Text(action, color = MaterialTheme.colorScheme.primary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun HomeMonthActions(month: YearMonth, onChange: (YearMonth) -> Unit, actionSize: Dp, open: () -> Unit) {
    val palette = MaterialTheme.colorScheme
    val largeText = LocalDensity.current.fontScale >= 1.3f
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val centerWidth = (maxWidth - actionSize * 2).coerceIn(0.dp, if (largeText) 218.dp else 150.dp)
        Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = { onChange(month.minusMonths(1)) },
                modifier = Modifier.size(actionSize).semantics { contentDescription = "前月" },
            ) {
                FinanceGlyph(Glyph.Left, palette.primary, Modifier.size(15.dp))
            }
            val title = monthLabel(month)
            Row(
                Modifier.width(centerWidth).heightIn(min = actionSize)
                    .clickable(role = Role.Button, onClick = open).padding(horizontal = 5.dp)
                    .semantics { contentDescription = "年月を選ぶ $title" },
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title, Modifier.clearAndSetSemantics {}, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = if (largeText) 2 else 1,
                    overflow = TextOverflow.Ellipsis, style = TextStyle(fontFeatureSettings = "tnum"))
                FinanceGlyph(Glyph.Down, palette.primary, Modifier.size(11.dp))
            }
            IconButton(
                onClick = { onChange(month.plusMonths(1)) },
                modifier = Modifier.size(actionSize).semantics { contentDescription = "翌月" },
            ) {
                FinanceGlyph(Glyph.Right, palette.primary, Modifier.size(15.dp))
            }
        }
    }
}
