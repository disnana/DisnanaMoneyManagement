package com.disnana.manechan.nativeapp.receipt

internal enum class ReceiptCropCorner(val left: Boolean, val top: Boolean, val label: String) {
    TopLeft(true, true, "左上"), TopRight(false, true, "右上"),
    BottomLeft(true, false, "左下"), BottomRight(false, false, "右下");

    fun x(frame: ReceiptCropFrame): Double = if (left) frame.left else frame.right
    fun y(frame: ReceiptCropFrame): Double = if (top) frame.top else frame.bottom
}

/** Deltas are fractions of the fitted image, with handle padding excluded. */
internal fun moveReceiptCropCorner(
    frame: ReceiptCropFrame,
    corner: ReceiptCropCorner,
    dx: Double,
    dy: Double,
    canvas: ReceiptCropCanvas,
): ReceiptCropFrame {
    require(canvas.widthDp.isFinite() && canvas.widthDp > 0.0 && canvas.heightDp.isFinite() && canvas.heightDp > 0.0)
    require(dx.isFinite() && dy.isFinite())
    val minWidth = minOf(0.48, 24.0 / canvas.widthDp)
    val minHeight = minOf(0.48, 24.0 / canvas.heightDp)
    // An existing frame can be smaller than the new minimum after the viewport shrinks.
    fun clamp(value: Double, minimum: Double, maximum: Double) = maxOf(minimum, minOf(maximum, value))
    val x = if (corner.left) clamp(frame.left + dx, 0.0, frame.right - minWidth)
        else clamp(frame.right + dx, frame.left + minWidth, 1.0).coerceAtMost(1.0)
    val y = if (corner.top) clamp(frame.top + dy, 0.0, frame.bottom - minHeight)
        else clamp(frame.bottom + dy, frame.top + minHeight, 1.0).coerceAtMost(1.0)
    return frame.copy(
        left = if (corner.left) x else frame.left,
        top = if (corner.top) y else frame.top,
        right = if (corner.left) frame.right else x,
        bottom = if (corner.top) frame.bottom else y,
    )
}
