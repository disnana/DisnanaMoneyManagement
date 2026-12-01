package com.disnana.manechan.nativeapp.receipt

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
internal fun LocalReceiptHistoryScreen(store: LocalReceiptResultStore, onBack: () -> Unit, onOpen: (String) -> Unit) {
    var entries by remember(store) { mutableStateOf<List<LocalReceiptSummary>?>(null) }
    var error by remember(store) { mutableStateOf(false) }
    var retry by remember(store) { mutableIntStateOf(0) }
    LaunchedEffect(store, retry) {
        error = false
        entries = null
        try {
            entries = withContext(Dispatchers.IO) { store.list() }
        } catch (_: IOException) {
            error = true
        }
    }

    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Column(
            Modifier.padding(vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("端末に保存した結果", style = MaterialTheme.typography.headlineMedium)
            OutlinedButton(onClick = onBack) { Text("戻る") }
        }
        val saved = entries
        when {
            error -> {
                LocalReceiptError("端末に保存した履歴を読み込めませんでした。")
                TextButton(onClick = { retry++ }) { Text("もう一度読み込む") }
            }
            saved == null -> CircularProgressIndicator()
            saved.isEmpty() -> Text("保存した結果はありません。")
            else -> LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) {
                item {
                    Text(
                        "保存した結果はオフラインでも確認できます。",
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

@Composable
internal fun LocalReceiptJobScreen(
    store: LocalReceiptResultStore, id: String, accountId: String, finance: ReceiptFinanceTarget?, onBack: () -> Unit,
) {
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
    ReceiptPage("解析結果") {
        OutlinedButton(onClick = onBack, enabled = !busy) { Text("履歴に戻る") }
        val saved = result
        when {
            loading -> CircularProgressIndicator()
            loadError -> {
                LocalReceiptError("端末に保存した結果を読み込めませんでした。")
                TextButton(onClick = { retry++ }) { Text("もう一度読み込む") }
            }
            saved == null -> Text("この結果は端末に見つかりませんでした。")
            else -> {
                Text("端末に保存済み", style = MaterialTheme.typography.bodyMedium)
                ReceiptJobReview(saved, accountId, finance, busy) { busy = it }
                TextButton(enabled = !busy, onClick = { confirmDelete = true }) { Text("この結果を端末から削除") }
            }
        }
        if (deletionError) LocalReceiptError("端末から結果を削除できませんでした。")
    }

    if (confirmDelete) AlertDialog(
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
private fun LocalReceiptError(message: String) = Text(
    message, color = MaterialTheme.colorScheme.error,
    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
)

private fun historyStatus(state: ReceiptJobState): String = when (state) {
    ReceiptJobState.COMPLETED -> "解析完了"
    ReceiptJobState.PARTIAL -> "一部完了"
    ReceiptJobState.FAILED -> "解析できませんでした"
    ReceiptJobState.CANCELLED -> "キャンセル"
    ReceiptJobState.EXPIRED -> "期限切れ"
    else -> "処理中"
}
