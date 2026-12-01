package com.disnana.manechan.nativeapp

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import com.disnana.manechan.nativeapp.attachments.AttachmentBackupPart
import com.disnana.manechan.nativeapp.attachments.AttachmentException
import com.disnana.manechan.nativeapp.attachments.StagedAttachmentBackup
import com.disnana.manechan.nativeapp.attachments.TransactionAttachmentStore
import com.disnana.manechan.nativeapp.data.FinanceRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

@Composable
internal fun AttachmentArchiveControls(
    repository: FinanceRepository,
    generation: String?,
    busy: Boolean,
    onBusy: (Boolean) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val resolver = context.contentResolver
    val store = remember(context, generation) { TransactionAttachmentStore(context, generation) }
    val scope = rememberCoroutineScope()
    val heldStage = remember(store) { AtomicReference<StagedAttachmentBackup?>() }
    var pendingStage by remember(store) { mutableStateOf<StagedAttachmentBackup?>(null) }
    var parts by remember(store) { mutableStateOf<List<AttachmentBackupPart>>(emptyList()) }
    var selectedPart by remember(store) { mutableStateOf<AttachmentBackupPart?>(null) }
    val ownerToken = generation ?: "legacy"
    var pendingImportOwner by rememberSaveable { mutableStateOf<String?>(null) }
    var stamp by remember(store) { mutableLongStateOf(0L) }
    var status by remember(store) { mutableStateOf("") }
    var failed by remember(store) { mutableStateOf(false) }

    DisposableEffect(heldStage) {
        onDispose {
            heldStage.getAndSet(null)?.let { unused ->
                Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext) { unused.close() }
            }
        }
    }

    fun perform(message: String, action: suspend () -> Unit) {
        if (busy) return
        onBusy(true)
        status = ""
        failed = false
        scope.launch {
            try {
                action()
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                status = (exception as? AttachmentException)?.message ?: message
                failed = true
            } finally {
                onBusy(false)
            }
        }
    }

    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { destination ->
        val part = selectedPart
        selectedPart = null
        if (destination != null && part != null) {
            perform("添付画像を保存できませんでした。保存先と空き容量を確認してください。") {
                withContext(Dispatchers.IO) {
                    repository.withAttachments(generation) { ids ->
                        check(part.entries.all { entry -> entry.transactionIds.all { it in ids } })
                        requireNotNull(resolver.openOutputStream(destination, "wt")).use { output ->
                            store.writeBackup(part, output)
                        }
                    }
                }
                status = "添付画像を保存しました。"
            }
        }
    }

    fun choosePart(index: Int) {
        val part = parts.getOrNull(index) ?: return
        selectedPart = part
        val suffix = if (parts.size == 1) "" else "-${index + 1}"
        create.launch("dmm-images-$stamp$suffix.dmmimages")
    }

    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { source ->
        val originalOwner = pendingImportOwner
        pendingImportOwner = null
        if (source != null && originalOwner == ownerToken) {
            perform("添付画像のバックアップを読み取れませんでした。") {
                var staged: StagedAttachmentBackup? = null
                var retained = false
                try {
                    withContext(Dispatchers.IO) {
                        val ids = repository.withAttachments(generation) { it }
                        requireNotNull(resolver.openInputStream(source)).use { input ->
                            staged = store.stageBackup(input, ids)
                        }
                    }
                    pendingStage = requireNotNull(staged)
                    heldStage.set(staged)
                    retained = true
                } finally {
                    if (!retained) withContext(NonCancellable + Dispatchers.IO) { staged?.close() }
                }
            }
        }
    }

    fun discardStage() {
        pendingStage = null
        heldStage.getAndSet(null)?.let { unused ->
            Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext) { unused.close() }
        }
    }

    Card {
        ListItem(
            headlineContent = {
                TextButton(enabled = !busy, onClick = {
                    parts = emptyList()
                    perform("添付画像を準備できませんでした。") {
                        parts = withContext(Dispatchers.IO) {
                            repository.withAttachments(generation, store::prepareBackup)
                        }
                        stamp = System.currentTimeMillis()
                        if (parts.size == 1) choosePart(0)
                    }
                }) { Text("添付画像を書き出す") }
            },
            supportingContent = { Text("画像と取引IDを暗号化せず別ファイルに保存") },
        )
        if (parts.size > 1) {
            ListItem(headlineContent = { Text("すべてのファイルを保存し、復元時は1つずつ選びます。") })
            parts.forEachIndexed { index, part ->
                ListItem(
                    headlineContent = { TextButton(enabled = !busy, onClick = { choosePart(index) }) {
                        Text("ファイル ${index + 1}/${parts.size}")
                    } },
                    supportingContent = { Text("添付 ${part.linkCount}件") },
                )
            }
        }
        ListItem(
            headlineContent = { TextButton(enabled = !busy, onClick = {
                pendingImportOwner = ownerToken
                open.launch(arrayOf("*/*"))
            }) {
                Text("添付画像を復元")
            } },
            supportingContent = { Text("家計を移したときは同じ家計JSONを先に復元") },
        )
    }
    if (status.isNotBlank()) {
        Text(status, color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
    }
    pendingStage?.let { staged ->
        AlertDialog(
            onDismissRequest = ::discardStage,
            title = { Text("添付画像を復元しますか？") },
            text = { Text("画像 ${staged.imageCount}枚 · 紐づけ ${staged.linkCount}件") },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    perform("添付画像を復元できませんでした。家計と空き容量を確認してください。") {
                        val restore = heldStage.getAndSet(null) ?: return@perform
                        pendingStage = null
                        val result = withContext(NonCancellable + Dispatchers.IO) {
                            restore.use {
                                repository.withAttachments(generation) { ids ->
                                    store.restoreBackup(restore, ids)
                                }
                            }
                        }
                        status = "${result.added}件復元 · ${result.skipped}件は保存済み"
                    }
                }) { Text("復元する") }
            },
            dismissButton = { TextButton(onClick = ::discardStage) { Text("キャンセル") } },
        )
    }
}
