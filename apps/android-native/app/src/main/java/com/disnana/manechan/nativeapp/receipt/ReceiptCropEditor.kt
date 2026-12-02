package com.disnana.manechan.nativeapp.receipt

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

/** The preview must already have the same orientation as [imageSize]. Only a frame leaves this UI. */
@Composable
internal fun ReceiptCropEditor(
    image: ImageBitmap,
    imageSize: ReceiptCropSize,
    busy: Boolean,
    error: String?,
    onConfirm: (ReceiptCropFrame) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    replaceLabel: String = "選び直す",
    onReplace: (() -> Unit)? = null,
) {
    var frame by remember(image, imageSize) { mutableStateOf(ReceiptCropFrame.Full) }
    var previewVisible by remember(image, imageSize) { mutableStateOf(false) }
    val adjusted = frame != ReceiptCropFrame.Full
    BackHandler { if (!busy) onCancel() }

    BoxWithConstraints(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val compact = maxHeight < (440 * maxOf(1f, LocalDensity.current.fontScale)).dp
        val scroll = if (compact) Modifier.verticalScroll(rememberScrollState()) else Modifier.fillMaxSize()
        Column(scroll.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("画像の範囲を調整", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    Text("四隅の丸を動かして、使う範囲を選びます。", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                OutlinedButton(onClick = onCancel, enabled = !busy) { Text("閉じる") }
            }

            val viewer = if (compact) Modifier.height(220.dp) else Modifier.weight(1f)
            ReceiptCropViewer(
                image, imageSize, frame, busy,
                onFrame = { frame = it }, onVisible = { previewVisible = it }, modifier = viewer.fillMaxWidth(),
            )

            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                error?.takeIf { it.isNotBlank() }?.let { message ->
                    Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (busy) CircularProgressIndicator(Modifier.size(24.dp).semantics { contentDescription = "画像を処理中" })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (onReplace != null) {
                        OutlinedButton(onClick = onReplace, enabled = !busy) { Text(replaceLabel) }
                    }
                    OutlinedButton(onClick = { frame = ReceiptCropFrame.Full }, enabled = adjusted && !busy) {
                        Text("枠を戻す")
                    }
                }
                Button(onClick = { onConfirm(frame) }, enabled = !busy && previewVisible, modifier = Modifier.fillMaxWidth()) {
                    Text(if (adjusted) "この範囲を使う" else "画像全体を使う")
                }
            }
        }
    }
}

@Composable
private fun ReceiptCropViewer(
    image: ImageBitmap,
    source: ReceiptCropSize,
    frame: ReceiptCropFrame,
    busy: Boolean,
    onFrame: (ReceiptCropFrame) -> Unit,
    onVisible: (Boolean) -> Unit,
    modifier: Modifier,
) {
    BoxWithConstraints(modifier.background(Color(0xFF161A1A)), contentAlignment = Alignment.Center) {
        val fit = fitReceiptCropCanvas(source, maxWidth.value.toDouble(), maxHeight.value.toDouble())
        val density = LocalDensity.current
        val handle = receiptCropHandleDp.dp
        val handlePx = with(density) { handle.roundToPx() }
        val maxWidthPx = with(density) { maxWidth.roundToPx() } - handlePx
        val maxHeightPx = with(density) { maxHeight.roundToPx() } - handlePx
        val visible = fit != null && maxWidthPx > 0 && maxHeightPx > 0
        SideEffect { onVisible(visible) }
        if (!visible || fit == null) {
            Text("画面を広げると切り取り枠を調整できます。", Modifier.padding(12.dp), color = Color.White)
            return@BoxWithConstraints
        }
        val widthPx = with(density) { fit.widthDp.dp.roundToPx().coerceIn(1, maxWidthPx) }
        val heightPx = with(density) { fit.heightDp.dp.roundToPx().coerceIn(1, maxHeightPx) }
        val widthDp = with(density) { widthPx.toDp() }
        val heightDp = with(density) { heightPx.toDp() }
        val inset = handlePx / 2
        val canvas = ReceiptCropCanvas(widthDp.value.toDouble(), heightDp.value.toDouble())
        val currentFrame = rememberUpdatedState(frame)
        val updateFrame = rememberUpdatedState(onFrame)
        val gestures = if (busy) Modifier else Modifier.pointerInput(image, canvas, widthPx, heightPx, handlePx) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val start = currentFrame.value
                val corner = ReceiptCropCorner.entries.mapNotNull { candidate ->
                    val dx = down.position.x - ((candidate.x(start) * widthPx).roundToInt() + inset)
                    val dy = down.position.y - ((candidate.y(start) * heightPx).roundToInt() + inset)
                    if (abs(dx) > handlePx / 2f || abs(dy) > handlePx / 2f) null
                    else candidate to (dx * dx + dy * dy)
                }.minByOrNull { it.second }?.first ?: return@awaitEachGesture
                down.consume()
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed || change.isConsumed) break
                    if (change.position != change.previousPosition) {
                        val delta = change.position - down.position
                        updateFrame.value(moveReceiptCropCorner(start, corner,
                            delta.x.toDouble() / widthPx, delta.y.toDouble() / heightPx, canvas))
                    }
                    change.consume()
                }
            }
        }
        Box(Modifier.size(widthDp + handle, heightDp + handle).then(gestures)) {
            Box(Modifier.offset { IntOffset(inset, inset) }.size(widthDp, heightDp).background(Color.White)) {
                Image(image, contentDescription = "書類の画像", modifier = Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                CropGrid(frame, Modifier.fillMaxSize())
            }
            for (corner in ReceiptCropCorner.entries) {
                CropHandle(
                    corner, frame, busy,
                    Modifier.offset { IntOffset((corner.x(frame) * widthPx).roundToInt(), (corner.y(frame) * heightPx).roundToInt()) }
                        .size(handle),
                ) { dx, dy -> updateFrame.value(moveReceiptCropCorner(currentFrame.value, corner, dx, dy, canvas)) }
            }
        }
    }
}

