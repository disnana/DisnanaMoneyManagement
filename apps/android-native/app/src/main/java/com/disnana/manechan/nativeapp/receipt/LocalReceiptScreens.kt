package com.disnana.manechan.nativeapp.receipt

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.disnana.manechan.nativeapp.flows.FinanceToolbar
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val savedDateFormat = DateTimeFormatter.ofPattern("uuuu/MM/dd HH:mm", Locale.JAPAN)
    .withZone(ZoneId.of("Asia/Tokyo"))

@Composable
internal fun LocalReceiptHistoryScreen(
    store: LocalReceiptResultStore,
    revision: Int,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
) {
    var entries by remember(store) { mutableStateOf<List<LocalReceiptSummary>?>(null) }
    var error by remember(store) { mutableStateOf(false) }
    var retry by remember(store) { mutableIntStateOf(0) }
    LaunchedEffect(store, retry, revision) {
        error = false
        entries = null
        try {
            entries = withContext(Dispatchers.IO) { store.list() }
        } catch (_: IOException) {
            error = true
        }
    }

    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize()) {
        FinanceToolbar("端末に保存した結果", onBack)
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 32.dp),
        ) {
            val saved = entries
            when {
                error -> item {
                    LocalReceiptError("端末に保存した履歴を読み込めませんでした。")
                    TextButton(onClick = { retry++ }) { Text("もう一度読み込む") }
                }
                saved == null -> item { CircularProgressIndicator() }
                saved.isEmpty() -> item {
                    ReceiptSection {
                        ReceiptCopy("保存した結果は、サーバーの受信期間を過ぎてもオフラインで確認できます。")
                        ReceiptHeading("保存した結果はありません")
                    }
                }
                else -> {
                    item {
                        Text(
                            "保存した結果は、サーバーの受信期間を過ぎてもオフラインで確認できます。",
                            Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    items(saved, key = { it.id }) { entry ->
                        val merchant = entry.merchant
                        val title = when {
                            merchant == null -> "読み取り結果"
                            entry.documentCount > 1 -> "$merchant ほか"
                            else -> merchant
                        }
                        ListItem(
                            modifier = Modifier.clickable(role = Role.Button) { onOpen(entry.id) },
                            headlineContent = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            supportingContent = {
                                Text(
                                    "${savedDateFormat.format(Instant.ofEpochMilli(entry.savedAt))} · " +
                                        "書類 ${entry.documentCount}件 · ${historyStatus(entry.state)}",
                                )
                            },
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

@Composable
internal fun LocalReceiptJobScreen(
    store: LocalReceiptResultStore,
    destination: LocalReceiptDestination.Result,
    accountId: String,
    finance: ReceiptFinanceTarget?,
    onOpenDocument: (ReceiptDocumentSelection) -> Unit,
    onBack: () -> Unit,
) {
    val id = destination.id
    val selection = destination.document
    val scrollStates = rememberSaveableStateHolder()
    var result by remember(store, id) { mutableStateOf<ReceiptJob?>(null) }
    var loading by remember(store, id) { mutableStateOf(true) }
    var busy by remember(store, id) { mutableStateOf(false) }
    var loadError by remember(store, id) { mutableStateOf(false) }
    var retry by remember(store, id) { mutableIntStateOf(0) }
    var deletionError by remember(store, id) { mutableStateOf(false) }
    var confirmDelete by remember(store, id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(store, id, retry) {
        loading = true
        loadError = false
        try {
            result = withContext(Dispatchers.IO) { store.read(id) }
        } catch (_: IOException) {
            loadError = true
        } finally {
            loading = false
        }
    }

    BackHandler { if (!busy) onBack() }
    val pageKey = selection?.let { "document-${it.groupId}-${it.index}" } ?: "result"
    scrollStates.SaveableStateProvider(pageKey) {
        ReceiptPage(if (selection == null) "解析状況" else "書類の読み取り結果", onBack = { if (!busy) onBack() }) {
            val saved = result
            when {
                loading -> CircularProgressIndicator()
                loadError -> ReceiptSection {
                    LocalReceiptError("端末に保存した結果を読み込めませんでした。")
                    ReceiptSecondaryAction("もう一度読み込む", !busy) { retry++ }
                }
                saved == null -> ReceiptSection {
                    ReceiptHeading("端末の結果を読み込めません")
                    ReceiptCopy("この結果は端末に見つかりませんでした。")
                }
                selection == null -> {
                    LocalReceiptStatus(saved)
                    LocalReceiptDocumentList(saved, enabled = !busy, onOpen = onOpenDocument)
                    ReceiptSecondaryAction("この結果を端末から削除", !busy) { confirmDelete = true }
                }
                selection.resolve(saved) == null -> Text("この書類は端末に見つかりませんでした。")
                else -> {
                    ReceiptCopy("支出を登録する前に、元の書類と見比べてください。")
                    ReceiptJobReview(saved, accountId, finance, busy, selectedDocument = selection) { busy = it }
                }
            }
            if (deletionError && selection == null) LocalReceiptError("端末から結果を削除できませんでした。")
        }
    }

    if (confirmDelete && selection == null) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("端末の解析結果を削除しますか？") },
        text = { Text("登録した支出は家計簿に残ります。") },
        confirmButton = {
            TextButton(onClick = {
                confirmDelete = false
                if (busy) return@TextButton
                busy = true
                deletionError = false
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { store.delete(id) }
                        onBack()
                    } catch (_: IOException) {
                        deletionError = true
                    } finally { busy = false }
                }
            }) { Text("削除する") }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("戻る") } },
    )
}

@Composable
private fun LocalReceiptStatus(job: ReceiptJob) = ReceiptSection {
    ReceiptHeading(historyStatus(job.state))
    val final = job.finalCredit?.let(::receiptCredits) ?: "精算待ち"
    ReceiptCopy("最大 ${receiptCredits(job.maximumCredit)}　確定 $final")
    job.mode?.let { ReceiptCopy("解析モード ${it.title}") }
    if (!job.state.terminal) job.deadline?.let {
        ReceiptCopy("処理期限 ${savedDateFormat.format(it)}（日本時間）")
    }
    ReceiptCopy("端末に保存済み")
    if (job.resultExpired) LocalReceiptError("解析結果の受信期限を過ぎました。")
}

@Composable
private fun LocalReceiptDocumentList(job: ReceiptJob, enabled: Boolean, onOpen: (ReceiptDocumentSelection) -> Unit) {
    for ((groupIndex, group) in job.groups.withIndex()) {
        ReceiptSection {
            ReceiptHeading("書類 ${groupIndex + 1}")
            val documents = group.documents.orEmpty()
            when {
                job.resultExpired -> ReceiptCopy("受信期限切れ")
                documents.isEmpty() -> ReceiptCopy(historyStatus(group.state))
                else -> for ((index, document) in documents.withIndex()) {
                    val status = receiptDocumentStatus(document.status)
                    val title = document.merchant?.takeIf(String::isNotBlank) ?: documentTypeName(document.documentType)
                    val amount = document.totalMinor?.let { receiptAmount(document.currency, it) }
                    LocalReceiptDocumentRow(title, listOfNotNull(status, document.date, amount).joinToString(" · "), enabled) {
                        onOpen(ReceiptDocumentSelection(group.id, index))
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalReceiptDocumentRow(title: String, detail: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick, enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).semantics { role = Role.Button },
        shape = RoundedCornerShape(12.dp), color = colors.background,
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(detail, fontSize = 13.sp, color = colors.onSurfaceVariant)
            }
            Text("›", Modifier.clearAndSetSemantics {}, fontSize = 22.sp, color = colors.onSurfaceVariant)
        }
    }
}

internal fun documentTypeName(type: String): String = when (type) {
    "itemized_receipt" -> "レシート"
    "payment_receipt" -> "領収書"
    "invoice" -> "請求書"
    "card_sales_slip" -> "カード売上票"
    "atm_statement" -> "ATM明細"
    "other" -> "対象外の書類"
    "unknown" -> "種類不明"
    else -> "読み取り結果"
}

internal fun receiptDocumentStatus(status: ReceiptDocumentStatus) = when (status) {
    ReceiptDocumentStatus.Success -> "読み取り完了"
    ReceiptDocumentStatus.Partial -> "一部を読み取り"
    ReceiptDocumentStatus.OutOfScope -> "対象外"
    ReceiptDocumentStatus.Unreadable -> "読み取り不可"
}

@Composable
private fun LocalReceiptError(message: String) = Text(
    message, color = MaterialTheme.colorScheme.error,
    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
)

private fun historyStatus(state: ReceiptJobState): String = when (state) {
    ReceiptJobState.QUEUED -> "受付済み"
    ReceiptJobState.CLAIMED -> "準備中"
    ReceiptJobState.SUBMITTING -> "解析を開始中"
    ReceiptJobState.SUBMISSION_UNKNOWN -> "解析先の受付を確認中"
    ReceiptJobState.PROCESSING -> "解析中"
    ReceiptJobState.SETTLING -> "CRを精算中"
    ReceiptJobState.COMPLETED -> "解析完了"
    ReceiptJobState.PARTIAL -> "一部の解析が完了"
    ReceiptJobState.FAILED -> "解析に失敗"
    ReceiptJobState.CANCELLED -> "取り消し済み"
    ReceiptJobState.EXPIRED -> "受付期限切れ"
}
