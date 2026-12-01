package com.disnana.manechan.nativeapp.flows

import android.app.DatePickerDialog
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.disnana.manechan.nativeapp.data.FinanceConflictException
import com.disnana.manechan.nativeapp.data.FinanceDomain
import com.disnana.manechan.nativeapp.data.FinanceRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.text.Normalizer
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID
import kotlin.math.ceil

private const val maxPlanYen = 9_007_199_254_740_991L
private val purchasePriorities = listOf("1" to "今すぐ", "2" to "そのうち", "3" to "いつか")
private val purchaseCurrencies = listOf("JPY" to "日本円", "USD" to "USD", "EUR" to "EUR", "GBP" to "GBP", "AUD" to "AUD")
private val paymentCounts = listOf(1, 3, 6, 12, 24)

private enum class PurchasePage { List, Edit, Compare, Confirm, Record }

private fun purchaseStatus(row: JSONObject) = FinanceDomain.string(row, "status") ?: "candidate"

private fun purchaseMonthLabel(month: YearMonth) = "${month.year}年${month.monthValue}月"

private fun purchaseBudgetRemaining(state: JSONObject, month: YearMonth, row: JSONObject, price: Long): Double? {
    val categoryId = row.optString("categoryId")
    val ledgerId = FinanceDomain.string(row, "ledgerId")
    val budget = FinanceDomain.rows(state, "budgets").find {
        it.optString("categoryId") == categoryId && FinanceDomain.string(it, "ledgerId") == ledgerId
    } ?: return null
    val spent = analyticsEntries(state, ledgerId)
        .filter { it.month == month.toString() && it.kind == "expense" && it.categoryId == categoryId }
        .sumOf(AnalyticsEntry::amount)
    return budget.optDouble("monthlyLimit", 0.0) - spent - price
}

private fun purchaseBudgetLabel(remaining: Double?): String = when {
    remaining == null -> "予算未設定"
    remaining < 0 -> "${analyticsMoney(-remaining)} 超過"
    else -> "残り ${analyticsMoney(remaining)}"
}

private fun changePurchase(row: JSONObject, update: JSONObject.() -> Unit): JSONObject =
    JSONObject(row.toString()).apply(update)

