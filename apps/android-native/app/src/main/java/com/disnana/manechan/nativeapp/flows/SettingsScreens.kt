package com.disnana.manechan.nativeapp.flows

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.disnana.manechan.nativeapp.data.FinanceDomain
import com.disnana.manechan.nativeapp.data.FinanceRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private val appearances = listOf("system" to "自動", "light" to "ライト", "dark" to "ダーク")

@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    appearance: String,
    onAppearanceChange: (String) -> Unit,
    onAccountSettings: (() -> Unit)? = null,
    onDataManagement: (() -> Unit)? = null,
    onAttachmentCompression: (() -> Unit)? = null,
    onCategories: (() -> Unit)? = null,
    onLedgers: (() -> Unit)? = null,
    onAdvances: (() -> Unit)? = null,
    onTax: (() -> Unit)? = null,
    onBrowseAccounts: (() -> Unit)? = null,
    onRecord: (() -> Unit)? = null,
    onPlanning: (() -> Unit)? = null,
    onReceipt: (() -> Unit)? = null,
    reduceMotion: Boolean = false,
    onReduceMotionChange: ((Boolean) -> Unit)? = null,
    haptics: Boolean = true,
    onHapticsChange: ((Boolean) -> Unit)? = null,
    lockEnabled: Boolean = false,
    onLockChange: ((Boolean) -> Unit)? = null,
    accountStatus: String? = null,
    buildCommit: String? = null,
) {
    val context = LocalContext.current
    var showGuide by rememberSaveable { mutableStateOf(false) }
    if (showGuide) {
        SettingsGuide(
            onBack = { showGuide = false },
            onBrowseAccounts = onBrowseAccounts,
            onRecord = onRecord,
            onPlanning = onPlanning,
            onReceipt = onReceipt,
        )
        return
    }

    fun openExternal(url: String) {
        runCatching {
            context.startActivity(Intent(if (url.startsWith("mailto:")) Intent.ACTION_SENDTO else Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            Toast.makeText(context, "リンクを開けませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item { SettingsTitle("設定", onBack) }
        if (onAccountSettings != null) {
            item { SettingsSection("アカウント") }
            item {
                SettingsGroup { SettingsRow("Googleアカウント", value = accountStatus, onClick = onAccountSettings) }
                SettingsCaption("アカウントは任意です。サインインしなくても、データはこの端末に保存されます。")
            }
        }
        item { SettingsSection("操作") }
        item {
            SettingsGroup {
                if (onReduceMotionChange != null) {
                    SettingsToggle("モーションを抑える", "タップや画面切り替えの動きを減らす", reduceMotion, onReduceMotionChange)
                }
                if (onHapticsChange != null) SettingsToggle("操作時の振動", null, haptics, onHapticsChange)
                if (onLockChange != null) SettingsToggle("アプリのロック", "起動時に指紋・パスコードで開く", lockEnabled, onLockChange)
                SettingsRow("使い方", "目的から機能の場所を探す") { showGuide = true }
            }
        }
        if (onCategories != null || onLedgers != null || onAdvances != null || onTax != null) {
            item { SettingsSection("事業・精算") }
            item {
                SettingsGroup {
                    if (onCategories != null) SettingsRow("カテゴリ", "名前・色・表示順を設定", onClick = onCategories)
                    if (onLedgers != null) SettingsRow("家計グループ", "個人・家庭・事業などを管理", onClick = onLedgers)
                    if (onAdvances != null) SettingsRow("立て替え", "あとで回収する支払い", onClick = onAdvances)
                    if (onTax != null) SettingsRow("確定申告の準備", "収入・経費・源泉徴収", onClick = onTax)
                }
            }
        }
        if (onDataManagement != null || onAttachmentCompression != null) {
            item {
                SettingsGroup {
                    if (onDataManagement != null) SettingsRow("データ管理", onClick = onDataManagement)
                    if (onAttachmentCompression != null) SettingsRow("添付画像の圧縮", "保存形式とJPEGの圧縮を設定",
                        onClick = onAttachmentCompression)
                }
            }
        }

        item {
            SettingsSection("外観")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                appearances.forEach { (id, label) ->
                    FilterChip(
                        selected = appearance == id, onClick = { onAppearanceChange(id) },
                        label = { Text(label) }, modifier = Modifier.weight(1f),
                    )
                }
            }
            SettingsCaption("「自動」は端末の設定に合わせます。")
        }

        item { SettingsSection("情報") }
        item {
            val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
                .getOrNull()
            SettingsGroup {
                if (version != null) SettingsRow("バージョン", value = version)
                if (!buildCommit.isNullOrBlank()) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Text("ビルドコミット", style = MaterialTheme.typography.titleSmall)
                        androidx.compose.foundation.text.selection.SelectionContainer {
                            Text(buildCommit, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        item { SettingsSection("公式情報") }
        item {
            SettingsGroup {
                SettingsRow("利用規約") { openExternal("https://dmm.disnana.com/terms/") }
                SettingsRow("プライバシーポリシー") { openExternal("https://dmm.disnana.com/privacy/") }
                SettingsRow("サポート") { openExternal("mailto:support@disnana.com") }
            }
        }
    }
}

private data class GuideTopic(val title: String, val summary: String, val instructions: List<String>, val action: String?)

private val guideTopics = listOf(
    GuideTopic("口座を準備する", "現金や銀行の残高を管理する",
        listOf("「口座」で追加を開きます。", "現金・銀行・カードなどの種類を選び、名前と利用開始時点の残高を入力します。", "口座を開くと現在の残高と取引を確認できます。"), "口座を開く"),
    GuideTopic("収入・支出・振替を記録する", "支払いとお金の移動を残す",
        listOf("登録画面で、支出・収入・振替から選びます。", "日付と金額を入力し、使った口座を選びます。振替では出金元と入金先を指定します。", "内容を確認して登録します。取引一覧から登録済みの内容を編集できます。"), "取引を記録"),
    GuideTopic("収入・支出を分析する", "月ごとの内訳や推移を見る",
        listOf("「分析」を開き、支出内訳・収入内訳・支出推移・収入推移を選びます。", "前月・翌月で対象月を切り替えます。", "内訳のカテゴリを選ぶと、その月の取引を確認できます。"), null),
    GuideTopic("予算・計画を使う", "カテゴリ別の予算や目標を見る",
        listOf("「分析」から「予算・計画」を開きます。", "カテゴリの月間予算や貯蓄目標を設定して、使用額や進み具合を確認します。"), "予算・計画を開く"),
    GuideTopic("書類をAIで読み取る", "レシートなどを撮影して記録に使う",
        listOf("「AIレシート」で書類の写真を選び、必要なら手動で範囲を調整します。", "料金と送る画像を確認して解析を開始します。", "読み取った内容を明細と見比べてから取引を登録します。"), "AIレシートを開く"),
)

@Composable
private fun SettingsGuide(
    onBack: () -> Unit,
    onBrowseAccounts: (() -> Unit)?,
    onRecord: (() -> Unit)?,
    onPlanning: (() -> Unit)?,
    onReceipt: (() -> Unit)?,
) {
    var selection by rememberSaveable { mutableStateOf<Int?>(null) }
    val back = { if (selection != null) selection = null else onBack() }
    BackHandler(onBack = back)
    val topics = guideTopics.filterIndexed { index, _ -> when (index) {
        3 -> onPlanning != null
        4 -> onReceipt != null
        else -> true
    } }
    val topic = selection?.let { topics.getOrNull(it) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item { SettingsTitle(topic?.title ?: "使い方", back) }
        if (topic == null) {
            items(topics.withIndex().toList(), key = { it.value.title }) { (index, entry) ->
                SettingsGroup { SettingsRow(entry.title, entry.summary) { selection = index } }
            }
        } else {
            item {
                SettingsGroup {
                    topic.instructions.forEachIndexed { index, step ->
                        Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text((index + 1).toString(), color = MaterialTheme.colorScheme.primary)
                            Text(step, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
            val action = when (topic) {
                guideTopics[0] -> onBrowseAccounts
                guideTopics[1] -> onRecord
                guideTopics[3] -> onPlanning
                guideTopics[4] -> onReceipt
                else -> null
            }
            if (action != null && topic.action != null) {
                item { TextButton(onClick = { onBack(); action() }) { Text(topic.action) } }
            }
        }
    }
}

@Composable
fun CategorySettingsScreen(
    state: JSONObject,
    repository: FinanceRepository,
    onChanged: (JSONObject) -> Unit,
    onBack: () -> Unit,
) {
    var kind by rememberSaveable { mutableStateOf("expense") }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var memo by rememberSaveable { mutableStateOf("") }
    var color by rememberSaveable { mutableStateOf("") }
    var hidden by rememberSaveable { mutableStateOf(false) }
    var failed by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val categories = FinanceDomain.categories(state, kind)
    val hiddenIds = state.optJSONArray("hiddenCategoryIds").settingsStrings()
    val hiddenCategories = hiddenIds.map { FinanceDomain.category(state, it) }
        .filter { it.optString("type") == kind && categories.none { category -> category.optString("id") == it.optString("id") } }
    val shownRows = categories.filter { it.optString("id") !in hiddenIds }
    val rows = shownRows + (categories.filter { it.optString("id") in hiddenIds } + hiddenCategories).distinctBy { it.optString("id") }

    fun open(row: JSONObject?) {
        editId = row?.optString("id") ?: ""
        name = row?.optString("name").orEmpty()
        memo = row?.let { FinanceDomain.string(it, "memo") }.orEmpty()
        color = row?.optString("color")?.takeIf(settingsColorPattern::matches) ?: "#0F766E"
        hidden = row?.optString("id")?.let(hiddenIds::contains) == true
        failed = false
    }

    fun save(patch: JSONObject, onSuccess: () -> Unit) {
        if (saving) return
        saving = true
        failed = false
        scope.launch {
            try {
                val updated = withContext(Dispatchers.IO) { repository.saveMetadata(patch, expectedState = state) }
                onChanged(updated)
                onSuccess()
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                failed = true
            } finally {
                saving = false
            }
        }
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            SettingsTitle("カテゴリ", onBack) { TextButton(onClick = { open(null) }, enabled = !saving) { Text("追加") } }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = kind == "expense", onClick = { kind = "expense" }, label = { Text("支出") })
                FilterChip(selected = kind == "income", onClick = { kind = "income" }, label = { Text("収入") })
            }
            if (failed && editId == null) Text("変更を保存できませんでした", color = MaterialTheme.colorScheme.error)
        }
        items(rows, key = { it.optString("id") }) { row ->
            val id = row.optString("id")
            val index = shownRows.indexOf(row)
            SettingsGroup {
                SettingsRow(row.optString("name"), if (id in hiddenIds) "選択リストで非表示" else null) { open(row) }
                if (index >= 0 && shownRows.size > 1) {
                    Row(Modifier.padding(horizontal = 8.dp)) {
                        listOf(-1 to "上へ", 1 to "下へ").forEach { (delta, label) ->
                            TextButton(enabled = !saving && index + delta in shownRows.indices, onClick = {
                                val order = shownRows.map { it.optString("id") }.toMutableList()
                                order.add(index + delta, order.removeAt(index))
                                val allOrders = JSONObject(state.optJSONObject("categoryOrder")?.toString() ?: "{}")
                                allOrders.put(kind, JSONArray(order))
                                save(JSONObject().put("categoryOrder", allOrders)) {}
                            }) { Text(label) }
                        }
                    }
                }
            }
        }
    }

    val editing = editId
    if (editing != null) {
        val existing = rows.find { it.optString("id") == editing }
        val duplicate = rows.any { it.optString("id") != editing && it.optString("name") == name.trim() }
        val valid = name.trim().isNotEmpty() && !duplicate && settingsColorPattern.matches(color)
        AlertDialog(
            onDismissRequest = { if (!saving) editId = null },
            title = { Text(if (existing == null) "カテゴリを追加" else "カテゴリを編集") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(name, { name = it.take(32) }, label = { Text("カテゴリ名") }, singleLine = true,
                        isError = duplicate)
                    if (duplicate) Text("同じ名前のカテゴリがあります", color = MaterialTheme.colorScheme.error)
                    OutlinedTextField(memo, { memo = it.take(100) }, label = { Text("メモ（任意）") })
                    SettingsColors(color) { color = it }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = hidden, onCheckedChange = { hidden = it })
                        Text("選択リストで非表示にする")
                    }
                    if (failed) Text("変更を保存できませんでした", color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(enabled = valid && !saving, onClick = {
                    val id = editing.ifEmpty { "custom_${UUID.randomUUID()}" }
                    val replacement = JSONObject(existing?.toString() ?: "{}").put("id", id).put("type", kind)
                        .put("name", name.trim()).put("color", color)
                    if (memo.isBlank()) replacement.remove("memo") else replacement.put("memo", memo.trim())
                    val customs = FinanceDomain.rows(state, "customCategories")
                    val updated = if (customs.any { it.optString("id") == id }) {
                        customs.map { if (it.optString("id") == id) replacement else it }
                    } else customs + replacement
                    val hiddenAfter = if (hidden) hiddenIds + id else hiddenIds - id
                    save(JSONObject().put("customCategories", JSONArray(updated)).put("hiddenCategoryIds", JSONArray(hiddenAfter))) {
                        editId = null
                    }
                }) { Text("保存") }
            },
            dismissButton = { TextButton(enabled = !saving, onClick = { editId = null }) { Text("キャンセル") } },
        )
    }
}

private val ledgerKinds = listOf("personal" to "個人", "household" to "家庭", "business" to "事業")

@Composable
fun LedgerSettingsScreen(
    state: JSONObject,
    repository: FinanceRepository,
    onChanged: (JSONObject) -> Unit,
    onBack: () -> Unit,
) {
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf("personal") }
    var color by rememberSaveable { mutableStateOf("") }
    var failed by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val ledgers = FinanceDomain.ledgers(state)

    fun open(row: JSONObject?) {
        editId = row?.optString("id") ?: ""
        name = row?.optString("name").orEmpty()
        kind = row?.optString("kind") ?: "personal"
        color = row?.optString("color")?.takeIf(settingsColorPattern::matches).orEmpty()
        failed = false
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item { SettingsTitle("家計グループ", onBack) { TextButton(onClick = { open(null) }, enabled = !saving) { Text("追加") } } }
        items(ledgers, key = { it.optString("id") }) { ledger ->
            val label = ledgerKinds.find { it.first == ledger.optString("kind") }?.second
            val title = ledger.optString("name")
            SettingsGroup { SettingsRow(title, label?.takeUnless { it == title }) { open(ledger) } }
        }
    }

    val editing = editId
    if (editing != null) {
        val existing = ledgers.find { it.optString("id") == editing }
        val valid = name.trim().let { trimmed ->
            trimmed.isNotEmpty() && trimmed != "すべて" &&
                ledgers.none { it.optString("id") != editing && it.optString("name") == trimmed }
        }
        AlertDialog(
            onDismissRequest = { if (!saving) editId = null },
            title = { Text(if (existing == null) "家計グループを追加" else "家計グループを編集") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(name, { name = it.take(40) }, label = { Text("グループ名") }, singleLine = true)
                    if (existing == null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            ledgerKinds.forEach { (id, label) ->
                                FilterChip(selected = kind == id, onClick = { kind = id }, label = { Text(label) })
                            }
                        }
                    }
                    SettingsColors(color) { color = it }
                    if (failed) Text("変更を保存できませんでした", color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(enabled = valid && !saving, onClick = {
                    val id = editing.ifEmpty { "ledger_${UUID.randomUUID()}" }
                    val replacement = JSONObject(existing?.toString() ?: "{}").put("id", id).put("kind", kind).put("name", name.trim())
                    if (color.isNotEmpty()) replacement.put("color", color)
                    val updated = if (existing == null) ledgers + replacement else ledgers.map {
                        if (it.optString("id") == id) replacement else it
                    }
                    saving = true
                    failed = false
                    scope.launch {
                        try {
                            val result = withContext(Dispatchers.IO) {
                                repository.saveMetadata(JSONObject().put("ledgers", JSONArray(updated)), expectedState = state)
                            }
                            onChanged(result)
                            editId = null
                        } catch (error: Exception) {
                            if (error is kotlinx.coroutines.CancellationException) throw error
                            failed = true
                        } finally {
                            saving = false
                        }
                    }
                }) { Text("保存") }
            },
            dismissButton = { TextButton(enabled = !saving, onClick = { editId = null }) { Text("キャンセル") } },
        )
    }
}

private val settingsColorPattern = Regex("#[0-9A-Fa-f]{6}")
private val settingsColors = listOf("#0F766E" to "青緑", "#2563EB" to "青", "#7C3AED" to "紫",
    "#D97706" to "橙", "#BE185D" to "赤紫", "#64748B" to "灰")

@Composable
private fun SettingsColors(value: String, onSelect: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("色", style = MaterialTheme.typography.labelLarge)
        settingsColors.chunked(3).forEach { colors ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                colors.forEach { (color, label) ->
                    val shape = RoundedCornerShape(14.dp)
                    val selected = color.equals(value, ignoreCase = true)
                    val outline = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                    Box(
                        Modifier.weight(1f).heightIn(min = 48.dp).border(if (selected) 2.dp else 1.dp, outline, shape)
                            .selectable(selected = selected, role = Role.RadioButton, onClick = { onSelect(color) })
                            .semantics { contentDescription = label },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.size(20.dp).background(Color(android.graphics.Color.parseColor(color)), RoundedCornerShape(100)))
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsTitle(title: String, onBack: () -> Unit, action: @Composable RowScope.() -> Unit = {}) {
    val shape = RoundedCornerShape(10.dp)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(48.dp).clickable(role = Role.Button, onClick = onBack)
                .semantics { contentDescription = "戻る" },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.size(34.dp).border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
                contentAlignment = Alignment.Center,
            ) {
                Text("←", color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMedium)
            }
        }
        Text(title, Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.headlineSmall)
        action()
    }
}

@Composable
private fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
private fun SettingsSection(title: String) {
    Text(title, Modifier.padding(start = 4.dp, top = 4.dp), style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SettingsCaption(text: String) {
    Text(text, Modifier.padding(horizontal = 4.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SettingsRow(title: String, description: String? = null, value: String? = null, onClick: (() -> Unit)? = null) {
    val click = if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick)
    Row(
        Modifier.fillMaxWidth().then(click).heightIn(min = 58.dp).padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (description != null) Text(description, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (value != null) Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (onClick != null) Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SettingsToggle(title: String, description: String?, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (description != null) Text(description, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = enabled, onCheckedChange = onChange, modifier = Modifier.semantics { contentDescription = title })
    }
}

private fun JSONArray?.settingsStrings(): Set<String> =
    if (this == null) emptySet() else (0 until length()).mapNotNull { optString(it).takeUnless(String::isBlank) }.toSet()
