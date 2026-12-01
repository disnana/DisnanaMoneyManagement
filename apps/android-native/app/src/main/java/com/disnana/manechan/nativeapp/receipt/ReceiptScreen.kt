package com.disnana.manechan.nativeapp.receipt

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private sealed interface ReceiptScreenState {
    data object Loading : ReceiptScreenState
    data class Ready(val config: ReceiptConfig) : ReceiptScreenState
    data class Unavailable(val reason: String) : ReceiptScreenState
}

/** Only offer live capabilities backed by the account and device-proof transport. */
@Composable
fun ReceiptScreen(client: ReceiptClient?, onBack: () -> Unit) {
    var reload by remember(client) { mutableIntStateOf(0) }
    var state by remember(client) { mutableStateOf<ReceiptScreenState>(ReceiptScreenState.Loading) }
    if (client != null) {
        LaunchedEffect(client, reload) {
            state = ReceiptScreenState.Loading
            state = try {
                ReceiptScreenState.Ready(client.fetchConfig())
            } catch (error: ReceiptApiException) {
                ReceiptScreenState.Unavailable(
                    if (error.code == "login_required" || error.code == "account_changed") {
                        "AIレシートを使うには、アカウントへのログインが必要です。"
                    } else {
                        "解析方法と料金を取得できませんでした。"
                    },
                )
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        OutlinedButton(onClick = onBack) { Text("戻る") }
        Text("AIレシート", style = MaterialTheme.typography.headlineMedium)
        if (client == null) {
            Text("このネイティブ版では、レシートを送信するためのアカウント接続を利用できません。")
        } else {
            when (val current = state) {
                ReceiptScreenState.Loading -> CircularProgressIndicator()
                is ReceiptScreenState.Unavailable -> {
                    Text(current.reason)
                    OutlinedButton(onClick = { reload += 1 }) { Text("再読み込み") }
                }
                is ReceiptScreenState.Ready -> {
                    if (current.config.intakePaused) Text("現在、新しいレシートの受付を停止しています。")
                    Text("解析方法と料金", style = MaterialTheme.typography.titleLarge)
                    for (tariff in current.config.modes) {
                        val singleImage = current.config.quote(1, tariff.mode).maximumCredit
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(tariff.mode.title, style = MaterialTheme.typography.titleMedium)
                                Text("画像1枚の上限 $singleImage CR")
                                tariff.maxWaitSeconds?.let { seconds ->
                                    val minutes = (seconds + 59) / 60
                                    Text("予定時間 最大$minutes 分")
                                }
                            }
                        }
                    }
                    Text("1回の送信で画像は最大${current.config.limits.maxTotalImages}枚です。")
                    Text("このネイティブ版は料金の確認に対応しています。画像の送信は準備中です。")
                }
            }
        }
    }
}

private val ReceiptMode.title: String
    get() = when (this) {
        ReceiptMode.Standard -> "通常"
        ReceiptMode.Background -> "おまかせ"
        ReceiptMode.Batch -> "一括"
    }