@Composable
internal fun PurchaseScreen(
    state: JSONObject,
    repository: FinanceRepository,
    month: YearMonth,
    onMonthChange: (String) -> Unit,
    ledgerId: String?,
    onChanged: (JSONObject) -> Unit,
    header: @Composable (Boolean, () -> Unit) -> Unit,
) {
    var pageKey by rememberSaveable { mutableStateOf(PurchasePage.List.name) }
    var returnKey by rememberSaveable { mutableStateOf(PurchasePage.List.name) }
    var chosenId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDelete by rememberSaveable { mutableStateOf<String?>(null) }
    var errorMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val page = PurchasePage.valueOf(pageKey)
    val rows = remember(state) { FinanceDomain.rows(state, "purchaseCandidates") }
    val chosen = rows.find { it.optString("id") == chosenId }
    val deletion = rows.find { it.optString("id") == pendingDelete }
    BackHandler(enabled = page == PurchasePage.List && saving) {}

    fun show(next: PurchasePage, id: String? = null) {
        if (saving) return
        errorMessage = null
        returnKey = if (page == PurchasePage.Compare && id == chosenId) pageKey else PurchasePage.List.name
        chosenId = id
        pageKey = next.name
    }

    fun back() {
        if (saving) return
        errorMessage = null
        pageKey = returnKey
        if (pageKey == PurchasePage.List.name) chosenId = null
        returnKey = PurchasePage.List.name
    }

    fun runMutation(operation: () -> JSONObject) {
        if (saving) return
        saving = true
        errorMessage = null
        scope.launch {
            try {
                onChanged(withContext(Dispatchers.IO) { operation() })
                pendingDelete = null
                pageKey = PurchasePage.List.name
                returnKey = PurchasePage.List.name
                chosenId = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (conflict: FinanceConflictException) {
                errorMessage = conflict.message
            } catch (_: Exception) {
                errorMessage = "購入予定の変更を保存できませんでした。"
            } finally {
                saving = false
            }
        }
    }

    fun save(row: JSONObject) {
        val id = row.optString("id")
        val replacement = if (rows.none { it.optString("id") == id }) rows + row
        else rows.map { if (it.optString("id") == id) row else it }
        runMutation {
            repository.saveMetadata(JSONObject().put("purchaseCandidates", JSONArray(replacement)), expectedState = state)
        }
    }

    if (page != PurchasePage.List) {
        BackHandler(onBack = ::back)
        val heading = when (page) {
            PurchasePage.Edit -> if (chosenId == null) "購入候補を追加" else "購入候補を編集"
            PurchasePage.Compare -> "買い物試算"
            PurchasePage.Confirm -> "購入の最終確認"
            PurchasePage.Record -> "購入を記録"
            PurchasePage.List -> error("Unexpected purchase page")
        }
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { SettingsTitle(heading, ::back) }
            if (errorMessage != null) item { PurchaseMessage(errorMessage.orEmpty(), error = true) }
            item {
                key(pageKey, chosenId) {
                    when {
                        page == PurchasePage.Edit && (chosen != null || chosenId == null) ->
                            PurchaseEditor(state, chosen, month, ledgerId, saving, ::save)
                        chosen == null -> PurchaseMessage("購入候補が見つかりません")
                        page == PurchasePage.Confirm -> PurchaseConfirm(state, chosen, saving, ::save)
                        page == PurchasePage.Record -> PurchaseRecord(state, chosen, saving) { accountId, date ->
                            runMutation { repository.recordPurchase(chosen.optString("id"), date.toString(), state, accountId) }
                        }
                        page == PurchasePage.Compare -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            PurchaseEstimate(state, chosen, month)
                            Button(onClick = { show(PurchasePage.Confirm, chosenId) }, modifier = Modifier.fillMaxWidth()) {
                                Text("最終確認して確定する")
                            }
                            OutlinedButton(onClick = { show(PurchasePage.Record, chosenId) }, modifier = Modifier.fillMaxWidth()) {
                                Text("確定せず購入した（取引に記録）")
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(onClick = { show(PurchasePage.Edit, chosenId) }) { Text("編集") }
                                TextButton(onClick = { pendingDelete = chosenId }) { Text("削除") }
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }
    } else {
        val visible = remember(rows, ledgerId, month) {
            rows.filter { (ledgerId == null || it.optString("ledgerId") == ledgerId) && it.optString("month") == month.toString() }
        }
        val planned = visible.filter { purchaseStatus(it) == "confirmed" }
            .sortedBy { it.optString("plannedDate", "9999") }
        val candidates = visible.filter { purchaseStatus(it) == "candidate" }
            .sortedWith(compareBy<JSONObject> { it.optInt("priority", 2) }.thenBy { it.optLong("amount") })
        val purchased = visible.filter { purchaseStatus(it) == "purchased" }
            .sortedByDescending { it.optString("purchasedAt") }
        val categorySpend = remember(state, month, planned, candidates) {
            (planned + candidates).groupBy { FinanceDomain.string(it, "ledgerId") }.mapValues { (group, _) ->
                analyticsEntries(state, group).filter { it.month == month.toString() && it.kind == "expense" }
                    .groupBy(AnalyticsEntry::categoryId).mapValues { (_, entries) -> entries.sumOf(AnalyticsEntry::amount) }
            }
        }
        val budgets = remember(state) { FinanceDomain.rows(state, "budgets") }
        val existingAccounts = remember(state) { FinanceDomain.rows(state, "accounts").associateBy { it.optString("id") } }

        fun forecast(item: JSONObject, combinedPrice: Double): Double? {
            val group = FinanceDomain.string(item, "ledgerId")
            val category = item.optString("categoryId")
            val budget = budgets.find { FinanceDomain.string(it, "ledgerId") == group && it.optString("categoryId") == category }
            return budget?.let { it.optDouble("monthlyLimit", 0.0) - (categorySpend[group]?.get(category) ?: 0.0) - combinedPrice }
        }

        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { header(!saving) { show(PurchasePage.Edit) } }
            item { AnalyticsMonthRow(month) { if (!saving) onMonthChange(it) } }
            if (errorMessage != null) item { PurchaseMessage(errorMessage.orEmpty(), error = true) }
            if (planned.isNotEmpty() || candidates.isNotEmpty()) item {
                PurchasePanel {
                    Text("購入候補・予定の合計", style = MaterialTheme.typography.titleMedium)
                    Text(analyticsMoney((planned + candidates).sumOf { it.optDouble("amount", 0.0) }),
                        style = MaterialTheme.typography.headlineMedium)
                    Text("候補 ${candidates.size} 件 · 確定 ${planned.size} 件")
                }
            }
            if (planned.isNotEmpty()) item { Text("購入予定（確定済み）", style = MaterialTheme.typography.titleMedium) }
            items(planned, key = { it.optString("id") }) { item ->
                val id = item.optString("id")
                val account = existingAccounts[item.optString("accountId")]?.optString("name") ?: "口座未設定"
                PurchasePanel {
                    PurchaseHeading(item)
                    Text("${item.optString("plannedDate")} · $account")
                    item.optJSONObject("installment")?.optInt("count")?.takeIf { it > 1 }?.let { Text("${it}回払い") }
                    Button(onClick = { show(PurchasePage.Record, id) }, enabled = !saving) { Text("購入を記録") }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { show(PurchasePage.Confirm, id) }, enabled = !saving) { Text("調整") }
                        TextButton(onClick = {
                            save(changePurchase(item) {
                                put("status", "candidate")
                                remove("plannedDate")
                                remove("accountId")
                                remove("purchasedAt")
                            })
                        }, enabled = !saving) { Text("候補に戻す") }
                    }
                }
            }
            item { Text("購入候補", style = MaterialTheme.typography.titleMedium) }
            if (candidates.isEmpty()) item {
                OutlinedButton(onClick = { show(PurchasePage.Edit) }, enabled = !saving) { Text("購入候補を追加") }
            }
            items(candidates, key = { it.optString("id") }) { item ->
                val id = item.optString("id")
                val category = FinanceDomain.category(state, item.optString("categoryId")).optString("name")
                val priority = purchasePriorities.find { it.first == item.optString("priority", "2") }?.second.orEmpty()
                PurchasePanel {
                    PurchaseHeading(item)
                    Text(listOf(priority, category).filter(String::isNotEmpty).joinToString(" · "))
                    Text("購入後のカテゴリ予算　${purchaseBudgetLabel(forecast(item, item.optDouble("amount", 0.0)))}")
                    Button(onClick = { show(PurchasePage.Compare, id) }, enabled = !saving) { Text("試算を見る") }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { show(PurchasePage.Confirm, id) }, enabled = !saving) { Text("予定にする") }
                        TextButton(onClick = { show(PurchasePage.Edit, id) }, enabled = !saving) { Text("編集") }
                        TextButton(onClick = { pendingDelete = id }, enabled = !saving) { Text("削除") }
                    }
                }
            }
            val grouped = (planned + candidates).groupBy { FinanceDomain.string(it, "ledgerId") to it.optString("categoryId") }
            if (planned.size + candidates.size > 1) item {
                PurchasePanel {
                    Text("予定をすべて実行した場合の予算", style = MaterialTheme.typography.titleMedium)
                    grouped.values.forEach { group ->
                        val item = group.first()
                        val total = group.sumOf { it.optDouble("amount", 0.0) }
                        val category = FinanceDomain.category(state, item.optString("categoryId")).optString("name")
                        Text("$category　${analyticsMoney(total)} · ${purchaseBudgetLabel(forecast(item, total))}")
                    }
                }
            }
            if (purchased.isNotEmpty()) item { Text("購入済み", style = MaterialTheme.typography.titleMedium) }
            items(purchased, key = { it.optString("id") }) { item ->
                PurchasePanel {
                    PurchaseHeading(item)
                    Text(item.optString("purchasedAt"))
                    TextButton(onClick = { pendingDelete = item.optString("id") }, enabled = !saving) { Text("削除") }
                }
            }
        }
    }

    if (deletion != null) {
        AlertDialog(
            onDismissRequest = { if (!saving) pendingDelete = null },
            title = { Text(if (purchaseStatus(deletion) == "purchased") "購入済みの項目を削除しますか？" else "購入候補を削除しますか？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(deletion.optString("title"))
                    if (purchaseStatus(deletion) == "purchased") Text("登録済みの支出は取引一覧に残ります。")
                    if (errorMessage != null) PurchaseMessage(errorMessage.orEmpty(), error = true)
                }
            },
            confirmButton = {
                TextButton(enabled = !saving, onClick = {
                    val remained = rows.filterNot { it.optString("id") == pendingDelete }
                    runMutation {
                        repository.saveMetadata(JSONObject().put("purchaseCandidates", JSONArray(remained)), expectedState = state)
                    }
                }) { Text("削除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(enabled = !saving, onClick = { pendingDelete = null }) { Text("キャンセル") }
            },
        )
    }
}

@Composable
private fun PurchaseEditor(
    state: JSONObject,
    row: JSONObject?,
    month: YearMonth,
    scopedLedger: String?,
    saving: Boolean,
    onSave: (JSONObject) -> Unit,
) {
    val foreign = row?.optJSONObject("foreignPrice")
    val installment = row?.optJSONObject("installment")
    val id by rememberSaveable { mutableStateOf(row?.optString("id") ?: "purchase_${UUID.randomUUID()}") }
    var title by rememberSaveable { mutableStateOf(row?.optString("title").orEmpty()) }
    var category by rememberSaveable { mutableStateOf(row?.optString("categoryId").orEmpty()) }
    var ledger by rememberSaveable {
        mutableStateOf(if (row != null) FinanceDomain.string(row, "ledgerId").orEmpty() else scopedLedger.orEmpty())
    }
    var currency by rememberSaveable { mutableStateOf(foreign?.optString("currency") ?: "JPY") }
    var amount by rememberSaveable { mutableStateOf(foreign?.optString("amount") ?: row?.optString("amount").orEmpty()) }
    var ratio by rememberSaveable { mutableStateOf(foreign?.optString("yenPerUnit").orEmpty()) }
    var fees by rememberSaveable { mutableStateOf(foreign?.optString("feeJPY").orEmpty()) }
    var priority by rememberSaveable { mutableStateOf(row?.optString("priority", "2") ?: "2") }
    var note by rememberSaveable { mutableStateOf(row?.optString("note").orEmpty()) }
    var url by rememberSaveable { mutableStateOf(row?.optString("url").orEmpty()) }
    var count by rememberSaveable { mutableStateOf(installment?.optInt("count", 1) ?: 1) }
    var rate by rememberSaveable { mutableStateOf(installment?.optString("annualRatePct", "0") ?: "0") }
    var estimate by rememberSaveable { mutableStateOf(false) }
    val itemMonth = row?.optString("month") ?: month.toString()
    val price = yenPrice(currency, amount, ratio, fees)
    val validRate = rate.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..100.0 }
    val validInstallment = count == 1 || (count in 2..120 && validRate != null)

    fun currentDraft(priceJPY: Long) = changePurchase(row ?: JSONObject()) {
        put("id", id)
        put("title", title.trim())
        put("categoryId", category)
        put("amount", priceJPY)
        put("month", itemMonth)
        put("priority", priority.toInt())
        if (ledger.isEmpty()) remove("ledgerId") else put("ledgerId", ledger)
        if (note.isBlank()) remove("note") else put("note", note.trim())
        if (url.isBlank()) remove("url") else put("url", url.trim())
        if (currency == "JPY") remove("foreignPrice") else put("foreignPrice", JSONObject().put("currency", currency)
            .put("amount", amount.toDouble()).put("yenPerUnit", ratio.toDouble()).put("feeJPY", fees.toLongOrNull() ?: 0L))
        if (count == 1) remove("installment") else if (validRate != null) put("installment", installmentFields(count, validRate))
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !estimate, onClick = { estimate = false }, label = { Text("購入内容") })
            FilterChip(selected = estimate, onClick = { estimate = true }, label = { Text("資金の試算") })
        }
        if (estimate) {
            if (price == null || category.isEmpty() || !validInstallment) PurchaseMessage("カテゴリ、価格、支払い方法を入力してください")
            else PurchaseEstimate(state, currentDraft(price), month)
        } else {
            OutlinedTextField(title, { title = it.take(80) }, Modifier.fillMaxWidth(), label = { Text("買いたいもの") }, singleLine = true)
            val groups = FinanceDomain.ledgers(state).map { it.optString("id") to it.optString("name") }
            val categories = FinanceDomain.categories(state, "expense").map { it.optString("id") to it.optString("name") }
            PurchasePicker("家計グループ", listOf("" to "選択なし") + groups, ledger) { ledger = it }
            PurchasePicker("カテゴリ", categories, category) { category = it }
            PurchasePicker("支払い通貨", purchaseCurrencies, currency) {
                if (currency != it) {
                    currency = it
                    amount = ""
                    ratio = ""
                    fees = ""
                }
            }
            PurchaseNumber(if (currency == "JPY") "見込み価格（円）" else "見込み価格（$currency）", amount, currency != "JPY") { amount = it }
            if (currency != "JPY") {
                PurchaseNumber("為替レート（円）", ratio, decimal = true) { ratio = it }
                PurchaseNumber("手数料（円・任意）", fees) { fees = it }
                if (price != null) Text("円換算（手数料込み） ${analyticsMoney(price.toDouble())}")
            }
            PurchasePicker("優先度", purchasePriorities, priority) { priority = it }
            PurchasePaymentCount(count) { count = it }
            if (count > 1) PurchaseNumber("分割手数料の年率（%）", rate, decimal = true) { rate = it }
            OutlinedTextField(note, { note = it.take(300) }, Modifier.fillMaxWidth(), label = { Text("メモ（任意）") })
            OutlinedTextField(url, { url = it.take(2048) }, Modifier.fillMaxWidth(), label = { Text("商品のリンク（任意）") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            OutlinedButton(onClick = { estimate = true }) { Text("資金の試算を見る") }
        }
        Button(
            onClick = { if (price != null) onSave(currentDraft(price)) },
            enabled = !saving && title.isNotBlank() && category.isNotEmpty() && price != null &&
                validInstallment && (url.isBlank() || purchaseLink(url) != null),
            modifier = Modifier.fillMaxWidth(),
        ) { Text("保存") }
        if (url.isNotBlank() && purchaseLink(url) == null) PurchaseMessage("商品のリンクにはHTTPまたはHTTPSのURLを入力してください。", error = true)
    }
}

