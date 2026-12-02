package com.disnana.manechan.nativeapp.flows

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt
import org.json.JSONObject

@Composable
internal fun AccountOrderList(accounts: List<JSONObject>, enabled: Boolean, onMove: (Int, Int) -> Unit) {
    if (accounts.isEmpty()) return
    val rowHeight = 68.dp
    val rowPixels = with(LocalDensity.current) { rowHeight.toPx() }
    val ids = accounts.map { it.getString("id") }
    var active by remember(ids) { mutableIntStateOf(-1) }
    var offset by remember(ids) { mutableFloatStateOf(0f) }
    val move by rememberUpdatedState(onMove)
    val colors = MaterialTheme.colorScheme
    val draggable = enabled && accounts.size > 1

    fun targetIndex() = (active + (offset / rowPixels).roundToInt()).coerceIn(accounts.indices)

    fun resetDrag() {
        active = -1
        offset = 0f
    }

    FinanceCard(border = true) {
        accounts.forEachIndexed { index, account ->
            key(ids[index]) {
                val drag = if (draggable) Modifier.pointerInput(ids, rowPixels) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { active = index },
                        onDragCancel = ::resetDrag,
                        onDragEnd = {
                            val target = targetIndex()
                            resetDrag()
                            if (index != target) move(index, target)
                        },
                        onDrag = { change, amount ->
                            change.consume()
                            offset = (offset + amount.y).coerceIn(-index * rowPixels, (ids.lastIndex - index) * rowPixels)
                        },
                    )
                } else Modifier
                Box(Modifier.fillMaxWidth().height(rowHeight).zIndex(if (index == active) 1f else 0f)
                    .graphicsLayer {
                        val target = targetIndex()
                        translationY = when {
                            index == active -> offset
                            active < 0 -> 0f
                            index > active && index <= target -> -rowPixels
                            index < active && index >= target -> rowPixels
                            else -> 0f
                        }
                    }
                    .then(drag)
                    .semantics(mergeDescendants = true) {
                        customActions = if (draggable) buildList {
                            if (index > 0) add(CustomAccessibilityAction("前へ移動") { move(index, index - 1); true })
                            if (index < ids.lastIndex) add(CustomAccessibilityAction("後ろへ移動") { move(index, index + 1); true })
                        } else emptyList()
                    }) {
                    if (index > 0) FinanceDivider()
                    Row(Modifier.matchParentSize().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        val type = account.optString("type")
                        val glyph = when (type) {
                            "credit", "debit" -> Glyph.Card
                            "bank", "foreign_bank" -> Glyph.Bank
                            else -> Glyph.Wallet
                        }
                        FinanceBadge(glyph)
                        Text(account.optString("name"), Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.Bold,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Canvas(Modifier.size(20.dp)) {
                            val radius = 1.35.dp.toPx()
                            for (column in 1..2) for (row in 1..3) {
                                drawCircle(colors.onSurfaceVariant, radius,
                                    Offset(size.width * column / 3, size.height * row / 4))
                            }
                        }
                    }
                }
            }
        }
    }
}
