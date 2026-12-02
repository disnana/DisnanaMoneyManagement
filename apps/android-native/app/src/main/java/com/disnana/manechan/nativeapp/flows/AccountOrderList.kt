package com.disnana.manechan.nativeapp.flows

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt

@Composable
internal fun <T> FinanceOrderList(
    items: List<T>,
    itemId: (T) -> String,
    itemLabel: (T) -> String,
    enabled: Boolean,
    onMove: (Int, Int) -> Unit,
    rowContent: @Composable (T) -> Unit,
) {
    if (items.isEmpty()) return
    val rowHeight = 68.dp
    val rowPixels = with(LocalDensity.current) { rowHeight.toPx() }
    val ids = items.map(itemId)
    var active by remember(ids) { mutableIntStateOf(-1) }
    var offset by remember(ids) { mutableFloatStateOf(0f) }
    val move by rememberUpdatedState(onMove)
    val colors = MaterialTheme.colorScheme
    val draggable = enabled && items.size > 1

    fun targetIndex() = (active + (offset / rowPixels).roundToInt()).coerceIn(items.indices)

    fun resetDrag() {
        active = -1
        offset = 0f
    }

    FinanceCard {
        items.forEachIndexed { index, item ->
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
                    .then(drag)) {
                    Row(
                        Modifier.matchParentSize().background(if (index == active) colors.surfaceVariant else colors.surface),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (items.size > 1) {
                            Box(
                                Modifier.width(36.dp).fillMaxHeight().semantics {
                                    contentDescription = "${itemLabel(item)}の並び順"
                                    stateDescription = "${index + 1} / ${items.size}"
                                    customActions = if (draggable) buildList {
                                        if (index > 0) add(CustomAccessibilityAction("前へ移動") { move(index, index - 1); true })
                                        if (index < ids.lastIndex) add(CustomAccessibilityAction("後ろへ移動") { move(index, index + 1); true })
                                    } else emptyList()
                                },
                                contentAlignment = Alignment.Center,
                            ) {
                                Canvas(Modifier.size(width = 9.dp, height = 15.dp)) {
                                    val radius = 1.5.dp.toPx()
                                    for (column in 0..1) for (row in 0..2) {
                                        drawCircle(colors.onSurfaceVariant, radius,
                                            Offset((1.5.dp + 6.dp * column).toPx(), (1.5.dp + 6.dp * row).toPx()))
                                    }
                                }
                            }
                        }
                        Box(Modifier.weight(1f)) { rowContent(item) }
                    }
                    if (index > 0 && colors.background.luminance() < 0.5f) FinanceDivider()
                }
            }
        }
    }
}