@Composable
private fun PurchaseConfirm(state: JSONObject, row: JSONObject, saving: Boolean, onSave: (JSONObject) -> Unit) {
    val accounts = FinanceDomain.rows(state, "accounts")
    val initialAccount = FinanceDomain.string(row, "accountId")
        ?: accounts.firstOrNull { it.optString("type") == "bank" }?.optString("id")
        ?: accounts.firstOrNull()?.optString("id").orEmpty()
    var accountId by rememberSaveable { mutableStateOf(initialAccount) }
    var amount by rememberSaveable { mutableStateOf(row.optString("amount")) }
    var date by rememberSaveable { mutableStateOf(row.optString("plannedDate", LocalDate.now().toString())) }
    var count by rememberSaveable { mutableStateOf(row.optJSONObject("installment")?.optInt("count", 1) ?: 1) }
    var rate by rememberSaveable { mutableStateOf(row.optJSONObject("installment")?.optString("annualRatePct", "0") ?: "0") }
    var warnings by rememberSaveable { mutableStateOf(false) }
    val selectedDay = runCatching { LocalDate.parse(date) }.getOrElse { LocalDate.now() }
    val price = amount.toLongOrNull()?.takeIf { it in 1..maxPlanYen }
    val validRate = rate.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..100.0 }
    val plannedMonth = YearMonth.from(selectedDay)
    val availableBudget = remember(state, row, plannedMonth) { purchaseBudgetRemaining(state, plannedMonth, row, 0) }
    val budget = if (price == null) null else availableBudget?.minus(price)
    val balances = remember(state) { FinanceDomain.balances(state) }
    val balance = balances[accountId] ?: 0.0
    val exceedsBudget = budget != null && budget < 0
    val exceedsBalance = count <= 1 && price != null && balance < price
    val valid = accountId in balances && price != null && (count == 1 || (count in 2..120 && validRate != null))

    fun confirm() {
        if (!valid || price == null || saving) return
        onSave(changePurchase(row) {
            put("status", "confirmed")
            put("amount", price)
            put("plannedDate", selectedDay.toString())
            put("accountId", accountId)
            remove("purchasedAt")
            if (count == 1) remove("installment") else if (validRate != null) put("installment", installmentFields(count, validRate))
        })
        warnings = false
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PurchasePanel { PurchaseHeading(row) }
        PurchaseNumber("最終価格（円）", amount) { amount = it }
        PurchaseDate("購入予定日", selectedDay) { date = it.toString() }
        PurchasePicker("支払う口座", accounts.map { it.optString("id") to it.optString("name") }, accountId) { accountId = it }
        PurchasePaymentCount(count) { count = it }
        if (count > 1) PurchaseNumber("分割手数料の年率（%）", rate, decimal = true) { rate = it }
        PurchasePanel {
            PurchaseMessage("カテゴリの予算　${purchaseBudgetLabel(budget)}", exceedsBudget)
            if (price != null && accountId in balances) {
                val cash = if (count > 1) "分割払い・現在残高 ${analyticsMoney(balance)}"
                    else if (exceedsBalance) "${analyticsMoney(price - balance)} 不足"
                    else "購入後 ${analyticsMoney(balance - price)}"
                PurchaseMessage("支払口座　$cash", exceedsBalance)
            }
        }
        Button(
            onClick = { if (exceedsBudget || exceedsBalance) warnings = true else confirm() },
            enabled = valid && !saving, modifier = Modifier.fillMaxWidth(),
        ) { Text("この内容で確定") }
    }
    if (warnings) AlertDialog(
        onDismissRequest = { warnings = false },
        title = { Text("このまま確定しますか？") },
        text = { Text(listOfNotNull(if (exceedsBudget) "予算を超えます。" else null,
            if (exceedsBalance) "口座の残高が足りません。" else null).joinToString("\n")) },
        confirmButton = { TextButton(enabled = !saving, onClick = ::confirm) { Text("確定する") } },
        dismissButton = { TextButton(onClick = { warnings = false }) { Text("見直す") } },
    )
}

