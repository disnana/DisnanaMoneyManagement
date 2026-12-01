package com.disnana.manechan.nativeapp.flows

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.disnana.manechan.nativeapp.data.FinanceDomain
import org.json.JSONArray
import org.json.JSONObject
import java.math.RoundingMode
import java.text.NumberFormat
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal val FinanceCardShape = RoundedCornerShape(20.dp)
private val japanese = Locale.JAPAN
private val dayLabel = DateTimeFormatter.ofPattern("M月d日（E）", japanese)
internal val transactionTypes = listOf("income" to "収入", "expense" to "支出", "transfer" to "振替")
internal val accountTypes = listOf(
    "bank" to "銀行口座", "cash" to "現金・財布", "emoney" to "電子マネー・QR",
    "investment" to "証券・貯蓄口座", "psp" to "決済サービス (Stripe等)",
    "foreign_bank" to "外貨・海外受取口座", "credit" to "クレジットカード",
    "debit" to "デビットカード",
)

internal fun JSONObject.field(name: String): String = if (isNull(name)) "" else optString(name)
internal fun JSONObject.amount(name: String = "amount"): Double = optDouble(name, 0.0).takeIf { it.isFinite() } ?: 0.0
internal fun accountTypeName(type: String): String = accountTypes.toMap()[type] ?: "口座"
internal fun yen(value: Number): String {
    val amount = value.toDouble()
    val formatted = NumberFormat.getIntegerInstance(japanese).apply {
        roundingMode = RoundingMode.HALF_UP
    }.format(kotlin.math.abs(amount))
    return if (amount < 0) "-¥$formatted" else "¥$formatted"
}
internal fun monthLabel(month: YearMonth) = "${month.year}年${month.monthValue}月"
private fun dateOf(row: JSONObject) = runCatching { LocalDate.parse(row.field("date")) }.getOrNull()
private fun onMonth(row: JSONObject, month: YearMonth) = row.field("date").startsWith("$month-")
private fun paymentCard(row: JSONObject) = row.field("type") in listOf("credit", "debit")
private fun accountId(row: JSONObject) = row.field("id")
private fun visibleAccounts(state: JSONObject, accounts: List<JSONObject>, ledger: String): List<JSONObject> {
    if (ledger.isBlank()) return accounts
    val ledgers = FinanceDomain.ledgers(state)
    return accounts.filter { FinanceDomain.accountLedger(it, ledgers).field("id") == ledger }
}

private fun visibleTransactions(state: JSONObject, transactions: List<JSONObject>, ledger: String): List<JSONObject> {
    if (ledger.isBlank()) return transactions
    val ledgers = FinanceDomain.ledgers(state)
    val accounts = FinanceDomain.rows(state, "accounts").associateBy { it.field("id") }
    return transactions.filter { FinanceDomain.transactionLedger(it, accounts, ledgers).field("id") == ledger }
}

private fun currentBalances(state: JSONObject, today: LocalDate): Map<String, Double> {
    val transactions = FinanceDomain.rows(state, "transactions")
    val until = today.toString()
    if (transactions.none { it.field("date") > until }) return FinanceDomain.balances(state)
    return FinanceDomain.balances(JSONObject()
        .put("accounts", state.optJSONArray("accounts"))
        .put("transactions", JSONArray(transactions.filter { it.field("date") <= until })))
}

private data class CashFlow(val income: Double, val expense: Double) {
    val net: Double get() = income - expense
}

private fun cashFlow(rows: List<JSONObject>): CashFlow {
    var income = 0.0
    var expense = 0.0
    for (row in rows) {
        when (row.field("type")) {
            "income" -> if (row.field("reimbursementOf").isBlank()) income += row.amount()
            "expense" -> if (row.optJSONObject("advance") == null) expense += row.amount()
            "transfer" -> {
                val fees = row.amount("transferFee") + row.amount("platformTransferFee") + row.amount("fxConversionFee")
                if (fees > 0) expense += fees
            }
        }
    }
    return CashFlow(income, expense)
}

