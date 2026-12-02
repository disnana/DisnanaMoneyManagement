package com.disnana.manechan.nativeapp.credits

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.disnana.manechan.nativeapp.flows.SettingsTitle
import com.disnana.manechan.nativeapp.flows.FinanceBadge
import com.disnana.manechan.nativeapp.flows.Glyph
import com.disnana.manechan.nativeapp.receipt.ReceiptDiagnostics
import com.disnana.manechan.nativeapp.receipt.ReceiptDiagnosticsPanel

internal enum class CreditHistoryLoad { Idle, Loading, Failed }

/** An account owner supplies the verified snapshot and handles all refresh and page requests. */
@Composable
internal fun CreditWalletScreen(
    source: CreditWalletSource,
    wallet: CreditWallet?,
    onBack: () -> Unit,
    onLoadMore: (cursor: String) -> Unit,
    historyLoad: CreditHistoryLoad,
    refreshing: Boolean,
    refreshFailed: Boolean,
    onRefresh: () -> Unit,
    diagnostics: ReceiptDiagnostics?,
) {
    val expiryRows = remember(wallet?.lots) {
        try { creditExpiryRows(wallet?.lots.orEmpty()) } catch (_: ArithmeticException) { emptyList() }
    }
    val historyRows = remember(wallet) {
        try { wallet?.displayHistory() } catch (_: ArithmeticException) { null }
    }
    val cursor = wallet?.historyCursor?.takeIf { wallet.history != null && historyRows != null }
    val credits = wallet?.availableCredits

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
        item {
            SettingsTitle("アカウント", onBack)
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                WalletLine(source.accountLabel, leading = { FinanceBadge(Glyph.Group) })
                HorizontalDivider()
                CopyAccountIdentifier("アカウントID", source.accountId, Glyph.Text)
                HorizontalDivider()
                CopyAccountIdentifier("担当ノード", source.issuerNodeId, Glyph.Bank)
                HorizontalDivider()
                TextButton(onClick = onRefresh, enabled = !refreshing && historyLoad != CreditHistoryLoad.Loading) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(20.dp))
                    Text(if (refreshing) "更新中…" else "再読み込み", Modifier.padding(start = 8.dp))
                }
            }
        }
        item { WalletSection("AIレシート") }
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                WalletLine(
                    "クレジット残高", amount = credits?.let(::creditAmountText)
                        ?: if (refreshFailed) "取得できません" else "取得中…",
                    leading = { FinanceBadge(Glyph.Wallet) },
                )
            }
        }
        if (refreshFailed) {
            item {
                Text(
                    "クレジット残高を更新できませんでした。",
                    Modifier.padding(horizontal = 4.dp, vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                )
            }
        }
        if (diagnostics != null) {
            item { ReceiptDiagnosticsPanel(diagnostics) }
        }

        if (credits != null && credits > 0L) {
            item { WalletSection("利用可能なCRの有効期限") }
            if (expiryRows.isEmpty()) {
                item { WalletLine("有効期限を表示できません") }
            } else {
                items(expiryRows) { lot ->
                    val expiry = lot.expiresAtMillis
                    WalletLine(
                        expiry?.let(::creditDateText) ?: "有効期限なし",
                        subtitle = expiry?.let { "有効期限 · 日本時間" },
                        amount = creditAmountText(lot.amount),
                    )
                    HorizontalDivider()
                }
            }
        }

        item {
            Text(
                "販売時は、公式サイトで購入したクレジットが同じGoogleアカウントの残高に反映されます。",
                Modifier.padding(horizontal = 4.dp, vertical = 10.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item { WalletSection("クレジット履歴") }
        items(historyRows.orEmpty(), key = CreditHistoryRow::id) { row ->
            WalletLine(row.titleText(), "${creditDateText(row.atMillis)} · 日本時間", row.signedAmountText())
            HorizontalDivider()
        }
        if (historyRows.isNullOrEmpty() && cursor == null) {
            item {
                WalletLine(when {
                    refreshing -> "取得中…"
                    wallet?.history == null || historyRows == null -> "履歴を表示できません"
                    else -> "利用履歴はありません"
                })
            }
        }
        if (cursor != null) {
            item {
                if (historyLoad == CreditHistoryLoad.Failed) {
                    Text(
                        "以前の履歴を取得できませんでした。",
                        Modifier.padding(top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                OutlinedButton(
                    onClick = { onLoadMore(cursor) },
                    enabled = !refreshing && historyLoad != CreditHistoryLoad.Loading,
                    modifier = Modifier.padding(vertical = 8.dp),
                ) {
                    Text(
                        when (historyLoad) {
                            CreditHistoryLoad.Idle -> "以前の履歴を表示"
                            CreditHistoryLoad.Loading -> "取得中…"
                            CreditHistoryLoad.Failed -> "履歴を再読み込み"
                        },
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        }
    }
}

@Composable
private fun WalletSection(title: String) {
    Text(
        title, Modifier.padding(start = 4.dp, top = 16.dp, bottom = 6.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun WalletLine(
    title: String, subtitle: String? = null, amount: String? = null, leading: (@Composable () -> Unit)? = null,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = subtitle?.let { value -> { Text(value) } },
        leadingContent = leading,
        trailingContent = amount?.let { value -> { Text(value, style = MaterialTheme.typography.titleSmall) } },
    )
}

@Composable
private fun CopyAccountIdentifier(label: String, value: String, glyph: Glyph) {
    val context = LocalContext.current
    val ink = MaterialTheme.colorScheme.onSurface
    ListItem(
        headlineContent = { Text(label) },
        supportingContent = { Text(value) },
        leadingContent = { FinanceBadge(glyph) },
        trailingContent = {
            IconButton(
                onClick = {
                    context.getSystemService(ClipboardManager::class.java)?.let { clipboard ->
                        val clip = ClipData.newPlainText(label, value)
                        clip.description.extras = PersistableBundle().apply {
                            putBoolean("android.content.extra.IS_SENSITIVE", true)
                        }
                        clipboard.setPrimaryClip(clip)
                        if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "${label}をコピーしました", Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier.semantics { contentDescription = "${label}をコピー" },
            ) {
                Canvas(Modifier.size(22.dp)) {
                    val unit = size.width / 22f
                    val line = Stroke(1.5f * unit)
                    drawRect(ink, Offset(7 * unit, 7 * unit), Size(11 * unit, 12 * unit), style = line)
                    drawLine(ink, Offset(4 * unit, 16 * unit), Offset(4 * unit, 4 * unit), line.width)
                    drawLine(ink, Offset(4 * unit, 4 * unit), Offset(15 * unit, 4 * unit), line.width)
                }
            }
        },
    )
}
