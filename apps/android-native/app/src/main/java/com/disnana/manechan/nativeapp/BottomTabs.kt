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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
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
    Canvas(Modifier.size(21.dp)) {
        val unit = size.minDimension / 24f
        val outline = Stroke(2f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun point(x: Float, y: Float) = Offset(x * unit, y * unit)
        fun shape(vararg vertices: Pair<Int, Int>) = Path().apply {
            vertices.forEachIndexed { index, (x, y) ->
                if (index == 0) moveTo(x * unit, y * unit) else lineTo(x * unit, y * unit)
            }
            close()
        }
        fun line(x: Int, y: Int, x2: Int, y2: Int) =
            drawLine(tint, point(x.toFloat(), y.toFloat()), point(x2.toFloat(), y2.toFloat()), outline.width, cap = StrokeCap.Round)
        when (tab) {
            MainTab.Home -> drawPath(shape(4 to 10, 12 to 3, 20 to 10, 20 to 21, 14 to 21,
                14 to 14, 10 to 14, 10 to 21, 4 to 21), tint, style = outline)
            MainTab.Transactions -> {
                drawPath(shape(5 to 4, 7 to 6, 9 to 4, 11 to 6, 13 to 4, 15 to 6, 17 to 4, 19 to 6, 21 to 4,
                    21 to 20, 19 to 21, 4 to 21, 4 to 18, 5 to 18), tint, style = outline)
                line(8, 9, 15, 9); line(8, 12, 15, 12); line(8, 15, 13, 15)
            }
            MainTab.Analytics -> {
                drawCircle(tint, radius = 9 * unit, center = point(12f, 12f), style = outline)
                line(12, 3, 12, 21); line(12, 12, 21, 12)
            }
            MainTab.Accounts -> {
                drawRoundRect(tint, topLeft = point(3f, 4f), size = Size(17 * unit, 16 * unit),
                    cornerRadius = CornerRadius(1.5f * unit), style = outline)
                drawRoundRect(tint, topLeft = point(13f, 8f), size = Size(9 * unit, 8 * unit),
                    cornerRadius = CornerRadius(1.5f * unit), style = outline)
                drawCircle(tint, radius = 1.1f * unit, center = point(17f, 12f))
            }
        }
    }
}
