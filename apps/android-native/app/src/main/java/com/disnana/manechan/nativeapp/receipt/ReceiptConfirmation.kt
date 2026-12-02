package com.disnana.manechan.nativeapp.receipt

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.disnana.manechan.nativeapp.credits.CreditWalletSource
import com.disnana.manechan.nativeapp.credits.readCreditWallet
import com.disnana.manechan.nativeapp.flows.FinanceCard
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReceiptConfirmation(
    draft: ReceiptDraft,
    config: ReceiptConfig?,
    mode: ReceiptMode,
    configLoading: Boolean,
    configError: String?,
    message: String?,
    busy: Boolean,
    walletSource: CreditWalletSource?,
    diagnostics: ReceiptDiagnostics?,
    onMode: (ReceiptMode) -> Unit,
    onRefresh: () -> Unit,
    onBack: () -> Unit,
    onSend: (ReceiptConfig, ReceiptQuote) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val uriHandler = LocalUriHandler.current
    val count = draft.imageCount
    val selected = config?.modes?.firstOrNull { it.mode == mode }
    val quote = config?.let { quoteOrNull(it, count, mode) }
    var credits by remember(walletSource) { mutableStateOf<Long?>(null) }
    var balanceLoading by remember(walletSource) { mutableStateOf(false) }
    var balanceRefresh by remember(walletSource) { mutableIntStateOf(0) }
    var balanceError by remember(walletSource) { mutableStateOf(false) }
    var linkError by remember { mutableStateOf(false) }

    LaunchedEffect(walletSource, balanceRefresh) {
        val source = walletSource ?: return@LaunchedEffect
        balanceLoading = true
        balanceError = false
        try {
            credits = withContext(Dispatchers.IO) { readCreditWallet(source.summary()).availableCredits }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            balanceError = true
        } finally {
            balanceLoading = false
        }
    }
    BackHandler { if (!busy) onBack() }
    val insufficient = quote != null && credits?.let { it < quote.maximumCredit } == true
    val canSend = config != null && !configLoading && !config.intakePaused && !busy && !insufficient
    val footer: (@Composable () -> Unit)? = if (config != null && quote != null) {
        {
            Surface(color = colors.surface) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 9.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("対象外や、ぼけ・反射で読めないと正常に判定された画像もCRを消費します。",
                        fontSize = 12.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant)
                    Button(
                        onClick = { onSend(config, quote) },
                        enabled = canSend,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = CircleShape,
                    ) { Text(if (busy) "送信中…" else "最大 ${receiptCredits(quote.maximumCredit)} で送信",
                        fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    } else null
    ReceiptPage("送信内容を確認", onBack = { if (!busy) onBack() }, footer = footer) {
        if (configLoading) CircularProgressIndicator()
        if (configError != null || config?.intakePaused == true) ReceiptSection {
            ReceiptNotice(configError ?: "新しい画像の受付を一時停止しています。")
            ReceiptSecondaryAction("受付設定を再確認", !busy && !configLoading, onRefresh)
        }
        ReceiptSection {
            ReceiptHeading("書類 ${draft.groups.size}件 · 画像 ${count}枚")
            ReceiptCopy(draft.groups.mapIndexed { index, group ->
                "書類 ${index + 1}（${group.images.size}枚）"
            }.joinToString("、"))
            ReceiptSecondaryAction("画像とページ順を見直す", !busy, onBack)
        }
        if (config != null && config.modes.size > 1) ReceiptSection {
            ReceiptHeading("解析モード")
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for (tariff in config.modes) {
                    val active = mode == tariff.mode
                    val price = quoteOrNull(config, count, tariff.mode)?.maximumCredit
                    Surface(
                        color = if (active) colors.surfaceVariant else colors.surface,
                        shape = RoundedCornerShape(15.dp),
                        border = BorderStroke(1.dp, if (active) colors.primary else colors.outline),
                    ) {
                        Column(
                            Modifier.fillMaxWidth().selectable(
                                selected = active, enabled = !busy && !configLoading && price != null,
                                role = Role.RadioButton, onClick = { onMode(tariff.mode) },
                            ).padding(11.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(tariff.mode.title, Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                price?.let { Text(receiptCredits(it), fontSize = 15.sp, fontWeight = FontWeight.Bold) }
                            }
                            ReceiptCopy(receiptModeDetails(tariff))
                        }
                    }
                }
            }
        }
        if (config != null && selected != null && quote != null) ReceiptSection {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ReceiptHeading("送信時の最大CR", Modifier.weight(1f))
                Text(receiptCredits(quote.maximumCredit), fontSize = 27.sp, fontWeight = FontWeight.Bold,
                    style = TextStyle(fontFeatureSettings = "tnum"))
            }
            ReceiptCopy(selected.mode.title + (credits?.let { " · 利用可能 ${receiptCredits(it)}" } ?: ""))
            if (selected.milliCreditsPerImage % 1_000L != 0L) {
                ReceiptCopy("画像全体の料金を合計し、1 CR単位に切り上げます。")
            }
            ReceiptCopy("カード番号の全桁など、読み取りに不要な情報が写っていないか確認してください。")
            config.resultRetentionSeconds?.let {
                ReceiptCopy("受信期間は精算後${receiptWindow(it)}です。期間内に通信できる状態でアプリを開くと、結果を端末に保存します。")
            }
            if (insufficient || balanceError) {
                ReceiptNotice(if (insufficient) "送信に必要なCRが不足しています。" else "残高を確認できませんでした。")
                ReceiptSecondaryAction("残高を更新", !busy && !balanceLoading) { balanceRefresh++ }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for ((label, uri) in receiptPolicyLinks) TextButton(
                    enabled = !busy,
                    onClick = {
                        linkError = try {
                            uriHandler.openUri(uri)
                            false
                        } catch (_: IllegalArgumentException) {
                            true
                        }
                    },
                ) { Text(label, fontSize = 13.sp) }
            }
            if (linkError) ReceiptNotice("ページを開けませんでした。")
        }
        if (config != null && quote == null && !configLoading) {
            ReceiptNotice("現在の画像枚数で見積もりを計算できません。画像を減らして再確認してください。")
        }
        if (message != null) ReceiptNotice(message)
        if (diagnostics != null && (configError != null || message != null)) ReceiptDiagnosticsPanel(diagnostics)
    }
}

@Composable
internal fun ReceiptSection(content: @Composable ColumnScope.() -> Unit) {
    FinanceCard {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
internal fun ReceiptHeading(label: String, modifier: Modifier = Modifier) {
    Text(label, modifier.semantics { heading() }, fontSize = 17.sp, fontWeight = FontWeight.Bold)
}

@Composable
internal fun ReceiptCopy(label: String) {
    Text(label, fontSize = 14.sp, lineHeight = 21.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun ReceiptSecondaryAction(label: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Button(
        onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = CircleShape,
        colors = ButtonDefaults.buttonColors(containerColor = colors.surfaceVariant, contentColor = colors.primary),
    ) { Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun ReceiptNotice(label: String) {
    Text(label, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.error, fontSize = 14.sp, lineHeight = 21.sp)
}

private fun quoteOrNull(config: ReceiptConfig, count: Int, mode: ReceiptMode): ReceiptQuote? = try {
    config.quote(count, mode)
} catch (_: ReceiptApiException) {
    null
}

internal fun receiptCredits(amount: Long) = "${NumberFormat.getIntegerInstance(Locale.JAPAN).format(amount)} CR"

private fun receiptModeDetails(tariff: ReceiptTariff): String {
    val description = when (tariff.mode) {
        ReceiptMode.Standard -> "すぐ解析を始める"
        ReceiptMode.Background -> "時間に余裕があるとき"
        ReceiptMode.Batch -> "急がない書類をまとめる"
    }
    val wait = tariff.maxWaitSeconds?.takeIf { tariff.mode != ReceiptMode.Standard } ?: return description
    val window = if (wait % 3_600 == 0L) "${wait / 3_600}時間" else receiptWindow(wait)
    return "$description · ${window}枠"
}

private fun receiptWindow(seconds: Long): String = when {
    seconds % 86_400 == 0L -> "${seconds / 86_400}日間"
    seconds % 3_600 == 0L -> "${seconds / 3_600}時間"
    seconds % 60 == 0L -> "${seconds / 60}分間"
    else -> "${seconds}秒間"
}

private val receiptPolicyLinks = listOf(
    "利用規約" to "https://dmm.disnana.com/terms/#ai-receipt",
    "プライバシーポリシー" to "https://dmm.disnana.com/privacy/#ai-receipt",
)