@Composable
fun HomeScreen(
    state: JSONObject,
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
) {
    val palette = MaterialTheme.colorScheme
    val accounts = remember(state) { FinanceDomain.rows(state, "accounts") }
    val transactions = remember(state) { FinanceDomain.rows(state, "transactions") }
    val today = LocalDate.now()
    val balances = remember(state, today) { currentBalances(state, today) }
    val ledger = activeLedgerId.orEmpty()
    var revealAll by rememberSaveable(month) { mutableStateOf(false) }
    var hidden by rememberSaveable { mutableStateOf(false) }
    val shownAccounts = remember(state, ledger) { visibleAccounts(state, accounts, ledger) }
    val monthTransactions = remember(state, ledger, month) {
        visibleTransactions(state, transactions, ledger).filter { onMonth(it, month) }
    }
    val ordinaryAccounts = shownAccounts.filter {
        it.field("type") != "credit" && (it.field("type") != "debit" ||
            it.field("linkedBankAccountId").isBlank() || (balances[accountId(it)] ?: 0.0) != 0.0)
    }
    val cards = shownAccounts.filter { it.field("type") == "credit" }
    val activities = remember(transactions) { groupCardActivity(transactions) }
    val statements = remember(state, month, ledger, today) {
        cards.associate { card ->
            val id = accountId(card)
            id to cardStatement(card, activities[id].orEmpty(), balances[id] ?: 0.0, month)
        }
    }
    val total = shownAccounts.sumOf { balances[accountId(it)] ?: 0.0 }
    val recent = monthTransactions.sortedByDescending { it.field("date") }.take(6)

    FinanceList("ホーム", actions = {
        if (onPlanning != null) FinanceIconAction("予算・計画", Glyph.Plan, onPlanning)
        FinanceIconAction("設定", Glyph.Settings, onSettings)
    }) {
        item {
            FinanceCard(border = true, fill = palette.primary.copy(alpha = 0.04f).over(palette.surface)) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 18.dp, end = 12.dp, top = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Text("現在の総資産", Modifier.semantics { heading() }, fontWeight = FontWeight.Bold)
                        FinanceIconAction(
                            if (hidden) "総資産を表示" else "総資産を隠す", Glyph.Visibility, { hidden = !hidden },
                            outlined = false,
                        )
                    }
                    LedgerControl(state, ledger) { onActiveLedgerChange(it.takeIf(String::isNotBlank)) }
                }
                Text(
                    if (hidden) "¥・・・・・・" else yen(total),
                    Modifier.padding(start = 18.dp, end = 18.dp, bottom = 16.dp),
                    color = if (hidden) palette.onSurface else amountColor(total),
                    fontSize = 36.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        item { FinanceSection("月の収支") }
        item { CashFlowCard(month, monthTransactions, onMonthChange) }
        item { FinanceSection("口座別残高", "口座を見る", onAccounts) }
        item {
            FinanceCard(border = true) {
                val visible = if (revealAll) ordinaryAccounts else ordinaryAccounts.take(4)
                if (visible.isEmpty()) EmptyFinanceRow("この家計グループに表示する口座がありません")
                visible.forEachIndexed { index, account ->
                    if (index > 0) FinanceDivider()
                    FinanceAccountRow(account, balances[accountId(account)] ?: 0.0) { onOpenAccount(accountId(account)) }
                }
                if (ordinaryAccounts.size > 4) {
                    FinanceDivider()
                    TextButton(onClick = { revealAll = !revealAll }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (revealAll) "口座を折りたたむ" else "残りの${ordinaryAccounts.size - 4}件を表示")
                    }
                }
            }
        }
        if (cards.isNotEmpty()) {
            item { FinanceSection("カードの支払い") }
            item {
                FinanceCard(border = true) {
                    cards.forEachIndexed { index, account ->
                        if (index > 0) FinanceDivider()
                        val statement = statements.getValue(accountId(account))
                        val warning = paymentWarning(account, month, statement.remaining, today) ?:
                            paymentWarning(account, month.plusMonths(1), statement.nextRemaining, today)
                        FinanceAccountRow(account, -statement.remaining, "${monthLabel(month)}分の残額", warning) {
                            onOpenAccount(accountId(account))
                        }
                    }
                }
            }
        }
        item { FinanceSection("最近の取引", "すべて見る", onTransactions) }
        item {
            FinanceCard {
                if (recent.isEmpty()) EmptyFinanceRow("この月の取引はまだありません")
                recent.forEach { tx -> FinanceTransactionRow(state, tx, true, false) { onEdit(tx.field("id")) } }
            }
        }
    }
}