@Composable
private fun PurchaseRecord(state: JSONObject, row: JSONObject, saving: Boolean, record: (String, LocalDate) -> Unit) {
    val accounts = FinanceDomain.rows(state, "accounts")
    val stored = FinanceDomain.string(row, "accountId").orEmpty()
    var account by rememberSaveable { mutableStateOf(stored.takeIf { id -> accounts.any { it.optString("id") == id } }.orEmpty()) }
    var date by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    val actualDate = LocalDate.parse(date)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PurchasePanel { PurchaseHeading(row) }
        PurchaseDate("購入日", actualDate, latest = LocalDate.now()) { date = it.toString() }
        PurchasePicker("支払った口座", accounts.map { it.optString("id") to it.optString("name") }, account) { account = it }
        Button(
            enabled = !saving && accounts.any { it.optString("id") == account },
            onClick = { record(account, actualDate) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("支出として登録") }
    }
}

@Composable
private fun PurchasePanel(content: @Composable () -> Unit) = AnalyticsCard {
    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
}

@Composable
private fun PurchaseHeading(row: JSONObject) {
    Text(row.optString("title"), style = MaterialTheme.typography.titleMedium)
    Text(analyticsMoney(row.optDouble("amount", 0.0)), style = MaterialTheme.typography.headlineSmall)
}