@Composable
private fun CropGrid(frame: ReceiptCropFrame, modifier: Modifier) {
    Canvas(modifier) {
        val left = (frame.left * size.width).toFloat()
        val top = (frame.top * size.height).toFloat()
        val right = (frame.right * size.width).toFloat()
        val bottom = (frame.bottom * size.height).toFloat()
        val width = right - left
        val height = bottom - top
        val shade = Color.Black.copy(alpha = 0.56f)
        drawRect(shade, Offset.Zero, Size(size.width, top))
        drawRect(shade, Offset(0f, bottom), Size(size.width, size.height - bottom))
        drawRect(shade, Offset(0f, top), Size(left, height))
        drawRect(shade, Offset(right, top), Size(size.width - right, height))
        drawRect(Color.White, Offset(left, top), Size(width, height), style = Stroke(1.5.dp.toPx()))
        val grid = Color(0xFF1F2424).copy(alpha = 0.52f)
        for (part in 1..2) {
            val x = left + width * part / 3f
            val y = top + height * part / 3f
            drawLine(grid, Offset(x, top), Offset(x, bottom), strokeWidth = 1f)
            drawLine(grid, Offset(left, y), Offset(right, y), strokeWidth = 1f)
        }
    }
}

@Composable
private fun CropHandle(
    corner: ReceiptCropCorner,
    frame: ReceiptCropFrame,
    busy: Boolean,
    modifier: Modifier,
    move: (Double, Double) -> Unit,
) {
    Box(modifier.semantics {
        contentDescription = "切り取り枠の${corner.label}"
        stateDescription = "横 ${(corner.x(frame) * 100).roundToInt()}%、縦 ${(corner.y(frame) * 100).roundToInt()}%"
        if (busy) disabled() else {
            val step = 0.04
            val x = if (corner.left) -step else step
            val y = if (corner.top) -step else step
            customActions = listOf(
                CustomAccessibilityAction("範囲を広げる") { move(x, y); true },
                CustomAccessibilityAction("範囲を狭める") { move(-x, -y); true },
                CustomAccessibilityAction("左へ移動") { move(-step, 0.0); true },
                CustomAccessibilityAction("右へ移動") { move(step, 0.0); true },
                CustomAccessibilityAction("上へ移動") { move(0.0, -step); true },
                CustomAccessibilityAction("下へ移動") { move(0.0, step); true },
            )
        }
    }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(18.dp).background(Color(0xFF176961), CircleShape).border(2.dp, Color.White, CircleShape))
    }
}
