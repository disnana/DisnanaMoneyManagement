package com.disnana.manechan.nativeapp

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.view.HapticFeedbackConstants

internal enum class MainTab(val label: String, val symbol: String) {
    Home("ホーム", "\uE88A"),
    Transactions("取引", "\uEF6E"),
    Analytics("分析", "\uE6C4"),
    Accounts("口座", "\uE850"),
}

private val tabSymbols = FontFamily(Font(R.font.tab_symbols))

@Composable
internal fun BottomTabs(selected: MainTab, reducedMotion: Boolean, vibration: Boolean, onTab: (MainTab) -> Unit, onAdd: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val view = LocalView.current
    fun tick() { if (vibration) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    Column(Modifier.fillMaxWidth().background(colors.surface)) {
        HorizontalDivider(thickness = 1.dp, color = colors.surfaceVariant)
        Row(
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (tab in MainTab.entries) {
                if (tab == MainTab.Analytics) {
                    val interaction = remember { MutableInteractionSource() }
                    val pressed by interaction.collectIsPressedAsState()
                    Box(
                        Modifier.padding(horizontal = 5.dp).size(54.dp)
                            .scale(if (pressed && !reducedMotion) 0.94f else 1f)
                            .alpha(if (pressed) 0.8f else 1f)
                            .clip(CircleShape).background(colors.primary)
                            .clickable(interactionSource = interaction, indication = null, role = Role.Button) { tick(); onAdd() }
                            .semantics { contentDescription = "収支を記録" },
                        contentAlignment = Alignment.Center,
                    ) { TabSymbol("\uE145", 27.dp, colors.onPrimary) }
                }
                val active = selected == tab
                val interaction = remember(tab) { MutableInteractionSource() }
                val pressed by interaction.collectIsPressedAsState()
                val emphasis by animateFloatAsState(
                    if (pressed) 1f else 0f,
                    animationSpec = if (reducedMotion) snap() else tween(if (pressed) 65 else 185),
                    label = "tabPress",
                )
                val textColor = if (active) colors.primary else colors.onSurfaceVariant
                val restColor = if (active) colors.surfaceVariant else Color.Transparent
                Column(
                    Modifier.weight(1f).heightIn(min = 52.dp)
                        .clickable(interactionSource = interaction, indication = null, role = Role.Tab) {
                            tick(); if (!active) onTab(tab)
                        }
                        .semantics { this.selected = active },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
                ) {
                    Box(
                        Modifier.width(52.dp).height(30.dp).scale(if (reducedMotion) 1f else 1f - emphasis * 0.05f)
                            .clip(RoundedCornerShape(15.dp))
                            .background(lerp(restColor, colors.primary.copy(alpha = 66f / 255f), emphasis)),
                        contentAlignment = Alignment.Center,
                    ) { TabSymbol(tab.symbol, 21.dp, textColor) }
                    Text(
                        tab.label,
                        color = textColor,
                        style = TextStyle(fontSize = 11.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium),
                    )
                }
            }
        }
    }
}

@Composable
private fun TabSymbol(symbol: String, size: Dp, tint: Color) {
    val fontSize = with(LocalDensity.current) { size.toSp() }
    Text(
        symbol,
        modifier = Modifier.clearAndSetSemantics {},
        color = tint,
        maxLines = 1,
        softWrap = false,
        style = TextStyle(
            fontFamily = tabSymbols,
            fontSize = fontSize,
            lineHeight = fontSize,
            platformStyle = PlatformTextStyle(includeFontPadding = false),
            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
        ),
    )
}
