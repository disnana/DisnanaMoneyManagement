package com.disnana.manechan.nativeapp.receipt

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import com.disnana.manechan.nativeapp.attachments.AttachmentSourceLimit
import com.disnana.manechan.nativeapp.attachments.BoundedAttachmentBitmap
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import kotlin.math.sqrt

/** Open one user-selected JPEG/PNG and remove source metadata by decoding/re-encoding locally. */
internal fun readReceiptMedia(context: Context, uri: Uri, limits: ReceiptLimits): ReceiptImageInput {
    if (uri.scheme != "content") throw invalidReceiptInput()
    val source = File.createTempFile("receipt-selection-", ".tmp", context.cacheDir)
    try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            source.outputStream().buffered().use { output ->
                val buffer = ByteArray(32 * 1024)
                var count = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    if (read == 0) throw IOException("Receipt stream unavailable")
                    count += read
                    if (count > AttachmentSourceLimit) throw invalidReceiptInput()
                    output.write(buffer, 0, read)
                }
            }
        } ?: throw invalidReceiptInput()
        BoundedAttachmentBitmap.format(source)
        val edge = sqrt(limits.maxImagePixels.toDouble()).toInt().coerceIn(1, 2_048)
        val image = BoundedAttachmentBitmap.decode(source, edge)
        try {
            val opaque = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
            try {
                Canvas(opaque).apply {
                    drawColor(Color.WHITE)
                    drawBitmap(image, 0f, 0f, null)
                }
                val byteLimit = minOf(limits.maxImageBytes, 2L * 1024 * 1024).toInt()
                for (quality in listOf(92, 82, 70)) {
                    val output = BoundedReceiptBytes(byteLimit)
                    try {
                        if (opaque.compress(Bitmap.CompressFormat.JPEG, quality, output) && !output.exceeded) {
                            val bytes = output.toByteArray()
                            if (ReceiptImageType.Jpeg.matches(bytes)) return ReceiptImageInput(
                                UUID.randomUUID().toString(), ReceiptImageType.Jpeg, bytes, image.width, image.height,
                            )
                        }
                    } catch (_: IOException) {
                        if (!output.exceeded) throw invalidReceiptInput()
                    }
                }
            } finally {
                opaque.recycle()
            }
        } finally {
            image.recycle()
        }
        throw invalidReceiptInput()
    } finally {
        source.delete()
    }
}

/** Reject oversized encodes before an unbounded byte array is retained. */
private class BoundedReceiptBytes(private val limit: Int) : OutputStream() {
    private val buffer = ByteArrayOutputStream(minOf(64 * 1024, limit))
    var exceeded: Boolean = false
        private set

    override fun write(value: Int) {
        if (reserve(1)) buffer.write(value)
    }

    override fun write(bytes: ByteArray, offset: Int, count: Int) {
        if (reserve(count)) buffer.write(bytes, offset, count)
    }

    fun toByteArray(): ByteArray = buffer.toByteArray()

    private fun reserve(count: Int): Boolean {
        if (count > limit - buffer.size()) exceeded = true
        return !exceeded
    }
}
