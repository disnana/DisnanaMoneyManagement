package com.disnana.manechan.nativeapp.receipt

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

internal const val receiptCropWorkingEdge = 4096
internal const val receiptCropPreviewEdge = 1280
internal const val receiptCropHandleDp = 48.0

/** Dimensions of the EXIF-oriented, bounded bitmap used for both preview and crop. */
internal data class ReceiptCropSize(val width: Int, val height: Int) {
    init {
        require(width in 1..receiptCropWorkingEdge && height in 1..receiptCropWorkingEdge)
    }
}

internal data class ReceiptCropCanvas(val widthDp: Double, val heightDp: Double)

/** Coordinates relative to the image itself, excluding the handle padding and any letterbox. */
internal data class ReceiptCropFrame(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    init {
        require(left in 0.0..1.0 && top in 0.0..1.0 && right in 0.0..1.0 && bottom in 0.0..1.0)
        require(left < right && top < bottom)
    }

    companion object {
        val Full = ReceiptCropFrame(0.0, 0.0, 1.0, 1.0)
    }
}

internal data class ReceiptPixelCrop(val x: Int, val y: Int, val size: ReceiptCropSize)

internal fun fitReceiptCropCanvas(
    source: ReceiptCropSize,
    viewportWidthDp: Double,
    viewportHeightDp: Double,
): ReceiptCropCanvas? {
    if (!viewportWidthDp.isFinite() || !viewportHeightDp.isFinite() ||
        viewportWidthDp <= receiptCropHandleDp || viewportHeightDp <= receiptCropHandleDp
    ) return null
    val scale = minOf(
        (viewportWidthDp - receiptCropHandleDp) / source.width,
        (viewportHeightDp - receiptCropHandleDp) / source.height,
    )
    return ReceiptCropCanvas(scale * source.width, scale * source.height)
}

internal fun receiptCropPixels(frame: ReceiptCropFrame, source: ReceiptCropSize): ReceiptPixelCrop {
    val left = minOf(source.width - 1, floor(frame.left * source.width).toInt())
    val top = minOf(source.height - 1, floor(frame.top * source.height).toInt())
    val right = ceil(frame.right * source.width).toInt().coerceIn(left + 1, source.width)
    val bottom = ceil(frame.bottom * source.height).toInt().coerceIn(top + 1, source.height)
    return ReceiptPixelCrop(left, top, ReceiptCropSize(right - left, bottom - top))
}

/** Resize after cropping. Round down, then recheck thin images whose short edge rounds to one. */
internal fun receiptCropOutputSize(
    source: ReceiptCropSize,
    maximumEdge: Int = receiptCropWorkingEdge,
    maximumPixels: Long = Long.MAX_VALUE,
): ReceiptCropSize = receiptCropOutputSize(source.width, source.height, maximumEdge, maximumPixels)

internal fun receiptCropOutputSize(
    sourceWidth: Int, sourceHeight: Int, maximumEdge: Int, maximumPixels: Long,
): ReceiptCropSize {
    require(sourceWidth > 0 && sourceHeight > 0 && maximumEdge in 1..receiptCropWorkingEdge && maximumPixels > 0)
    val scale = minOf(
        1.0,
        maximumEdge.toDouble() / maxOf(sourceWidth, sourceHeight),
        sqrt(maximumPixels.toDouble() / (sourceWidth.toLong() * sourceHeight)),
    )
    val width = maxOf(1, floor(sourceWidth * scale).toInt())
    val height = maxOf(1, floor(sourceHeight * scale).toInt())
    return if (height > width) {
        ReceiptCropSize(width, minOf(height.toLong(), maximumPixels / width).toInt())
    } else {
        ReceiptCropSize(minOf(width.toLong(), maximumPixels / height).toInt(), height)
    }
}