@Composable
fun TransactionsScreen(
    state: JSONObject,
    month: YearMonth,
    onMonthChange: (YearMonth) -> Unit,
    onEdit: (String) -> Unit,
    onReceipt: (() -> Unit)? = null,
    onSearch: (() -> Unit)? = null,
    activeLedgerId: String? = null,
    onActiveLedgerChange: (String?) -> Unit = {},
) {
    val ledger = activeLedgerId.orEmpty()
    var filter by rememberSaveable { mutableStateOf("all") }
    var calendar by rememberSaveable { mutableStateOf(false) }
    var day by rememberSaveable(month) { mutableStateOf("") }
    val monthRows = remember(state, month, ledger) {
        visibleTransactions(state, FinanceDomain.rows(state, "transactions"), ledger).filter { onMonth(it, month) }
    }
    val shown = if (calendar) monthRows.filter { it.field("date") == day } else
        monthRows.filter { filter == "all" || it.field("type") == filter }
    val days = shown.groupBy { it.field("date") }.toSortedMap(compareByDescending<String> { it })

    FinanceList("取引", actions = {
        if (onReceipt != null) FinanceIconAction("レシートを読み取る", Glyph.Receipt, onReceipt, outlined = false)
        if (onSearch != null) FinanceIconAction("取引を検索", Glyph.Search, onSearch, outlined = false)
        FinanceIconAction("一覧表示", Glyph.List, { calendar = false }, outlined = false, selected = !calendar)
        FinanceIconAction("カレンダー表示", Glyph.Calendar, { calendar = true }, outlined = false, selected = calendar)
    }) {
        item { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { LedgerControl(state, ledger) { onActiveLedgerChange(it.takeIf(String::isNotBlank)) } } }
        if (!calendar) item {
            FinanceSegment(listOf("all" to "すべて", "expense" to "支出", "income" to "収入", "transfer" to "振替"), filter) {
                filter = it
            }
        }
        item { CashFlowCard(month, monthRows, onMonthChange, showNetSign = false) }
        if (calendar) item {
            FinanceMonthCalendar(month, monthRows, day) { day = if (day == it) "" else it }
        }
        if (days.isEmpty()) item {
            FinanceCard { EmptyFinanceRow(if (calendar && day.isEmpty()) "日付を選択" else "${monthLabel(month)}の該当する取引はありません") }
        }
        items(days.entries.toList(), key = { it.key }) { (date, rows) ->
            val parsed = dateOf(rows.first())
            val net = cashFlow(rows).net
            FinanceCard(border = true) {
                Row(
                    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(parsed?.format(dayLabel) ?: date, fontWeight = FontWeight.Bold)
                    Text("日計 ${yen(net)}", color = amountColor(net), fontSize = 13.sp)
                }
                rows.forEachIndexed { index, tx ->
                    if (index > 0) FinanceDivider()
                    FinanceTransactionRow(state, tx, false, true) { onEdit(tx.field("id")) }
                }
            }
        }
    }
}

@Composable
fun AccountsScreen(
    state: JSONObject,
    month: YearMonth,
    onEdit: (String?) -> Unit,
    onSettings: () -> Unit,
    onAddCard: (() -> Unit)? = null,
    activeLedgerId: String? = null,
    onActiveLedgerChange: (String?) -> Unit = {},
) {
    val ledger = activeLedgerId.orEmpty()
    val accounts = remember(state, ledger) { visibleAccounts(state, FinanceDomain.rows(state, "accounts"), ledger) }
    val today = LocalDate.now()
    val balances = remember(state, today) { currentBalances(state, today) }
    val cashAccounts = accounts.filterNot(::paymentCard)
    val cards = accounts.filter(::paymentCard)
    val statements = remember(state, month, ledger, today) {
        val activities = groupCardActivity(FinanceDomain.rows(state, "transactions"))
        cards.filter { it.field("type") == "credit" }.associate { card ->
            val id = accountId(card)
            id to cardStatement(card, activities[id].orEmpty(), balances[id] ?: 0.0, month)
        }
    }
    val total = cashAccounts.sumOf { balances[accountId(it)] ?: 0.0 }
    FinanceList("口座", actions = { FinanceIconAction("設定", Glyph.Settings, onSettings) }) {
        item { LedgerControl(state, ledger) { onActiveLedgerChange(it.takeIf(String::isNotBlank)) } }
        item {
            FinanceCard(fill = MaterialTheme.colorScheme.surfaceVariant, border = true) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("口座残高の合計", fontWeight = FontWeight.Bold)
                    Text(yen(total), color = amountColor(total), fontWeight = FontWeight.ExtraBold, fontSize = 22.sp)
                }
            }
        }
        item { FinanceSection("口座", "口座を追加") { onEdit(null) } }
        item { FinanceAccountList(cashAccounts, balances, "この家計グループに口座がありません", onEdit) }
        item { FinanceSection("カード", if (onAddCard == null) null else "カードを追加", onAddCard) }
        item {
            FinanceCard(border = true) {
                if (cards.isEmpty()) EmptyFinanceRow("この家計グループにカードがありません")
                cards.forEachIndexed { index, account ->
                    if (index > 0) FinanceDivider()
                    val balance = balances[accountId(account)] ?: 0.0
                    if (account.field("type") == "credit") {
                        val statement = statements.getValue(accountId(account))
                        FinanceAccountRow(account, -statement.remaining, "${monthLabel(month)}分の残額") {
                            onEdit(accountId(account))
                        }
                    } else FinanceAccountRow(account, balance) { onEdit(accountId(account)) }
                }
            }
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
    onMonthChange: ((YearMonth) -> Unit)? = null,
    onEditBilling: ((String, YearMonth) -> Unit)? = null,
    onRecordPayment: ((String, YearMonth) -> Unit)? = null,
    onRecordExpense: ((String) -> Unit)? = null,
) {
    val accounts = remember(state) { FinanceDomain.rows(state, "accounts") }
    val account = accounts.find { it.field("id") == accountId }
    if (account == null) {
        FinanceList("口座", onBack) { item { EmptyFinanceRow("口座が見つかりません") } }
        return
    }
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
    val ledger = FinanceDomain.accountLedger(account, FinanceDomain.ledgers(state))
    val statement = remember(account, accountRows, month, balance) {
        if (account.field("type") == "credit") cardStatement(account, accountRows, balance, month) else null
    }
    FinanceList(account.field("name"), onBack) {
        if (statement != null) {
            item {
                CreditStatementCard(
                    account, statement, today, onMonthChange,
                    onEditBilling?.let { edit -> { edit(accountId, month) } },
                    onRecordPayment?.let { record -> { record(accountId, month) } },
                )
            }
            item { CreditUsageCard(statement) }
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
                            FinanceBadge(if (debit) Glyph.Card else if (account.field("type") == "bank") Glyph.Bank else Glyph.Wallet)
                            Column {
                                Text(if (debit) "選択月の利用額" else "現在の残高", fontWeight = FontWeight.Bold)
                                Text(accountTypeName(account.field("type")), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                            }
                        }
                        Text(yen(numbers), color = amountColor(if (debit) -numbers else numbers),
                            fontWeight = FontWeight.ExtraBold, fontSize = 34.sp)
                    }
                }
            }
            item { FinanceCard(border = true) { FinanceMonthHeader(month, onMonthChange) } }
        }
        item {
            FinanceSection(if (card) "カード情報" else "口座情報", "設定") { onEditAccount(accountId) }
        }
        item {
            FinanceCard(border = true) {
                AccountInformationRow("家計グループ", ledger.field("name"), Glyph.Group)
                if (card) {
                    FinanceDivider()
                    AccountInformationRow("引落口座", bank?.field("name") ?: "未設定", Glyph.Bank)
                    if (onRecordExpense != null) {
                        FinanceDivider()
                        AccountInformationRow("このカードで支出を記録", "", Glyph.Receipt) { onRecordExpense(accountId) }
                    }
                }
            }
        }
        item { FinanceSection("取引履歴") }
        if (days.isEmpty()) item { FinanceCard { EmptyFinanceRow("この月の取引はありません") } }
        items(days.entries.toList(), key = { it.key }) { (date, rows) ->
            FinanceCard(border = true) {
                val net = cashFlow(rows).net
                Row(
                    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(dateOf(rows.first())?.format(dayLabel) ?: date, fontWeight = FontWeight.Bold)
                    Text("日計 ${yen(net)}", color = amountColor(net), fontSize = 13.sp)
                }
                rows.forEachIndexed { index, tx ->
                    if (index != 0) FinanceDivider()
                    FinanceTransactionRow(state, tx, false, true) { onEditTransaction(tx.field("id")) }
                }
            }
        }
    }
}

