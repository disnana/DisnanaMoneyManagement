package com.disnana.manechan.nativeapp.receipt

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ReceiptDiagnosticsPanel(diagnostics: ReceiptDiagnostics) {
    val current by diagnostics.snapshot.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var saving by remember(diagnostics) { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("通信診断", style = MaterialTheme.typography.titleSmall)
                    Text("通信に失敗したときのログを端末に記録します。アプリを再起動すると消えます。",
                        style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = current.enabled, enabled = !saving,
                    onCheckedChange = { enabled ->
                        if (!saving) {
                            saving = true
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) { diagnostics.setEnabled(enabled) }
                                } finally {
                                    saving = false
                                }
                            }
                        }
                    },
                    modifier = Modifier.semantics { contentDescription = "通信診断" },
                )
            }
            if (current.enabled) ReceiptDiagnosticControls(diagnostics, current.entries)
        }
    }
}

private enum class ProbeStatus(val description: String) {
    Idle("画像を送信せずに、担当ノードへの送信前の通信を確認します。"),
    Running("担当ノードに接続しています。"),
    Success("送信前の通信は正常でした。"),
    Failed("送信前の通信を確認できませんでした。下の通信ログを確認してください。"),
}

@Composable
private fun ReceiptDiagnosticControls(diagnostics: ReceiptDiagnostics, entries: List<String>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var probe by remember(diagnostics) { mutableStateOf(ProbeStatus.Idle) }
    var shareFailed by remember(diagnostics) { mutableStateOf(false) }
    OutlinedButton(
        enabled = probe != ProbeStatus.Running,
        onClick = {
            probe = ProbeStatus.Running
            scope.launch {
                val ok = withContext(Dispatchers.IO) { diagnostics.probe() }
                probe = if (ok) ProbeStatus.Success else ProbeStatus.Failed
            }
        },
    ) { Text("送信前の通信をテスト") }
    Text(probe.description, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall)
    if (entries.isEmpty()) {
        Text("通信の記録はありません", style = MaterialTheme.typography.titleSmall)
        Text("問題が起きた操作を試すと、ここに記録されます。", style = MaterialTheme.typography.bodySmall)
    } else {
        Text("UTCで表示しています。記録は長押しでコピーできます。", style = MaterialTheme.typography.bodySmall)
        SelectionContainer {
            Text(entries.joinToString("\n\n"),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
        }
        TextButton(onClick = {
            val latest = diagnostics.snapshot.value
            if (latest.enabled && latest.entries.isNotEmpty()) {
                shareFailed = try {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, "AIレシートの通信ログ (UTC)\n\n" + latest.entries.joinToString("\n"))
                    context.startActivity(Intent.createChooser(send, "AIレシートの通信ログ"))
                    false
                } catch (_: RuntimeException) {
                    true
                }
            }
        }) { Text("通信ログを共有") }
        if (shareFailed) {
            Text("通信ログを共有できませんでした", Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error)
        }
        TextButton(onClick = {
            diagnostics.clear()
            shareFailed = false
        }) { Text("通信ログを消去") }
    }
}
