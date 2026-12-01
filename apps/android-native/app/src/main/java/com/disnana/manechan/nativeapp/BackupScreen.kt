package com.disnana.manechan.nativeapp

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.disnana.manechan.nativeapp.data.FinanceRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BackupScreen(
    repository: FinanceRepository, hasData: Boolean, onChange: (JSONObject) -> Unit, onBack: () -> Unit,
    archiveAvailable: Boolean = false, attachmentGeneration: String? = null,
) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf("") }
    BackHandler(enabled = busy) {}
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { selected ->
        if (selected != null && !busy) {
            busy = true
            error = ""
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
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { selected ->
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
            Card {
                if (hasData) ListItem(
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
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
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
                TextButton(onClick = {
                    pending = null
                    busy = true
                    error = ""
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching { repository.restoreState(data) }
                        }
                        result.onSuccess(onChange).onFailure {
                            error = "復元できませんでした。家計データのJSONファイルと空き容量を確認してください。"
                        }
                        busy = false
                    }
                }) { Text("復元する") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("キャンセル") } })
    }
}