@Composable
private fun AccountInformationRow(label: String, value: String, glyph: Glyph, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick))
            .heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        FinanceBadge(glyph)
        Text(label, Modifier.weight(1f), fontWeight = FontWeight.Medium)
        if (value.isNotBlank()) Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (onClick != null) FinanceGlyph(Glyph.Right, MaterialTheme.colorScheme.primary, Modifier.size(13.dp))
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
    FinanceCard(border = true) {
        FinanceMonthHeader(statement.month, onMonthChange)
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("支払残額", Modifier.semantics { heading() }, fontWeight = FontWeight.Bold)
                Text(
                    if (paid) "支払い済み" else if (statement.confirmed) "確定" else "見込み",
                    Modifier.background(if (paid) palette.primary.copy(alpha = .1f) else palette.surfaceVariant,
                        RoundedCornerShape(8.dp)).padding(horizontal = 9.dp, vertical = 4.dp),
                    color = if (paid) palette.primary else palette.onSurfaceVariant,
                    fontSize = 12.sp, fontWeight = FontWeight.Bold,
                )
            }
            Text(yen(statement.remaining), color = amountColor(-statement.remaining),
                fontWeight = FontWeight.ExtraBold, fontSize = 36.sp)
            Text("${cardDayLabel(account.optInt("paymentDay", 27).coerceIn(1, 31))}払い · ${cardCycleLabel(account, statement.month)}",
                color = palette.onSurfaceVariant, fontSize = 13.sp)
            paymentWarning(account, statement.month, statement.remaining, today)?.let {
                Text(it, color = palette.error, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
            if (statement.settled > 0) Text("請求額 ${yen(statement.gross)} · 支払い記帳済み ${yen(statement.settled)}",
                color = palette.onSurfaceVariant, fontSize = 13.sp)
            if ((onRecord != null && statement.remaining > 0) || onEdit != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (onRecord != null && statement.remaining > 0) Button(
                        onClick = onRecord, modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                        shape = RoundedCornerShape(10.dp),
                    ) { Text("支払いを記録") }
                    if (onEdit != null) TextButton(onClick = onEdit) {
                        Text(if (statement.confirmed) "確定額を編集" else "確定額を入力")
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().background(palette.surfaceVariant)
                .then(if (onMonthChange == null) Modifier else Modifier.clickable { onMonthChange(nextMonth) })
                .heightIn(min = 60.dp).padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            FinanceBadge(Glyph.Calendar)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("翌月の支払残額", fontWeight = FontWeight.Bold)
                Text("${monthLabel(nextMonth)} · ${if (statement.nextConfirmed) "確定" else "見込み"}",
                    color = palette.onSurfaceVariant, fontSize = 12.sp)
                paymentWarning(account, nextMonth, statement.nextRemaining, today)?.let {
                    Text(it, color = palette.error, fontSize = 12.sp)
                }
            }
            Text(yen(statement.nextRemaining), fontWeight = FontWeight.Bold)
            if (onMonthChange != null) FinanceGlyph(Glyph.Right, palette.primary, Modifier.size(13.dp))
        }
    }
}