@Composable
private fun PurchaseMessage(text: String, error: Boolean = false) {
    Text(text, color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun PurchasePicker(label: String, choices: List<Pair<String, String>>, selected: String, onChoose: (String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val value = choices.find { it.first == selected }?.second ?: "選択"
    Box(Modifier.fillMaxWidth()) {
        OutlinedButton(onClick = { expanded = true }, enabled = choices.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
            Text("$label　$value")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, modifier = Modifier.heightIn(max = 320.dp)) {
            choices.forEach { (id, title) ->
                DropdownMenuItem(text = { Text(title) }, onClick = {
                    onChoose(id)
                    expanded = false
                })
            }
        }
    }
}

@Composable
private fun PurchasePaymentCount(count: Int, onChange: (Int) -> Unit) {
    val counts = (paymentCounts + count).distinct().sorted()
    PurchasePicker("支払い方法", counts.map { it.toString() to if (it == 1) "一括" else "${it}回払い" }, count.toString()) {
        onChange(it.toInt())
    }
}

@Composable
private fun PurchaseDate(label: String, value: LocalDate, latest: LocalDate? = null, onChange: (LocalDate) -> Unit) {
    val context = LocalContext.current
    OutlinedButton(onClick = {
        DatePickerDialog(context, { _, year, month, day -> onChange(LocalDate.of(year, month + 1, day)) },
            value.year, value.monthValue - 1, value.dayOfMonth).apply {
            if (latest != null) datePicker.maxDate = latest.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        }.show()
    }, modifier = Modifier.fillMaxWidth()) {
        Text("$label　$value")
    }
}

@Composable
private fun PurchaseNumber(label: String, value: String, decimal: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(value, { input ->
        val normalized = Normalizer.normalize(input, Normalizer.Form.NFKC)
        if ((if (decimal) Regex("[0-9]*\\.?[0-9]*") else Regex("[0-9]*")).matches(normalized) && normalized.length <= 24) {
            onChange(normalized)
        }
    }, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number))
}

private fun installmentFields(count: Int, rate: Double) = JSONObject().put("count", count).put("annualRatePct", rate)

private fun yenPrice(currency: String, amount: String, rate: String, fees: String): Long? {
    if (currency == "JPY") return amount.toLongOrNull()?.takeIf { it in 1..maxPlanYen }
    val foreign = amount.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: return null
    val yen = rate.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: return null
    val fee = if (fees.isEmpty()) 0L else fees.toLongOrNull()?.takeIf { it in 0..maxPlanYen } ?: return null
    val conversion = foreign * yen
    if (!conversion.isFinite() || conversion > maxPlanYen - fee) return null
    return (Math.round(conversion) + fee).takeIf { it in 1..maxPlanYen }
}

private fun purchaseLink(value: String): Uri? {
    val text = value.trim()
    if (text.isEmpty()) return null
    val uri = Uri.parse(if ("://" in text) text else "https://$text")
    return uri.takeIf { it.scheme?.lowercase() in setOf("http", "https") && !it.host.isNullOrBlank() &&
        it.userInfo == null && text.none(Char::isWhitespace) }
}

@Composable
private fun PurchaseEstimate(state: JSONObject, row: JSONObject, fallbackMonth: YearMonth) {
    val context = LocalContext.current
    val month = remember(row, fallbackMonth) { runCatching { YearMonth.parse(row.optString("month")) }.getOrDefault(fallbackMonth) }
    val ledger = FinanceDomain.string(row, "ledgerId")
    val amount = row.optLong("amount")
    val category = FinanceDomain.category(state, row.optString("categoryId")).optString("name")
    val group = FinanceDomain.ledgers(state).find { it.optString("id") == ledger }?.optString("name")
    val categoryId = row.optString("categoryId")
    val availableBudget = remember(state, month, ledger, categoryId) { purchaseBudgetRemaining(state, month, row, 0) }
    val nextAvailable = remember(state, month, ledger, categoryId) { purchaseBudgetRemaining(state, month.plusMonths(1), row, 0) }
    val budget = availableBudget?.minus(amount)
    val nextBudget = nextAvailable?.minus(amount)
    val accounts = remember(state) { FinanceDomain.rows(state, "accounts") }
    val banks = remember(state, ledger) {
        val ledgers = FinanceDomain.ledgers(state)
        accounts.filter { it.optString("type") == "bank" && it.optString("currency", "JPY") == "JPY" }
            .sortedBy { ledger != null && FinanceDomain.accountLedger(it, ledgers).optString("id") != ledger }
    }
    var bankId by rememberSaveable(ledger) { mutableStateOf(banks.firstOrNull()?.optString("id").orEmpty()) }
    var showCash by rememberSaveable { mutableStateOf(false) }
    val bank = banks.find { it.optString("id") == bankId }

    PurchasePanel {
        Text(listOf(purchaseMonthLabel(month), category, group).filterNotNull().joinToString(" · "),
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        PurchaseHeading(row)
        FinanceDomain.string(row, "note")?.takeIf(String::isNotBlank)?.let { Text(it) }
        val url = FinanceDomain.string(row, "url")
        val link = url?.let(::purchaseLink)
        if (link != null) TextButton(onClick = {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, link)) }.onFailure {
                Toast.makeText(context, "リンクを開けませんでした", Toast.LENGTH_SHORT).show()
            }
        }) { Text("商品リンクを開く") }
        row.optJSONObject("foreignPrice")?.let {
            Text("${it.optString("currency")} ${it.optString("amount")} · レート ${it.optString("yenPerUnit")}円 · 手数料 ${analyticsMoney(it.optDouble("feeJPY", 0.0))}")
        }
        PurchaseMessage("購入後のカテゴリ予算　${purchaseBudgetLabel(budget)}", budget != null && budget < 0)
        PurchaseMessage("翌月のカテゴリ予算　${purchaseBudgetLabel(nextBudget)}", nextBudget != null && nextBudget < 0)
    }
    PurchasePicker("試算に使う銀行口座", banks.map { it.optString("id") to it.optString("name") }, bankId) { bankId = it }

    val today = LocalDate.now()
    val currentMonth = YearMonth.from(today)
    val posted = remember(state, today) { FinanceDomain.rows(state, "transactions").filter { it.optString("date") <= today.toString() } }
    val balances = remember(state, posted) {
        FinanceDomain.balances(JSONObject().put("accounts", state.optJSONArray("accounts")).put("transactions", JSONArray(posted)))
    }
    val averageNet = remember(state, ledger, currentMonth) {
        val completedMonths = (1L..3L).map { currentMonth.minusMonths(it).toString() }.toSet()
        val rows = analyticsEntries(state, ledger).filter { it.month in completedMonths }
        Math.round(rows.sumOf { if (it.kind == "income") it.amount else -it.amount } / 3.0)
    }
    val bankBalance = bank?.let { balances[bankId] ?: 0.0 }
    if (bankBalance != null) PurchasePanel {
        val months = if (bankBalance >= amount) 0L else if (averageNet > 0) ceil((amount - bankBalance) / averageNet).toLong() else null
        val whenAffordable = when (months) {
            null -> "今のペースでは届きません"
            0L -> "${bank?.optString("name").orEmpty()}の残高で今すぐ買えます"
            else -> {
                val expectedMonth = runCatching { purchaseMonthLabel(currentMonth.plusMonths(months)) }.getOrNull()
                if (expectedMonth == null) "あと約${months}か月" else "あと約${months}か月（$expectedMonth ごろ）"
            }
        }
        Text("いつ買える？", style = MaterialTheme.typography.titleMedium)
        Text(whenAffordable, style = MaterialTheme.typography.titleSmall)
        PurchaseMessage("現在の残高 ${analyticsMoney(bankBalance)} · 直近3か月の平均収支 ${analyticsMoney(averageNet.toDouble())}／月")
    }

    val installment = row.optJSONObject("installment")
    val count = installment?.optInt("count", 1) ?: 1
    val annualRate = installment?.optDouble("annualRatePct", 0.0) ?: 0.0
    if (count in 2..120 && annualRate.isFinite() && annualRate in 0.0..100.0) {
        val monthlyRate = annualRate / 100.0 / 12.0
        val denominator = -Math.expm1(-count * Math.log1p(monthlyRate))
        val payment = ceil(if (monthlyRate == 0.0 || denominator == 0.0) amount.toDouble() / count else amount * monthlyRate / denominator)
        val total = if (monthlyRate == 0.0) amount.toDouble() else payment * count
        PurchasePanel {
            Text("分割払いの目安", style = MaterialTheme.typography.titleMedium)
            Text("毎月の支払い　${analyticsMoney(payment)}（${count}回・年率 $annualRate%）")
            Text("支払総額　${analyticsMoney(total)}")
            Text("利息・手数料　${analyticsMoney((total - amount).coerceAtLeast(0.0))}")
            if (averageNet > 0) PurchaseMessage("平均収支に対して ${Math.round(payment / averageNet * 100)}%", payment > averageNet)
        }
    }

    OutlinedButton(onClick = { showCash = !showCash }) {
        Text(if (showCash) "残高の内訳を閉じる" else "くわしく見る（残高の内訳・貯金・積立）")
    }
    if (showCash) {
        when {
            bankBalance == null -> PurchaseMessage("試算に使える円建て銀行口座がありません")
            month < currentMonth -> PurchaseMessage("現在残高の試算は今月以降が対象です")
            else -> PurchaseCashDetails(state, amount, ledger, month, budget, bankId, bankBalance, banks, accounts, posted, balances, currentMonth)
        }
    }
}

