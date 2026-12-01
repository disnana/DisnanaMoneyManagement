package com.disnana.manechan.nativeapp

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas

internal enum class MainTab(val label: String) {
    Home("ホーム"), Transactions("取引"), Analytics("分析"), Accounts("口座"),
}

@Composable
internal fun BottomTabs(selected: MainTab, reducedMotion: Boolean, vibration: Boolean, onTab: (MainTab) -> Unit, onAdd: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val view = LocalView.current
    fun tick() { if (vibration) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    Column(Modifier.fillMaxWidth().background(colors.surface)) {
        HorizontalDivider(color = colors.surfaceVariant)
        Row(
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (tab in MainTab.entries) {
                if (tab == MainTab.Analytics) {
                    Box(
                        Modifier.padding(horizontal = 5.dp).size(54.dp).clip(CircleShape).background(colors.primary)
                            .clickable(role = Role.Button) { tick(); onAdd() }
                            .semantics { contentDescription = "収支を記録" },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Default.Add, null, Modifier.size(27.dp), tint = colors.onPrimary) }
                }
                val active = selected == tab
                val interaction = remember(tab) { MutableInteractionSource() }
                val pressed by interaction.collectIsPressedAsState()
                val scale by animateFloatAsState(
                    if (!reducedMotion && pressed) 0.95f else 1f,
                    animationSpec = tween(if (pressed) 65 else 185), label = "tabScale",
                )
                val textColor = if (active) colors.primary else colors.onSurfaceVariant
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
                        Modifier.width(52.dp).height(30.dp).scale(scale).clip(RoundedCornerShape(15.dp))
                            .background(if (pressed) colors.primary.copy(alpha = 0.26f) else if (active) colors.surfaceVariant else Color.Transparent),
                        contentAlignment = Alignment.Center,
                    ) { TabIcon(tab, textColor) }
                    Text(tab.label, color = textColor, fontSize = 11.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun TabIcon(tab: MainTab, tint: Color) {
    when (tab) {
        MainTab.Home -> Icon(Icons.Default.Home, null, Modifier.size(21.dp), tint = tint)
        MainTab.Transactions -> Icon(Icons.Default.List, null, Modifier.size(21.dp), tint = tint)
        MainTab.Analytics -> Canvas(Modifier.size(21.dp)) {
            val inset = size.width * 0.10f
            val diameter = size.width - inset * 2
            val bounds = Size(diameter, diameter)
            val origin = Offset(inset, inset)
            drawArc(tint, 0f, 268f, true, origin, bounds)
            drawArc(tint, 273f, 82f, true, origin + Offset(size.width * 0.06f, -size.width * 0.06f), bounds)
        }
        MainTab.Accounts -> Canvas(Modifier.size(21.dp)) {
            val w = size.width
            val h = size.height
            drawRoundRect(tint, Offset(w * .08f, h * .23f), Size(w * .84f, h * .62f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * .08f))
            drawLine(tint, Offset(w * .18f, h * .23f), Offset(w * .79f, h * .10f), strokeWidth = w * .085f)
            drawCircle(color = tint.copy(alpha = .4f), radius = w * .074f, center = Offset(w * .73f, h * .54f),
                blendMode = androidx.compose.ui.graphics.BlendMode.DstOut)
        }
    }
}