@Composable
private fun CreditUsageCard(statement: CardStatement) {
    val palette = MaterialTheme.colorScheme
    FinanceCard(border = true) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("カードの利用状況", Modifier.semantics { heading() }, fontWeight = FontWeight.Bold)
            if (statement.limit > 0) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("現在の利用可能額", color = palette.onSurfaceVariant, fontSize = 13.sp)
                    Text(yen((statement.limit - statement.unpaid).coerceAtLeast(0.0)),
                        color = amountColor(0.0), fontWeight = FontWeight.Bold)
                }
                LinearProgressIndicator(
                    progress = { (statement.unpaid / statement.limit).toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "利用枠の使用率" },
                )
                Text("利用枠 ${yen(statement.limit)}", color = palette.onSurfaceVariant, fontSize = 12.sp)
                FinanceDivider()
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("現在の未払い残高", color = palette.onSurfaceVariant, fontSize = 12.sp)
                    Text(yen(statement.unpaid), color = amountColor(-statement.unpaid), fontWeight = FontWeight.Bold, fontSize = 17.sp)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("${statement.month.monthValue}月のカード利用額", color = palette.onSurfaceVariant, fontSize = 12.sp)
                    Text(yen(statement.usage), fontWeight = FontWeight.Bold, fontSize = 17.sp)
                }
            }
        }
    }
}

@Composable
private fun FinanceAccountList(
    accounts: List<JSONObject>,
    balances: Map<String, Double>,
    empty: String,
    onEdit: (String) -> Unit,
) = FinanceCard(border = true) {
    if (accounts.isEmpty()) EmptyFinanceRow(empty)
    accounts.forEachIndexed { index, account ->
        if (index > 0) FinanceDivider()
        FinanceAccountRow(account, balances[accountId(account)] ?: 0.0) { onEdit(accountId(account)) }
    }
}

private fun effectiveExpense(row: JSONObject) = (row.amount() - row.amount("pointUsed")).coerceAtLeast(0.0)
private fun closingDay(card: JSONObject) = card.optInt("closingDay", 31).coerceIn(1, 31)
private fun paymentOffset(card: JSONObject) = card.optLong("paymentMonthOffset", 1L).coerceIn(1L, 2L)

internal fun cardDayLabel(day: Int) = if (day == 31) "末日" else "${day}日"

internal fun cardBillingMonth(account: JSONObject, date: LocalDate): YearMonth =
    YearMonth.from(date).plusMonths(paymentOffset(account) + if (date.dayOfMonth > closingDay(account)) 1 else 0)

private fun cardCycleLabel(card: JSONObject, bill: YearMonth): String {
    val close = bill.minusMonths(paymentOffset(card))
    val previous = close.minusMonths(1)
    val start = previous.atDay(closingDay(card).coerceAtMost(previous.lengthOfMonth())).plusDays(1)
    return "${start.monthValue}/${start.dayOfMonth} 〜 ${close.monthValue}/${closingDay(card).coerceAtMost(close.lengthOfMonth())} 利用分"
}

private fun paymentWarning(card: JSONObject, month: YearMonth, remaining: Double, today: LocalDate): String? {
    if (remaining <= 0) return null
    val limit = card.optInt("paymentWarningDays", 0)
    if (limit <= 0) return null
    val due = month.atDay(card.optInt("paymentDay", 27).coerceIn(1, month.lengthOfMonth()))
    val days = ChronoUnit.DAYS.between(today, due)
    return if (days !in 0L..limit.toLong()) null else if (days == 0L) "今日が支払日" else "支払日まであと${days}日"
}

internal fun confirmedCardCharge(card: JSONObject, month: YearMonth): Double? =
    (card.optJSONObject("confirmedBillings")?.opt(month.toString()) as? Number)?.toDouble()
        ?.takeIf { it.isFinite() && it in 0.0..9_007_199_254_740_991.0 && it % 1 == 0.0 }

private fun groupCardActivity(rows: List<JSONObject>): Map<String, List<JSONObject>> {
    val byCard = mutableMapOf<String, MutableList<JSONObject>>()
    for (tx in rows) {
        val id = when (tx.field("type")) {
            "expense" -> tx.field("accountId")
            "transfer" -> tx.field("toAccountId")
            else -> ""
        }
        if (id.isNotBlank()) byCard.getOrPut(id) { mutableListOf() }.add(tx)
    }
    return byCard
}

private data class CardActivity(
    val charges: Map<YearMonth, Double>,
    val usage: Map<YearMonth, Double>,
    val assignedPayments: Map<YearMonth, Double>,
    val unassignedPayments: Map<YearMonth, Double>,
) {
    fun settled(month: YearMonth): Double = assignedPayments.getOrDefault(month, 0.0) +
        unassignedPayments.getOrDefault(month, 0.0)
}