@Composable
private fun PurchaseCashDetails(
    state: JSONObject,
    amount: Long,
    ledger: String?,
    month: YearMonth,
    budget: Double?,
    bankId: String,
    bankBalance: Double,
    banks: List<JSONObject>,
    accounts: List<JSONObject>,
    posted: List<JSONObject>,
    balances: Map<String, Double>,
    currentMonth: YearMonth,
) {
    val goals = remember(state, ledger) {
        FinanceDomain.rows(state, "savingsGoals").filter { ledger == null || it.optString("ledgerId") == ledger }
    }
    val defaultContribution = goals.sumOf { it.optDouble("monthlyContribution", 0.0) }
        .takeIf { it in 0.0..maxPlanYen.toDouble() } ?: 0.0
    var savingsSource by rememberSaveable(bankId) { mutableStateOf("") }
    var contributionOverride by rememberSaveable { mutableStateOf<String?>(null) }
    val contribution = contributionOverride?.let { text ->
        text.toLongOrNull()?.takeIf { it in 0..maxPlanYen }?.toDouble() ?: 0.0
    } ?: defaultContribution
    val contributionText = contributionOverride
        ?: defaultContribution.takeIf { it > 0 }?.let { BigDecimal.valueOf(it).stripTrailingZeros().toPlainString() }.orEmpty()
    val selectedGoal = goals.find { "goal:${it.optString("id")}" == savingsSource }
    val sourceBank = banks.find { "bank:${it.optString("id")}" == savingsSource && it.optString("id") != bankId }
    val cards = accounts.filter { it.optString("type") == "credit" }
    val due = remember(cards, posted, bankId, currentMonth, month) { bankCardWithdrawals(cards, posted, bankId, currentMonth, month) }
    val nextDue = remember(cards, posted, bankId, currentMonth, month) {
        bankCardWithdrawals(cards, posted, bankId, currentMonth, month.plusMonths(1))
    }
    val beforePurchase = bankBalance - due.confirmed - due.estimated
    val bankRemaining = beforePurchase - amount
    val goalReserve = if (selectedGoal == null) 0.0
        else minOf(selectedGoal.optDouble("currentAmount", 0.0), beforePurchase).coerceAtLeast(0.0)
    val free = bankRemaining - contribution - goalReserve
    val sourceBalance = if (sourceBank == null) 0.0 else {
        val sourceId = sourceBank.optString("id")
        val otherDue = remember(cards, posted, sourceId, currentMonth, month) {
            bankCardWithdrawals(cards, posted, sourceId, currentMonth, month)
        }
        ((balances[sourceId] ?: 0.0) - otherDue.confirmed - otherDue.estimated).coerceAtLeast(0.0)
    }
    val gap = (-free).coerceAtLeast(0.0)
    val nextBeforePurchase = bankBalance - nextDue.confirmed - nextDue.estimated
    val nextReserve = if (selectedGoal == null) 0.0
        else minOf(selectedGoal.optDouble("currentAmount", 0.0), nextBeforePurchase).coerceAtLeast(0.0)
    val nextFree = nextBeforePurchase - amount - contribution - nextReserve
    val cashCap = (free + amount).coerceAtLeast(0.0)
    val purchaseCap = if (budget == null) cashCap else minOf((budget + amount).coerceAtLeast(0.0), cashCap)
    val savingsOptions = listOf("" to "指定なし") +
        goals.filter { it.optDouble("currentAmount", 0.0) > 0 }.map { "goal:${it.optString("id")}" to "${it.optString("title")}（支払口座内）" } +
        banks.filter { it.optString("id") != bankId }.map { "bank:${it.optString("id")}" to "${it.optString("name")}（別口座）" }

    PurchasePanel {
        Text("購入・引落後の残高　${analyticsMoney(bankRemaining)}", style = MaterialTheme.typography.titleSmall)
        Text("確定のカード引落　${analyticsMoney(due.confirmed)}")
        Text("見込みのカード引落　${analyticsMoney(due.estimated)}")
        Text("買える金額の目安　${analyticsMoney(purchaseCap)}")
        PurchasePicker("貯金の出どころ", savingsOptions, savingsSource) { savingsSource = it }
        PurchaseNumber("今月の積立予定（円）", contributionText) { contributionOverride = it }
        PurchaseMessage("自由に使える残高　${analyticsMoney(free)}", free < 0)
        if (selectedGoal != null || sourceBank != null) {
            val available = if (selectedGoal != null) goalReserve else sourceBalance
            val used = minOf(gap, available)
            Text("貯金を ${analyticsMoney(used)} 使う場合　${analyticsMoney(free + used)}")
        }
        if (contribution > 0) {
            val reduction = minOf(gap, contribution)
            Text("今月の積立を ${analyticsMoney(reduction)} 減らす場合　${analyticsMoney(free + reduction)}")
        }
        PurchaseMessage("翌月に回した場合　${analyticsMoney(nextFree)}", nextFree < 0)
    }
}
