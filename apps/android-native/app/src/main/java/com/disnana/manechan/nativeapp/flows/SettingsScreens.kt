package com.disnana.manechan.nativeapp.flows

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.disnana.manechan.nativeapp.R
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
    state: JSONObject,
    onBack: () -> Unit,
    appearance: String,
    onAppearanceChange: (String) -> Unit,
    onAccountSettings: (() -> Unit)? = null,
    onDataManagement: (() -> Unit)? = null,
    onAttachmentCompression: (() -> Unit)? = null,
    onAppIcon: (() -> Unit)? = null,
    onCategories: (() -> Unit)? = null,
    onLedgers: (() -> Unit)? = null,
    onAdvances: (() -> Unit)? = null,
    onTax: (() -> Unit)? = null,
    reduceMotion: Boolean = false,
    onReduceMotionChange: ((Boolean) -> Unit)? = null,
    haptics: Boolean = true,
    onHapticsChange: ((Boolean) -> Unit)? = null,
    lockEnabled: Boolean = false,
    lockBusy: Boolean = false,
    onLockChange: ((Boolean) -> Unit)? = null,
    accountStatus: String? = null,
    buildCommit: String? = null,
) {
    val context = LocalContext.current
    var showGuide by rememberSaveable { mutableStateOf(false) }
    if (showGuide) {
        NativeGuide(review = true, onClose = { showGuide = false })
        return
    }
    val pendingTotal = remember(state) {
        FinanceDomain.rows(state, "transactions").asSequence()
            .filter(::isPendingAdvance).sumOf { it.optDouble("amount", 0.0) }
    }

    fun openExternal(url: String) {
        runCatching {
            context.startActivity(Intent(if (url.startsWith("mailto:")) Intent.ACTION_SENDTO else Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            Toast.makeText(context, "リンクを開けませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    Column(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxWidth().zIndex(1f).background(MaterialTheme.colorScheme.background).padding(horizontal = 16.dp),
        ) {
            SettingsTitle("設定", onBack)
        }
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 48.dp),
            modifier = Modifier.fillMaxWidth().weight(1f).clipToBounds(),
        ) {
            if (onAccountSettings != null) {
                item { SettingsSection("アカウント") }
                item {
                    SettingsGroup {
                        SettingsRow("Googleアカウント", value = accountStatus, icon = R.drawable.settings_account_circle,
                            onClick = onAccountSettings)
                    }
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
                    if (onLockChange != null) {
                        SettingsToggle("アプリのロック", "起動時に顔認証・パスコードで開く",
                            lockEnabled, onLockChange, interactive = !lockBusy)
                    }
                    SettingsRow("使い方", "目的から機能の場所を探す", icon = R.drawable.settings_help_outline) { showGuide = true }
                }
            }
            if (onCategories != null || onLedgers != null || onAdvances != null || onTax != null) {
                item { SettingsSection("事業・精算") }
                item {
                    SettingsGroup {
                        if (onCategories != null) SettingsRow("カテゴリ", "名前・アイコン・色を設定",
                            icon = R.drawable.guide_label, onClick = onCategories)
                        if (onLedgers != null) SettingsRow("家計グループ", "個人・家庭・事業などを管理",
                            icon = R.drawable.settings_folder, onClick = onLedgers)
                        if (onAdvances != null) SettingsRow("立て替え", "あとで回収する支払い",
                            value = pendingTotal.takeIf { it > 0 }?.let(::yen), icon = R.drawable.settings_undo, onClick = onAdvances)
                        if (onTax != null) SettingsRow("確定申告の準備", "収入・経費・源泉徴収・CSV",
                            icon = R.drawable.settings_description, onClick = onTax)
                    }
                }
            }
            if (onDataManagement != null || onAttachmentCompression != null) {
                item {
                    SettingsGroup {
                        if (onDataManagement != null) SettingsRow("データ管理", "初期化・サンプルデータ",
                            icon = R.drawable.settings_storage, onClick = onDataManagement)
                        if (onAttachmentCompression != null) SettingsRow("添付画像の圧縮", "保存形式とJPEGの圧縮を設定",
                            onClick = onAttachmentCompression)
                    }
                }
            }

            item {
                SettingsSection("外観")
                FinanceSegment(appearances, appearance, onSelect = onAppearanceChange)
                SettingsCaption("「自動」は端末の設定に合わせます。")
            }

            if (onAppIcon != null) {
                item {
                    SettingsGroup {
                        SettingsRow("アプリアイコン", icon = R.drawable.settings_apps, onClick = onAppIcon)
                    }
                }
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
}

@Composable
internal fun AccountSettingsScreen(onBack: () -> Unit) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item { SettingsTitle("アカウント", onBack) }
        item { SettingsCaption("Googleログインは、認証先を設定したAndroidのテストビルドで使えます。") }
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
    var menuId by remember { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var failed by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val shownRows = remember(state, kind) { FinanceDomain.categories(state, kind) }
    val hiddenIds = remember(state) { state.optJSONArray("hiddenCategoryIds").settingsStrings() }
    val hiddenCategories = remember(state, kind) {
        hiddenIds.map { FinanceDomain.category(state, it) }.filter { it.optString("type") == kind }
    }

    fun open(row: JSONObject?) {
        editId = row?.optString("id") ?: ""
        name = row?.optString("name").orEmpty()
        memo = row?.let { FinanceDomain.string(it, "memo") }.orEmpty()
        color = row?.optString("color")?.takeIf(settingsColorPattern::matches) ?: "#0F766E"
        failed = false
    }

    fun save(onSuccess: () -> Unit = {}, write: () -> JSONObject) {
        if (saving) return
        saving = true
        failed = false
        scope.launch {
            try {
                val updated = withContext(Dispatchers.IO) { write() }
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

    fun saveVisibility(ids: Set<String>) {
        save { repository.saveMetadata(JSONObject().put("hiddenCategoryIds", JSONArray(ids)), expectedState = state) }
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            SettingsTitle("カテゴリ管理", onBack) { TextButton(onClick = { open(null) }, enabled = !saving) { Text("追加") } }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = kind == "expense", onClick = { kind = "expense" }, enabled = !saving, label = { Text("支出") })
                FilterChip(selected = kind == "income", onClick = { kind = "income" }, enabled = !saving, label = { Text("収入") })
            }
            if (failed && editId == null) Text("変更を保存できませんでした", color = MaterialTheme.colorScheme.error)
            if (shownRows.size > 1) SettingsCaption("左のつまみを長押しして並べ替え")
            if (shownRows.isEmpty()) SettingsCaption("表示中のカテゴリはありません")
        }
        item {
            FinanceOrderList(
                items = shownRows,
                itemId = { it.optString("id") },
                itemLabel = { it.optString("name") },
                enabled = !saving,
                onMove = { from, to ->
                    val categoryType = kind
                    val order = shownRows.map { it.optString("id") }.toMutableList()
                    order.add(to, order.removeAt(from))
                    save { repository.setCategoryOrder(categoryType, order, state) }
                },
            ) { row ->
                val id = row.optString("id")
                Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        SettingsRow(row.optString("name"), FinanceDomain.string(row, "memo"), showChevron = false,
                            onClick = if (saving) null else ({ open(row) }))
                    }
                    Box {
                        IconButton(onClick = { menuId = id }, enabled = !saving) {
                            Icon(Icons.Default.MoreVert, contentDescription = "${row.optString("name")}のメニュー")
                        }
                        DropdownMenu(expanded = menuId == id, onDismissRequest = { menuId = null }) {
                            DropdownMenuItem(text = { Text("編集") }, onClick = { menuId = null; open(row) })
                            DropdownMenuItem(
                                text = { Text("削除", color = MaterialTheme.colorScheme.error) },
                                onClick = { menuId = null; deleteId = id },
                            )
                        }
                    }
                }
            }
        }
        if (hiddenCategories.isNotEmpty()) {
            item { SettingsSection("削除したカテゴリ") }
            item {
                SettingsGroup {
                    hiddenCategories.forEach { row ->
                        val id = row.optString("id")
                        SettingsRow(row.optString("name"), value = "復元", showChevron = false, onClick = if (saving) null else ({
                            saveVisibility(hiddenIds - id)
                        }))
                    }
                }
            }
        }
    }

    val deleted = shownRows.find { it.optString("id") == deleteId }
    if (deleted != null) {
        FinanceConfirm(
            "カテゴリを削除しますか？",
            "「${deleted.optString("name")}」\n過去の取引にはカテゴリ名が残ります。",
            onCancel = { deleteId = null },
            onConfirm = {
                deleteId = null
                saveVisibility(hiddenIds + deleted.optString("id"))
            },
        )
    }

    val editing = editId
    if (editing != null) {
        val existing = shownRows.find { it.optString("id") == editing }
        val duplicate = (shownRows + hiddenCategories).any { it.optString("id") != editing && it.optString("name") == name.trim() }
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
                    save(onSuccess = { editId = null }) {
                        val patch = JSONObject().put("customCategories", JSONArray(updated)).put("hiddenCategoryIds", JSONArray(hiddenIds))
                        repository.saveMetadata(patch, expectedState = state)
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
    onDeleted: (String, String, JSONObject) -> Unit,
    reduceMotion: Boolean = false,
) {
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf("personal") }
    var icon by rememberSaveable { mutableStateOf<String?>(null) }
    var color by rememberSaveable { mutableStateOf("") }
    var appearancePicker by rememberSaveable { mutableStateOf<String?>(null) }
    var failed by rememberSaveable { mutableStateOf(false) }
    var choosingDestination by rememberSaveable { mutableStateOf(false) }
    var deletionSourceId by rememberSaveable { mutableStateOf<String?>(null) }
    var destinationId by rememberSaveable { mutableStateOf<String?>(null) }
    var revealedLedgerId by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val ledgers = remember(state) { FinanceDomain.orderedLedgers(state) }
    BackHandler(enabled = saving) {}

    fun open(row: JSONObject?) {
        revealedLedgerId = null
        deletionSourceId = null
        editId = row?.optString("id") ?: ""
        name = row?.optString("name").orEmpty()
        kind = row?.optString("kind") ?: "personal"
        icon = row?.let { FinanceDomain.string(it, "icon") }
        color = row?.optString("color")?.takeIf(settingsColorPattern::matches).orEmpty()
        appearancePicker = null
        choosingDestination = false
        destinationId = null
        failed = false
    }

    fun beginDelete(ledgerId: String) {
        revealedLedgerId = null
        deletionSourceId = ledgerId
        choosingDestination = true
        failed = false
    }

    LazyColumn(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            SettingsTitle("家計グループ", { if (!saving) onBack() }) {
                TextButton(onClick = { open(null) }, enabled = !saving) { Text("追加") }
            }
            Spacer(Modifier.height(8.dp))
            if (failed && editId == null) {
                Text("変更を保存できませんでした", color = MaterialTheme.colorScheme.error)
            }
        }
        itemsIndexed(ledgers, key = { _, it -> it.optString("id") }) { index, ledger ->
            val id = ledger.optString("id")
            val label = ledgerKinds.find { it.first == ledger.optString("kind") }?.second
            val top = if (index == 0) 20.dp else 0.dp
            val bottom = if (index == ledgers.lastIndex) 20.dp else 0.dp
            LedgerSettingsRow(ledger, label, RoundedCornerShape(top, top, bottom, bottom),
                separated = index > 0, expanded = revealedLedgerId == id, enabled = !saving,
                reduceMotion = reduceMotion,
                onExpanded = { expanded ->
                    if (expanded) revealedLedgerId = id else if (revealedLedgerId == id) revealedLedgerId = null
                }, onClick = { open(ledger) },
                onDelete = if (ledgers.size > 1) ({ beginDelete(id) }) else null)
        }
    }

    val editing = editId
    val selectedSymbol = ledgerSymbol(kind, icon)
    val selectedColor = ledgerColors.firstOrNull { (id, _) -> id.equals(color, ignoreCase = true) }?.first ?: color
    if (editing != null && !choosingDestination && destinationId == null && appearancePicker == null) {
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
                    val tint = ledgerColor(color) ?: MaterialTheme.colorScheme.primary
                    OutlinedTextField(
                        name, { name = it.take(40) }, label = { Text("グループ名") }, singleLine = true,
                        leadingIcon = { LedgerIcon(selectedSymbol, tint, Modifier.size(20.dp)) },
                    )
                    if (existing == null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            ledgerKinds.forEach { (id, label) ->
                                FilterChip(selected = kind == id, onClick = { kind = id }, label = { Text(label) })
                            }
                        }
                    }
                    SettingsRow(
                        "アイコン", value = selectedSymbol.label,
                        leading = { LedgerIcon(selectedSymbol, tint, Modifier.size(20.dp)) },
                    ) { appearancePicker = "icon" }
                    SettingsRow(
                        "色", value = ledgerColors.firstOrNull { it.first == selectedColor }?.second ?: "カスタム",
                        leading = { LedgerColorDot(color) },
                    ) { appearancePicker = "color" }
                    if (existing != null && ledgers.size > 1) {
                        TextButton(enabled = !saving, onClick = { beginDelete(existing.getString("id")) }) {
                            Text("グループを削除", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    if (failed) Text("変更を保存できませんでした", color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(enabled = valid && !saving, onClick = {
                    val id = editing.ifEmpty { "ledger_${UUID.randomUUID()}" }
                    val replacement = JSONObject(existing?.toString() ?: "{}").put("id", id).put("kind", kind).put("name", name.trim())
                    if (icon != null || existing?.has("icon") == true) replacement.put("icon", icon ?: JSONObject.NULL)
                    if (color.isNotEmpty() || existing?.has("color") == true) {
                        replacement.put("color", color.takeIf(String::isNotEmpty) ?: JSONObject.NULL)
                    }
                    saving = true
                    failed = false
                    scope.launch {
                        try {
                            val result = withContext(Dispatchers.IO) {
                                if (existing == null) repository.saveMetadata(
                                    JSONObject().put("ledgers", JSONArray(FinanceDomain.ledgers(state) + replacement)), expectedState = state,
                                )
                                else repository.updateLedger(id, replacement, state)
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
    when (appearancePicker) {
        "icon" -> FinanceChoices(
            "アイコン", LedgerSymbol.entries.map { it.id to it.label }, selectedSymbol.id,
            onClose = { appearancePicker = null },
            leading = { id ->
                LedgerIcon(ledgerSymbol(kind, id), ledgerColor(color) ?: MaterialTheme.colorScheme.primary, Modifier.size(20.dp))
            },
        ) { icon = it }
        "color" -> FinanceChoices(
            "色", ledgerColors, selectedColor, onClose = { appearancePicker = null },
            leading = { LedgerColorDot(it) },
        ) { color = it }
    }
    val source = ledgers.firstOrNull { it.optString("id") == deletionSourceId }
    val destination = ledgers.firstOrNull { it.optString("id") == destinationId }
    if (source != null && choosingDestination) {
        FinanceChoices(
            "口座と記録の移動先",
            ledgers.filter { it !== source }.map { it.getString("id") to it.getString("name") },
            "",
            onClose = {
                choosingDestination = false
                if (destinationId == null) deletionSourceId = null
            },
            onSelect = {
                choosingDestination = false
                destinationId = it
            },
        )
    }
    if (source != null && destination != null) {
        FinanceConfirm(
            "家計グループを削除しますか？",
            "「${source.getString("name")}」の口座と記録は「${destination.getString("name")}」に移動します。",
            busy = saving,
            onCancel = {
                if (!saving) {
                    destinationId = null
                    deletionSourceId = null
                }
            },
            onConfirm = {
                if (!saving) {
                    val sourceId = source.getString("id")
                    val targetId = destination.getString("id")
                    saving = true
                    failed = false
                    scope.launch {
                        try {
                            val result = withContext(Dispatchers.IO) {
                                repository.deleteLedger(sourceId, targetId, state)
                            }
                            onDeleted(sourceId, targetId, result)
                            editId = null
                        } catch (error: Exception) {
                            if (error is kotlinx.coroutines.CancellationException) throw error
                            failed = true
                        } finally {
                            destinationId = null
                            deletionSourceId = null
                            saving = false
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun LedgerSettingsRow(
    ledger: JSONObject,
    kind: String?,
    shape: RoundedCornerShape,
    separated: Boolean,
    expanded: Boolean,
    enabled: Boolean,
    reduceMotion: Boolean,
    onExpanded: (Boolean) -> Unit,
    onClick: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    val palette = MaterialTheme.colorScheme
    val name = ledger.getString("name")
    val tint = ledgerColor(FinanceDomain.string(ledger, "color")) ?: palette.primary
    val actionWidth = 76.dp
    val (widthPx, thresholdPx) = with(LocalDensity.current) { actionWidth.toPx() to 36.dp.toPx() }
    var dragOffset by remember { mutableStateOf<Float?>(null) }
    val isExpanded by rememberUpdatedState(expanded)
    val updateExpanded by rememberUpdatedState(onExpanded)
    val translation by animateFloatAsState(
        targetValue = dragOffset ?: if (expanded) -widthPx else 0f,
        animationSpec = if (reduceMotion || dragOffset != null) snap() else tween(160),
        label = "LedgerDeleteReveal",
    )
    val swipe = if (enabled && onDelete != null) Modifier.pointerInput(widthPx, thresholdPx) {
        detectHorizontalDragGestures(
            onDragStart = { dragOffset = if (isExpanded) -widthPx else 0f },
            onDragEnd = {
                updateExpanded((dragOffset ?: 0f) <= -thresholdPx)
                dragOffset = null
            },
            onDragCancel = { dragOffset = null },
        ) { change, amount ->
            change.consume()
            dragOffset = ((dragOffset ?: 0f) + amount).coerceIn(-widthPx, 0f)
        }
    } else Modifier
    Column(Modifier.fillMaxWidth().clip(shape).background(palette.surface)) {
        if (separated && palette.background.luminance() < 0.5f) {
            HorizontalDivider(Modifier.padding(start = 16.dp), thickness = Dp.Hairline, color = palette.outlineVariant)
        }
        Box(Modifier.fillMaxWidth().clipToBounds()) {
            if (onDelete != null && (expanded || dragOffset != null || translation < 0f)) {
                Box(
                    Modifier.matchParentSize().background(Color(0xFFB91C1C)),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Column(Modifier.width(actionWidth).fillMaxHeight().clickable(
                        enabled = enabled && expanded, role = Role.Button, onClick = onDelete,
                    ).semantics { contentDescription = "${name}を削除" },
                        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        FinanceGlyph(Glyph.Delete, Color.White, Modifier.size(19.dp))
                        Text("削除", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Row(Modifier.fillMaxWidth().graphicsLayer { translationX = translation }.background(palette.surface)
                .then(swipe).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .semantics {
                    if (enabled && onDelete != null) customActions = listOf(CustomAccessibilityAction("${name}を削除") {
                        onDelete()
                        true
                    })
                }.heightIn(min = 58.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(34.dp).background(tint.copy(alpha = 0.14f), CircleShape),
                    contentAlignment = Alignment.Center) {
                    LedgerIcon(ledger, Modifier.size(16.3.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(name, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    if (kind != null && kind != name) Text(kind, fontSize = 12.sp, color = palette.onSurfaceVariant)
                }
                Icon(painterResource(R.drawable.guide_chevron_right), contentDescription = null,
                    modifier = Modifier.size(17.dp), tint = palette.onSurfaceVariant)
            }
        }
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
private fun LedgerColorDot(value: String) {
    Box(Modifier.size(20.dp).background(ledgerColor(value) ?: MaterialTheme.colorScheme.primary, RoundedCornerShape(100)))
}

@Composable
internal fun SettingsTitle(title: String, onBack: () -> Unit, action: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        ManeBackButton(onBack)
        Text(title, Modifier.weight(1f).padding(start = 8.dp), fontSize = 20.sp, fontWeight = FontWeight.Medium)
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
    Text(title, Modifier.padding(start = 4.dp), fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface)
}

@Composable
private fun SettingsCaption(text: String) {
    Text(text, Modifier.padding(horizontal = 4.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SettingsRow(
    title: String, description: String? = null, value: String? = null,
    leading: (@Composable () -> Unit)? = null, icon: Int? = null, showChevron: Boolean = true, onClick: (() -> Unit)? = null,
) {
    val palette = MaterialTheme.colorScheme
    val click = if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick)
    Row(
        Modifier.fillMaxWidth().then(click).heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke()
        if (icon != null) {
            Box(Modifier.size(40.dp).background(palette.primary.copy(alpha = 36f / 255f), CircleShape),
                contentAlignment = Alignment.Center) {
                Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(19.2.dp), tint = palette.primary)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 2,
                overflow = TextOverflow.Ellipsis)
            if (description != null) Text(description, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, color = palette.onSurfaceVariant)
        }
        if (value != null) Text(value, fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, color = palette.onSurface)
        if (onClick != null && showChevron) {
            Icon(painterResource(R.drawable.guide_chevron_right), contentDescription = null,
                modifier = Modifier.size(14.dp), tint = palette.onSurfaceVariant)
        }
    }
}

@Composable
private fun SettingsToggle(
    title: String, description: String?, enabled: Boolean, onChange: (Boolean) -> Unit, interactive: Boolean = true,
) {
    val palette = MaterialTheme.colorScheme
    val outline = !enabled && palette.background.luminance() < 0.5f
    Row(
        Modifier.fillMaxWidth().toggleable(enabled, enabled = interactive, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
            if (description != null) Text(description, fontSize = 13.sp, lineHeight = 17.sp, color = palette.onSurfaceVariant)
        }
        Box(
            Modifier.size(width = 48.dp, height = 28.dp)
                .background(if (enabled) palette.primary else palette.surfaceVariant, CircleShape)
                .then(if (outline) Modifier.border(1.dp, palette.outline, CircleShape) else Modifier)
                .padding(3.dp),
            contentAlignment = if (enabled) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            val thumb = when {
                enabled -> palette.onPrimary
                outline -> palette.onSurfaceVariant
                else -> palette.surface
            }
            Box(Modifier.size(22.dp).background(thumb, CircleShape))
        }
    }
}

private fun JSONArray?.settingsStrings(): Set<String> =
    if (this == null) emptySet() else (0 until length()).mapNotNull { optString(it).takeUnless(String::isBlank) }.toSet()