private fun parseMonth(value: String): YearMonth? =
    if (value.length == 7) runCatching { YearMonth.parse(value) }.getOrNull() else null

private fun collectCardActivity(card: JSONObject, rows: List<JSONObject>): CardActivity {
    val charges = mutableMapOf<YearMonth, Double>()
    val usage = mutableMapOf<YearMonth, Double>()
    val assignedPayments = mutableMapOf<YearMonth, Double>()
    val unassignedPayments = mutableMapOf<YearMonth, Double>()
    val id = card.field("id")
    for (row in rows) {
        val date = dateOf(row) ?: continue
        val month = YearMonth.from(date)
        if (row.field("type") == "expense" && row.field("accountId") == id) {
            val amount = effectiveExpense(row)
            usage.merge(month, amount, Double::plus)
            charges.merge(cardBillingMonth(card, date), amount, Double::plus)
        } else if (row.field("type") == "transfer" && row.field("toAccountId") == id) {
            val target = row.field("targetBillingMonth")
            if (target.isBlank()) unassignedPayments.merge(month, row.amount(), Double::plus)
            else parseMonth(target)?.let { assignedPayments.merge(it, row.amount(), Double::plus) }
        }
    }
    return CardActivity(charges, usage, assignedPayments, unassignedPayments)
}

internal data class CardStatement(
    val month: YearMonth,
    val gross: Double,
    val settled: Double,
    val remaining: Double,
    val confirmed: Boolean,
    val nextRemaining: Double,
    val nextConfirmed: Boolean,
    val usage: Double,
    val unpaid: Double,
    val limit: Double,
)

internal fun cardStatement(card: JSONObject, rows: List<JSONObject>, balance: Double, month: YearMonth): CardStatement {
    val activity = collectCardActivity(card, rows)
    val next = month.plusMonths(1)
    val actual = confirmedCardCharge(card, month)
    val actualNext = confirmedCardCharge(card, next)
    val gross = actual ?: activity.charges.getOrDefault(month, 0.0)
    val nextGross = actualNext ?: activity.charges.getOrDefault(next, 0.0)
    val settled = activity.settled(month)
    return CardStatement(
        month, gross, settled, (gross - settled).coerceAtLeast(0.0), actual != null,
        (nextGross - activity.assignedPayments.getOrDefault(next, 0.0)).coerceAtLeast(0.0), actualNext != null,
        activity.usage.getOrDefault(month, 0.0), (-balance).coerceAtLeast(0.0), card.amount("creditLimit").coerceAtLeast(0.0),
    )
}

internal data class BankCardWithdrawals(val confirmed: Double, val estimated: Double)

internal fun bankCardWithdrawals(
    cards: List<JSONObject>, posted: List<JSONObject>, bankId: String, currentMonth: YearMonth, throughMonth: YearMonth,
): BankCardWithdrawals {
    val byCard = groupCardActivity(posted)
    var confirmed = 0.0
    var estimated = 0.0
    for (card in cards) {
        if (card.field("type") != "credit" || card.field("linkedBankAccountId") != bankId) continue
        val activity = collectCardActivity(card, byCard[accountId(card)].orEmpty())
        val months = activity.charges.keys.filterTo(mutableSetOf()) { it in currentMonth..throughMonth }
        val confirmedMonths = card.optJSONObject("confirmedBillings")?.keys()?.asSequence()
            ?.mapNotNull(::parseMonth)?.filter { it <= throughMonth }?.toList().orEmpty()
        months.addAll(confirmedMonths)
        for (month in months) {
            val actual = confirmedCardCharge(card, month)
            val gross = actual ?: activity.charges.getOrDefault(month, 0.0)
            val remaining = (gross - activity.settled(month)).coerceAtLeast(0.0)
            if (actual != null) confirmed += remaining else if (month >= currentMonth) estimated += remaining
        }
    }
    return BankCardWithdrawals(confirmed, estimated)
}

@Composable
private fun FinanceAccountRow(
    account: JSONObject, balance: Double, valueLabel: String? = null, warning: String? = null, onClick: () -> Unit,
) {
    val type = account.field("type")
    val detail = listOf(accountTypeName(type), account.field("institution"), valueLabel.orEmpty())
        .filter { it.isNotBlank() }.joinToString(" · ") + warning?.let { "\n$it" }.orEmpty()
    FinanceValueRow(account.field("name"), detail, yen(balance), amountColor(balance),
        if (paymentCard(account)) Glyph.Card else if (type == "bank" || type == "foreign_bank") Glyph.Bank else Glyph.Wallet,
        onClick)
}

