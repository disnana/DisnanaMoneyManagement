package com.disnana.manechan.nativeapp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.disnana.manechan.nativeapp.lock.DocumentDestination
import com.disnana.manechan.nativeapp.lock.rememberOpenManeDocument
import com.disnana.manechan.nativeapp.data.FinanceConflictException
import com.disnana.manechan.nativeapp.data.FinanceRepository
import com.disnana.manechan.nativeapp.data.MonemyImport
import com.disnana.manechan.nativeapp.data.MonemyImportException
import com.disnana.manechan.nativeapp.data.MonemyPreview
import com.disnana.manechan.nativeapp.data.MonemyRow
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private data class ImportAccount(val id: String, val name: String, val detail: String?)
private data class ImportFile(val rows: List<MonemyRow>, val accounts: List<ImportAccount>)
private data class ImportStatus(val text: String, val error: Boolean = false)

private enum class ImportStep { Picker, Reviewing, Applying }

private val CsvMimeTypes = arrayOf("text/csv", "text/comma-separated-values", "text/plain", "application/csv")

@Composable
internal fun MonemyImportControls(
    repository: FinanceRepository,
    busy: Boolean,
    onBusy: (Boolean) -> Unit,
    onChange: (JSONObject) -> Unit,
    documentDestination: DocumentDestination,
) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var localBusy by remember { mutableStateOf(false) }
    var step by rememberSaveable { mutableStateOf<ImportStep?>(null) }
    var file by remember { mutableStateOf<ImportFile?>(null) }
    var destination by remember { mutableStateOf<ImportAccount?>(null) }
    var preview by remember { mutableStateOf<MonemyPreview?>(null) }
    var stale by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<ImportStatus?>(null) }
    val unavailable = busy || localBusy

    fun reset() {
        file = null
        destination = null
        preview = null
        stale = false
        step = null
    }

    // Saved instance state contains only the step, never the URI, CSV rows, account, or preview.
    LaunchedEffect(Unit) {
        when (step) {
            ImportStep.Applying -> {
                status = ImportStatus("取り込みの結果は取引一覧で確認できます。同じ口座に同じCSVを選び直しても、取り込み済みの明細は重複しません。")
                reset()
            }
            ImportStep.Reviewing -> {
                status = ImportStatus("取り込みの確認を続けるには、CSVをもう一度選んでください。")
                reset()
            }
            else -> Unit
        }
    }

    fun perform(failure: String, operationStep: ImportStep = ImportStep.Reviewing, action: suspend () -> Unit) {
        if (busy || localBusy) return
        localBusy = true
        onBusy(true)
        status = null
        step = operationStep
        scope.launch {
            try {
                action()
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: FinanceConflictException) {
                stale = true
                status = ImportStatus("家計データが変わりました。追加する前にプレビューを更新してください。", error = true)
            } catch (exception: Exception) {
                status = ImportStatus((exception as? MonemyImportException)?.message ?: failure, error = true)
            } finally {
                if (isActive) {
                    step = if (file == null) null else ImportStep.Reviewing
                    localBusy = false
                    onBusy(false)
                }
            }
        }
    }

    fun refreshPreview(account: ImportAccount) {
        val selected = file ?: return
        perform("取り込み先の口座を確認できませんでした。") {
            val next = withContext(Dispatchers.IO) { repository.previewMonemy(selected.rows, account.id) }
            destination = account
            preview = next
            stale = false
        }
    }

    val picker = rememberOpenManeDocument(documentDestination) { uri ->
        if (step == ImportStep.Picker) {
            step = null
            if (uri != null) {
                perform("CSVを読み取れませんでした。ファイルを確認して選び直してください。") {
                    file = withContext(Dispatchers.IO) {
                        val rows = requireNotNull(resolver.openInputStream(uri)).use(MonemyImport::read)
                        ImportFile(rows, destinationAccounts(repository.load()))
                    }
                }
            }
        }
    }

    Card {
        ListItem(
            headlineContent = {
                TextButton(
                    onClick = {
                        reset()
                        status = null
                        step = ImportStep.Picker
                        picker.launch(CsvMimeTypes)
                    },
                    enabled = !unavailable && file == null,
                ) { Text("Monemy CSVから取り込む") }
            },
            supportingContent = { Text("既存データに追加します。UTF-8・整数円の収入と支出に対応しています。") },
        )
        if (file == null) status?.let { ImportMessage(it) }
    }

    val currentFile = file ?: return
    val activePreview = preview
    val activeAccount = destination
    if (activePreview == null || activeAccount == null) {
        var selection by remember(currentFile) { mutableStateOf<ImportAccount?>(null) }
        AlertDialog(
            onDismissRequest = { if (!unavailable) reset() },
            title = { Text("取り込み先の口座") },
            text = {
                LazyColumn(
                    Modifier.heightIn(max = 420.dp).selectableGroup(),
                    contentPadding = PaddingValues(bottom = 4.dp),
                ) {
                    item {
                        Text("CSVには口座情報がありません。ファイル内の取引を、選んだ1口座に追加します。")
                    }
                    status?.let { item { ImportMessage(it) } }
                    items(currentFile.accounts, key = { it.id }) { account ->
                        val selected = account.id == selection?.id
                        ListItem(
                            modifier = Modifier.selectable(selected, enabled = !unavailable, role = Role.RadioButton) {
                                selection = account
                            },
                            leadingContent = { RadioButton(selected = selected, onClick = null, enabled = !unavailable) },
                            headlineContent = { Text(previewText(account.name), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            supportingContent = if (account.detail == null) null else { { Text(account.detail) } },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { selection?.let(::refreshPreview) }, enabled = selection != null && !unavailable) {
                    Text("プレビュー")
                }
            },
            dismissButton = { TextButton(onClick = ::reset, enabled = !unavailable) { Text("キャンセル") } },
        )
    } else {
        AlertDialog(
            onDismissRequest = { if (!unavailable) reset() },
            title = { Text("取り込み内容を確認") },
            text = {
                ImportReview(activeAccount, activePreview, currentFile.rows, status)
            },
            confirmButton = {
                if (stale) {
                    TextButton(onClick = {
                        // A stale destination may have changed or disappeared. Reopen the account choices.
                        perform("円建ての口座を確認できませんでした。") {
                            file = withContext(Dispatchers.IO) {
                                currentFile.copy(accounts = destinationAccounts(repository.load()))
                            }
                            destination = null
                            preview = null
                            stale = false
                        }
                    }, enabled = !unavailable) { Text("確認し直す") }
                } else if (activePreview.added > 0) {
                    TextButton(onClick = {
                        perform("取り込めませんでした。取引を確認してからもう一度お試しください。", ImportStep.Applying) {
                            val state = withContext(Dispatchers.IO) { repository.applyMonemy(activePreview) }
                            reset()
                            onChange(state)
                            status = ImportStatus("${activePreview.added}件を追加しました。取り込み済み ${activePreview.duplicates}件")
                        }
                    }, enabled = !unavailable) { Text("${activePreview.added}件を追加") }
                }
            },
            dismissButton = {
                TextButton(onClick = ::reset, enabled = !unavailable) { Text(if (activePreview.added == 0) "閉じる" else "キャンセル") }
            },
        )
    }
}

@Composable
private fun ImportReview(account: ImportAccount, preview: MonemyPreview, rows: List<MonemyRow>, status: ImportStatus?) {
    val yen = remember { NumberFormat.getIntegerInstance(Locale.JAPAN) }
    Column(
        Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("取り込み先 ${previewText(account.name)}", style = MaterialTheme.typography.titleSmall)
        Text("追加 ${preview.added}件 · 取り込み済み ${preview.duplicates}件")
        Text("収入 ${yen.format(preview.income)}円 · 支出 ${yen.format(preview.expense)}円")
        val from = preview.startDate
        val until = preview.endDate
        if (from != null && until != null) Text("期間 $from ～ $until")
        if (preview.added == 0) Text("この口座に追加できる新しい取引はありません。")
        HorizontalDivider()
        for (row in rows.take(3)) {
            val title = row.title.ifEmpty { row.category.ifEmpty { "Monemy取引" } }
            Text("${row.date} ${previewText(title)}", maxLines = 2, overflow = TextOverflow.Ellipsis)
            val type = if (row.type == "income") "収入" else "支出"
            Text(
                "$type ${yen.format(row.amount)}円 · ${previewText(row.category.ifEmpty { "未分類" })}",
                style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (row.memo.isNotEmpty()) Text(
                previewText(row.memo), style = MaterialTheme.typography.bodySmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        HorizontalDivider()
        Text(
            "初期残高は変更しません。すでに履歴を含む残高を設定していると、二重計上になります。振替や返金は推定しません。",
            style = MaterialTheme.typography.bodySmall,
        )
        status?.let { ImportMessage(it) }
    }
}

@Composable
private fun ImportMessage(status: ImportStatus) {
    Text(
        status.text,
        modifier = Modifier.semantics { liveRegion = if (status.error) LiveRegionMode.Assertive else LiveRegionMode.Polite },
        color = if (status.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
    )
}

private fun previewText(value: String): String {
    if (value.length <= 120) return value
    var prefix = value.take(120)
    if (prefix.last().isHighSurrogate()) prefix = prefix.dropLast(1)
    return "$prefix…"
}

private fun destinationAccounts(state: JSONObject): List<ImportAccount> {
    val accounts = MonemyImport.eligibleAccounts(state)
    if (accounts.isEmpty()) throw MonemyImportException("先に円建ての口座を作成してください。")
    return accounts.map { account ->
        val detail = when (account.optString("usageScope")) {
            "business" -> "事業"
            "personal" -> "個人"
            else -> null
        }
        ImportAccount(account.getString("id"), account.getString("name"), detail)
    }
}
