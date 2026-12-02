package com.disnana.manechan.nativeapp.receipt

import java.io.File
import kotlin.math.abs

fun main(args: Array<String>) {
    var tested = 0
    File(args.single()).forEachLine { line ->
        val cells = line.split('\t')
        when (cells[0]) {
            "geometry" -> {
                val source = ReceiptCropSize(cells[1].toInt(), cells[2].toInt())
                val frame = ReceiptCropFrame(cells[3].toDouble(), cells[4].toDouble(), cells[5].toDouble(), cells[6].toDouble())
                val edge = cells[7].toInt()
                val area = cells[8].toLong()
                val crop = receiptCropPixels(frame, source)
                check(listOf(crop.x, crop.y, crop.size.width, crop.size.height) == cells.subList(9, 13).map(String::toInt))
                check(crop.x + crop.size.width <= source.width && crop.y + crop.size.height <= source.height)
                val output = receiptCropOutputSize(crop.size, edge, area)
                check(listOf(output.width, output.height) == cells.subList(13, 15).map(String::toInt))
                check(output.width <= edge && output.height <= edge && output.width.toLong() * output.height <= area)
                check(output.width <= crop.size.width && output.height <= crop.size.height)
            }
            "canvas" -> {
                val size = ReceiptCropSize(cells[1].toInt(), cells[2].toInt())
                val canvas = fitReceiptCropCanvas(size, cells[3].toDouble(), cells[4].toDouble())
                if (cells[5] == "0") check(canvas == null) else {
                    checkNotNull(canvas)
                    check(abs(canvas.widthDp - cells[5].toDouble()) < 1e-10)
                    check(abs(canvas.heightDp - cells[6].toDouble()) < 1e-10)
                }
            }
            else -> error("Invalid reference protocol")
        }
        tested++
    }
    check(receiptCropPixels(ReceiptCropFrame.Full, ReceiptCropSize(1, 1)) ==
        ReceiptPixelCrop(0, 0, ReceiptCropSize(1, 1)))
    check(receiptCropOutputSize(8000, 2000, 4096, 8L * 1024 * 1024) == ReceiptCropSize(4096, 1024))
    check(receiptCropOutputSize(32_768, 1, 4096, 1024) == ReceiptCropSize(1024, 1))
    val largeSquare = receiptCropOutputSize(8000, 8000, 4096, 8L * 1024 * 1024)
    check(largeSquare.width == largeSquare.height && largeSquare.width == 2896)
    for (edge in listOf(0, -1, receiptCropWorkingEdge + 1, Int.MAX_VALUE)) {
        check(runCatching { ReceiptCropSize(edge, 1) }.isFailure)
        check(runCatching { receiptCropOutputSize(ReceiptCropSize(1, 1), edge, 1) }.isFailure)
    }
    check(runCatching { receiptCropOutputSize(ReceiptCropSize(1, 1), maximumPixels = 0) }.isFailure)
    check(runCatching { ReceiptCropFrame(Double.NaN, 0.0, 0.9, 0.9) }.isFailure)
    check(runCatching { ReceiptCropFrame(0.0, 0.0, Double.POSITIVE_INFINITY, 0.9) }.isFailure)
    check(runCatching { ReceiptCropFrame(-0.01, 0.0, 0.9, 0.9) }.isFailure)
    check(runCatching { ReceiptCropFrame(0.5, 0.5, 0.5, 0.9) }.isFailure)
    check(runCatching { ReceiptCropFrame(0.6, 0.5, 0.5, 0.9) }.isFailure)
    check(fitReceiptCropCanvas(ReceiptCropSize(30, 90), 200.0, Double.NaN) == null)
    println("PASS $tested exact Expo crop, fit, and resize cases plus native malformed bounds")
}
