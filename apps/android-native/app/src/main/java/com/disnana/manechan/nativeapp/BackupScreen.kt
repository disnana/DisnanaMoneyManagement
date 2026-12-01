package com.disnana.manechan.nativeapp

import android.content.pm.ApplicationInfo
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.disnana.manechan.nativeapp.lock.DocumentDestination
import com.disnana.manechan.nativeapp.lock.DocumentOperation
import com.disnana.manechan.nativeapp.lock.DocumentPurpose
import com.disnana.manechan.nativeapp.lock.DocumentScope
import com.disnana.manechan.nativeapp.lock.rememberCreateManeDocument
import com.disnana.manechan.nativeapp.lock.rememberOpenManeDocument
import com.disnana.manechan.nativeapp.data.FinanceDomain
import com.disnana.manechan.nativeapp.data.FinanceRepository
import com.disnana.manechan.nativeapp.data.financeSample
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.YearMonth

private enum class DataReplacement { Sample, Empty }
private const val restoreLog = "ManeBackupRestore"

private data class RestoreMark(val phase: String, val elapsedMs: Long, val workerCpuMs: Long)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BackupScreen(
    repository: FinanceRepository, state: JSONObject?, onReplaced: (JSONObject, Boolean) -> Unit,
    onImported: (JSONObject) -> Unit, onBack: () -> Unit,
    archiveAvailable: Boolean = false, attachmentGeneration: String? = null,
    documentVisit: String, documentScope: DocumentScope,
) {
    val context = LocalContext.current.applicationContext
    val resolver = context.contentResolver
    val debug = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<JSONObject?>(null) }
    var replacement by remember { mutableStateOf<DataReplacement?>(null) }
    var notice by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    fun traceRestore(phase: String, started: Long) {
        if (!debug) return
        Log.d(restoreLog, "$phase operation=$started elapsed_ms=${SystemClock.elapsedRealtime() - started}")
    }
    val restoredOperation = if (debug) remember { mutableStateOf<Long?>(null) } else null
    if (restoredOperation != null) {
        LaunchedEffect(restoredOperation.value) {
            val operation = restoredOperation.value ?: return@LaunchedEffect
            withFrameNanos { traceRestore("compose_frame_callback", operation) }
        }
    }
    BackHandler(enabled = busy) {}
    val pick = rememberOpenManeDocument(
        DocumentDestination(documentVisit, DocumentPurpose.JSON_READ, documentScope),
    ) { selected ->
        if (selected != null && !busy) {
            busy = true
            error = ""
            notice = ""
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        requireNotNull(resolver.openInputStream(selected)).use(repository::readBackup)
                    }
                }
                result.onSuccess { pending = it }.onFailure {
                    error = "バックアップを読み取れませんでした。家計データのJSONファイルを選択してください。"
                }
                busy = false
            }
        }
    }
    val save = rememberCreateManeDocument(DocumentOperation.SAVE_JSON) { selected ->
        if (selected != null && !busy) {
            busy = true
            error = ""
            scope.launch {
                val saved = withContext(Dispatchers.IO) {
                    runCatching {
                        requireNotNull(resolver.openOutputStream(selected, "wt")).use(repository::exportBackup)
                    }.isSuccess
                }
                if (!saved) error = "バックアップを保存できませんでした。空き容量と保存先を確認してください。"
                busy = false
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("データ管理") },
            navigationIcon = { IconButton(onClick = onBack, enabled = !busy) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "戻る") } },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            windowInsets = WindowInsets(0),
        )
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (state != null) MonemyImportControls(
                repository, busy, { busy = it }, onImported,
                DocumentDestination(documentVisit, DocumentPurpose.MONEMY_READ, documentScope),
            )
            Card {
                if (state != null) ListItem(
                    headlineContent = { TextButton(onClick = { save.launch("dmm-backup-${System.currentTimeMillis()}.json") },
                        enabled = !busy) { Text("バックアップを書き出す") } },
                    supportingContent = { Text("口座・取引・予算などをJSONファイルに保存") },
                )
                ListItem(
                    headlineContent = { TextButton(onClick = { pick.launch(arrayOf("application/json", "text/plain")) }, enabled = !busy) {
                        Text("バックアップから復元")
                    } },
                    supportingContent = { Text("家計データのJSONファイルを選択") },
                )
            }
            if (archiveAvailable) AttachmentArchiveControls(repository, attachmentGeneration, busy) { busy = it }
            if (state != null) Card {
                ListItem(
                    headlineContent = { TextButton(enabled = !busy, onClick = { replacement = DataReplacement.Sample }) {
                        Text("サンプルデータに置き換える")
                    } },
                    supportingContent = { Text("今月を基準にした口座・取引・貯金目標で試す") },
                )
                ListItem(
                    headlineContent = { TextButton(enabled = !busy, onClick = { replacement = DataReplacement.Empty }) {
                        Text("家計データを初期化", color = MaterialTheme.colorScheme.error)
                    } },
                    supportingContent = { Text("残高0円の現金口座から始める") },
                )
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            if (notice.isNotEmpty()) Text(
                notice, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
    pending?.let { data ->
        AlertDialog(onDismissRequest = { pending = null }, title = { Text("バックアップから復元しますか？") },
            text = {
                val accounts = data.optJSONArray("accounts")?.length() ?: 0
                val transactions = data.optJSONArray("transactions")?.length() ?: 0
                Text("口座 ${accounts}件 · 取引 ${transactions}件\n保存先の家計データを、選んだファイルの内容で置き換えます。添付も引き継ぐ場合は、先に画像を書き出してください。")
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    if (busy) return@TextButton
                    pending = null
                    busy = true
                    error = ""
                    notice = ""
                    val started = if (debug) SystemClock.elapsedRealtime() else 0L
                    traceRestore("confirmed", started)
                    scope.launch {
                        try {
                            val updated = withContext(Dispatchers.IO) {
                                traceRestore("worker_started", started)
                                val restored = if (debug) {
                                    val marks = ArrayList<RestoreMark>(10)
                                    val cpuStart = Debug.threadCpuTimeNanos()
                                    try {
                                        repository.restoreState(data) { phase ->
                                            marks.add(RestoreMark(
                                                phase, SystemClock.elapsedRealtime() - started,
                                                (Debug.threadCpuTimeNanos() - cpuStart) / 1_000_000,
                                            ))
                                        }
                                    } finally {
                                        for ((phase, elapsed, cpu) in marks) {
                                            Log.d(restoreLog, "$phase operation=$started elapsed_ms=$elapsed worker_cpu_ms=$cpu")
                                        }
                                    }
                                } else repository.restoreState(data)
                                traceRestore("committed", started)
                                restored
                            }
                            traceRestore("main_resumed", started)
                            onReplaced(updated, false)
                            notice = "バックアップから復元しました。"
                            restoredOperation?.value = started
                        } catch (exception: CancellationException) {
                            traceRestore("cancelled", started)
                            throw exception
                        } catch (exception: Exception) {
                            traceRestore("failed", started)
                            error = "復元できませんでした。家計データのJSONファイルと空き容量を確認してください。"
                        } finally {
                            busy = false
                            traceRestore("ui_finished", started)
                        }
                    }
                }) { Text("復元する") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("キャンセル") } })
    }
    replacement?.let { mode ->
        val sample = mode == DataReplacement.Sample
        AlertDialog(
            onDismissRequest = { replacement = null },
            title = { Text(if (sample) "サンプルデータに置き換えますか？" else "家計データを初期化しますか？") },
            text = {
                val accounts = state?.let { FinanceDomain.rows(it, "accounts").size } ?: 0
                val transactions = state?.let { FinanceDomain.rows(it, "transactions").size } ?: 0
                Text("口座 ${accounts}件 · 取引 ${transactions}件\n現在の口座・取引・予算・貯金目標などが消えます。この操作は元に戻せません。添付を引き継ぐ場合は、先に画像を書き出してください。")
            },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                replacement = null
                busy = true
                error = ""
                notice = ""
                scope.launch {
                    try {
                        val updated = withContext(Dispatchers.IO) {
                            if (!sample) repository.reset()
                            else {
                                val template = context.assets.open("sample-finance.json").bufferedReader().use { it.readText() }
                                repository.restoreState(financeSample(template, YearMonth.now()))
                            }
                        }
                        onReplaced(updated, true)
                        notice = if (sample) "サンプルデータに置き換えました。" else "家計データを初期化しました。"
                    } catch (error: CancellationException) {
                        throw error
                    } catch (failure: Exception) {
                        error = "家計データを変更できませんでした。"
                    } finally {
                        busy = false
                    }
                }
            }) { Text(if (sample) "置き換える" else "初期化する") } },
            dismissButton = { TextButton(onClick = { replacement = null }) { Text("キャンセル") } },
        )
    }
}