@Composable
internal fun FinanceTransactionRow(
    state: JSONObject, tx: JSONObject, showDate: Boolean, showMemo: Boolean, onClick: () -> Unit,
) {
    val accounts = remember(state) { FinanceDomain.rows(state, "accounts").associateBy { it.field("id") } }
    val category = FinanceDomain.category(state, tx.field("categoryId"))
    val type = tx.field("type")
    val account = accounts[tx.field("accountId")]?.field("name").orEmpty()
    val other = accounts[tx.field("toAccountId")]?.field("name").orEmpty()
    val amount = tx.amount()
    val subtitle = if (type == "transfer") "$account → $other" else "$account · ${category.field("name")}"
    val date = if (showDate) dateOf(tx)?.format(dayLabel)?.plus(" · ").orEmpty() else ""
    val memo = if (showMemo && tx.field("memo").isNotBlank()) "\n${tx.field("memo")}" else ""
    val points = tx.amount("pointUsed")
    val pointsLabel = if (points > 0) "\nポイント充当 ${yen(points)} · 実支払 ${yen((amount - points).coerceAtLeast(0.0))}" else ""
    val display = when (type) {
        "expense" -> yen(-amount)
        "income" -> if (amount > 0) "+${yen(amount)}" else yen(amount)
        else -> yen(amount)
    }
    FinanceValueRow(
        tx.field("title").ifBlank { category.field("name") },
        "$date$subtitle$pointsLabel$memo",
        display,
        if (type == "expense") MaterialTheme.colorScheme.error else if (type == "income") amountColor(amount)
            else MaterialTheme.colorScheme.onSurface,
        if (type == "transfer") Glyph.Transfer else if (tx.field("categoryId") == "food") Glyph.Food else Glyph.Receipt,
        onClick,
    )
}

@Composable
private fun FinanceValueRow(title: String, subtitle: String, value: String, valueColor: Color, glyph: Glyph, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 62.dp).padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        FinanceBadge(glyph)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotEmpty()) Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        }
        Text(value, color = valueColor, fontWeight = FontWeight.Bold, maxLines = 1)
        FinanceGlyph(Glyph.Right, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.size(12.dp))
    }
}

@Composable
private fun CashFlowCard(month: YearMonth, rows: List<JSONObject>, onChange: (YearMonth) -> Unit, showNetSign: Boolean = true) {
    val stats = remember(rows) { cashFlow(rows) }
    FinanceCard(border = true) {
        FinanceMonthHeader(month, onChange)
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
            FinanceMoneyStat("収入", stats.income, stats.income)
            FinanceMoneyStat("支出", stats.expense, -stats.expense)
            FinanceMoneyStat("収支", stats.net, stats.net, plus = showNetSign && stats.net > 0)
        }
    }
}

