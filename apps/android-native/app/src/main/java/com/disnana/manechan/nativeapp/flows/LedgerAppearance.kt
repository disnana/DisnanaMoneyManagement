package com.disnana.manechan.nativeapp.flows

import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import com.disnana.manechan.nativeapp.R
import org.json.JSONObject

internal enum class LedgerSymbol(val id: String, val label: String, val drawable: Int) {
    Person("personal", "人", R.drawable.ledger_icon_person),
    Home("household", "家", R.drawable.ledger_icon_home),
    Work("business", "仕事", R.drawable.ledger_icon_work),
    Group("people", "グループ", R.drawable.ledger_icon_group),
    Flight("travel", "旅行", R.drawable.ledger_icon_flight),
    Savings("savings", "貯金", R.drawable.ledger_icon_savings),
    Star("star", "星", R.drawable.ledger_icon_star),
}

internal val ledgerColors = listOf(
    "" to "テーマの色", "#0F766E" to "青緑", "#2563EB" to "青", "#7C3AED" to "紫",
    "#BE185D" to "ピンク", "#B45309" to "オレンジ", "#15803D" to "緑",
)

private val ledgerColorPattern = Regex("#[0-9a-fA-F]{6}")

internal fun ledgerColor(value: String?): Color? =
    value?.takeIf(ledgerColorPattern::matches)?.let { Color(android.graphics.Color.parseColor(it)) }

internal fun ledgerSymbol(kind: String, icon: String?): LedgerSymbol =
    LedgerSymbol.entries.firstOrNull { it.id == icon }
        ?: LedgerSymbol.entries.firstOrNull { it.id == kind }
        ?: LedgerSymbol.Person

@Composable
internal fun LedgerIcon(symbol: LedgerSymbol, tint: Color, modifier: Modifier = Modifier) {
    Icon(painterResource(symbol.drawable), contentDescription = null, modifier = modifier, tint = tint)
}

@Composable
internal fun LedgerIcon(ledger: JSONObject?, modifier: Modifier = Modifier) {
    val tint = ledgerColor(ledger?.optString("color")) ?: MaterialTheme.colorScheme.primary
    if (ledger == null) FinanceGlyph(Glyph.Group, tint, modifier)
    else LedgerIcon(ledgerSymbol(ledger.optString("kind"), ledger.optString("icon")), tint, modifier)
}
