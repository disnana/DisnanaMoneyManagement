package com.disnana.manechan.nativeapp.receipt

import java.io.File
import kotlin.math.abs

fun main(args: Array<String>) {
    val cases = File(args.single()).readLines().filter(String::isNotBlank)
    for (line in cases) {
        val parts = line.split('\t')
        val f = parts.drop(1).map(String::toDouble)
        val frame = ReceiptCropFrame(f[0], f[1], f[2], f[3])
        val given = moveReceiptCropCorner(frame, ReceiptCropCorner.valueOf(parts[0]), f[4], f[5], ReceiptCropCanvas(f[6], f[7]))
        val coordinates = listOf(given.left, given.top, given.right, given.bottom)
        check(coordinates.zip(f.drop(8)).all { (actual, expected) -> abs(actual - expected) < 1e-9 }) { line }
    }
    val thinCanvas = ReceiptCropCanvas(1.0, 1.0)
    val smallAfterResize = ReceiptCropFrame(0.93, 0.92, 0.98, 0.97)
    check(moveReceiptCropCorner(smallAfterResize, ReceiptCropCorner.BottomRight, -0.5, -0.5, thinCanvas) ==
        ReceiptCropFrame(0.93, 0.92, 1.0, 1.0))
    val opposite = ReceiptCropFrame(0.01, 0.02, 0.05, 0.06)
    check(moveReceiptCropCorner(opposite, ReceiptCropCorner.TopLeft, 0.9, 0.5, thinCanvas) ==
        ReceiptCropFrame(0.0, 0.0, 0.05, 0.06))
    println("PASS ${cases.size} pinned Expo corner moves and bounded edge cases after viewport shrink")
}