@Composable
private fun FinanceMonthHeader(month: YearMonth, onChange: ((YearMonth) -> Unit)?) {
    var picker by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        if (onChange != null) FinanceIconAction("前の月", Glyph.Left, { onChange(month.minusMonths(1)) }, outlined = false)
        TextButton(enabled = onChange != null, onClick = { picker = true }) {
            Text(monthLabel(month), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
        }
        if (onChange != null) FinanceIconAction("次の月", Glyph.Right, { onChange(month.plusMonths(1)) }, outlined = false)
    }
    if (picker && onChange != null) {
        val months = (-12L..12L).map { month.plusMonths(it) }
        FinanceChoices("月を選ぶ", months.map { it.toString() to monthLabel(it) }, month.toString(), { picker = false }) {
            onChange(YearMonth.parse(it))
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.FinanceMoneyStat(label: String, amount: Double, colorAmount: Double, plus: Boolean = false) {
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text((if (plus) "+" else "") + yen(amount), color = amountColor(colorAmount), fontSize = 15.sp,
            fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun FinanceMonthCalendar(month: YearMonth, rows: List<JSONObject>, selected: String, onSelected: (String) -> Unit) {
    val start = month.atDay(1).dayOfWeek.value % 7
    val recorded = rows.map { it.field("date") }.toSet()
    FinanceCard {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp)) {
            listOf("日", "月", "火", "水", "木", "金", "土").forEach { symbol ->
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(symbol, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        (0 until (start + month.lengthOfMonth() + 6) / 7).forEach { week ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                repeat(7) { column ->
                    val day = week * 7 + column - start + 1
                    val date = if (day in 1..month.lengthOfMonth()) month.atDay(day).toString() else null
                    if (date == null) Spacer(Modifier.weight(1f).heightIn(min = 44.dp))
                    else Box(
                        Modifier.weight(1f).heightIn(min = 44.dp)
                            .background(if (selected == date) MaterialTheme.colorScheme.primaryContainer else Color.Transparent, CircleShape)
                            .clickable { onSelected(date) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(day.toString(), color = if (date in recorded) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface, fontWeight = if (date in recorded) FontWeight.Bold else FontWeight.Normal)
                    }
                }
            }
        }
    }
}

@Composable
private fun LedgerControl(state: JSONObject, ledger: String, onChange: (String) -> Unit) {
    var selecting by remember { mutableStateOf(false) }
    val choices = remember(state) { listOf("" to "すべて") + FinanceDomain.ledgers(state).map { it.field("id") to it.field("name") } }
    Surface(modifier = Modifier.heightIn(min = 36.dp), shape = CircleShape, color = MaterialTheme.colorScheme.surfaceVariant,
        onClick = { selecting = true }) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FinanceGlyph(Glyph.Group, MaterialTheme.colorScheme.primary, Modifier.size(14.dp))
            Text(choices.firstOrNull { it.first == ledger }?.second ?: "すべて", fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            FinanceGlyph(Glyph.Down, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.size(12.dp))
        }
    }
    if (selecting) FinanceChoices("家計グループ", choices, ledger, { selecting = false }, onChange)
}

@Composable
internal fun FinanceList(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable () -> Unit = {},
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        FinanceToolbar(title, onBack, actions)
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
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
        if (onBack != null) FinanceIconAction("戻る", Glyph.Back, onBack, outlined = false)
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
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier = Modifier.fillMaxWidth(), shape = FinanceCardShape, color = fill,
        border = if (border) BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline) else null) {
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
internal fun FinanceSegment(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, CircleShape).padding(3.dp)) {
        options.forEach { (value, label) ->
            val active = selected == value
            Surface(modifier = Modifier.weight(1f).heightIn(min = 38.dp), shape = CircleShape,
                color = if (active) MaterialTheme.colorScheme.primary else Color.Transparent,
                onClick = { onSelect(value) }) {
                Box(contentAlignment = Alignment.Center) {
                    Text(label, color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal, fontSize = 14.sp, maxLines = 1)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FinanceChoices(
    title: String, choices: List<Pair<String, String>>, selected: String,
    onClose: () -> Unit, onSelect: (String) -> Unit,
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
                    Text(label, Modifier.weight(1f), fontWeight = if (selected == value) FontWeight.Bold else FontWeight.Normal)
                    if (selected == value) FinanceGlyph(Glyph.Check, MaterialTheme.colorScheme.primary, Modifier.size(18.dp))
                }
            }
        }
        Spacer(Modifier.size(14.dp))
    }
}

@Composable
internal fun FinanceConfirm(title: String, detail: String, onCancel: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(onDismissRequest = onCancel, title = { Text(title) }, text = { Text(detail) },
        dismissButton = { TextButton(onClick = onCancel) { Text("キャンセル") } },
        confirmButton = { TextButton(onClick = onConfirm) { Text("削除", color = MaterialTheme.colorScheme.error) } })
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

internal enum class Glyph { Back, Left, Right, Down, Check, Delete, Settings, Search, Calendar, List, Receipt,
    Wallet, Bank, Card, Visibility, Food, Transfer, Group, Plan, Text, Yen, Attachment }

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
            modifier = Modifier.size(39.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                FinanceGlyph(glyph, if (outlined || selected) palette.primary else palette.onSurface, Modifier.size(20.dp))
            }
        }
    }
}

@Composable
internal fun FinanceGlyph(glyph: Glyph, tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val unit = size.minDimension / 24
        fun point(x: Float, y: Float) = Offset(x * unit, y * unit)
        fun line(x: Int, y: Int, x2: Int, y2: Int) = drawLine(tint, point(x.toFloat(), y.toFloat()),
            point(x2.toFloat(), y2.toFloat()), strokeWidth = 1.8f * unit, cap = StrokeCap.Round)
        fun rect(x: Int, y: Int, w: Int, h: Int, radius: Float = 2f) =
            drawRoundRect(tint, point(x.toFloat(), y.toFloat()), Size(w * unit, h * unit), CornerRadius(radius * unit), style = Stroke(1.7f * unit))
        when (glyph) {
            Glyph.Left, Glyph.Back -> {
                line(14, 5, 7, 12); line(7, 12, 14, 19)
                if (glyph == Glyph.Back) line(7, 12, 21, 12)
            }
            Glyph.Right -> { line(9, 5, 16, 12); line(16, 12, 9, 19) }
            Glyph.Down -> { line(5, 9, 12, 16); line(12, 16, 19, 9) }
            Glyph.Check -> { line(4, 12, 9, 17); line(9, 17, 20, 6) }
            Glyph.Delete -> { line(4, 6, 20, 6); line(9, 3, 15, 3); rect(6, 6, 12, 15); line(10, 9, 10, 17); line(14, 9, 14, 17) }
            Glyph.Search -> {
                drawCircle(tint, 5.8f * unit, point(10f, 10f), style = Stroke(1.8f * unit))
                line(15, 15, 21, 21)
            }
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
            Glyph.Calendar -> { rect(3, 5, 18, 16); line(3, 10, 21, 10); line(7, 3, 7, 7); line(17, 3, 17, 7) }
            Glyph.Receipt, Glyph.List, Glyph.Plan, Glyph.Text -> {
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
            Glyph.Visibility -> {
                drawOval(tint, point(2f, 6f), Size(20 * unit, 12 * unit), style = Stroke(1.6f * unit))
                drawCircle(tint, 2.6f * unit, point(12f, 12f), style = Stroke(1.6f * unit))
            }
            Glyph.Food -> { line(7, 4, 7, 21); line(4, 4, 4, 10); line(10, 4, 10, 10); line(4, 10, 10, 10); line(16, 4, 16, 21) }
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
