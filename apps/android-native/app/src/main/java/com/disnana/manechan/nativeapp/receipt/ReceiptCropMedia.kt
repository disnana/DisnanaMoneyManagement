package com.disnana.manechan.nativeapp.receipt

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.disnana.manechan.nativeapp.attachments.AttachmentImageFormat
import com.disnana.manechan.nativeapp.attachments.BoundedAttachmentBitmap
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CancellationException

// Two simultaneous ARGB crop buffers then fit within 64 MiB. A 4096 × 2048 image still fits.
internal const val receiptCropMaxWorkingPixels = 8L * 1024 * 1024

/**
 * Holds one private source snapshot and one rendering preview. [open] and [encode] are blocking IO operations.
 * [close] does not wait for a running encode; it defers deleting the owned source until the encode exits.
 * The preview is read-only from the caller's perspective.
 */
internal class ReceiptCropMedia private constructor(
    private val source: File,
    private var previewBitmap: Bitmap?,
    val workingSize: ReceiptCropSize,
    private val imageType: ReceiptImageType,
) : Closeable {
    private val lock = Any()
    private var encoding = false
    private var previewExposed = false
    @Volatile private var closed = false

    /** A UI may retain this rendering reference until it drops its last composition. */
    val preview: Bitmap
        get() = synchronized(lock) {
            val result = checkNotNull(previewBitmap) { "Receipt crop session is closed" }
            previewExposed = true
            result
        }

    fun encode(
        frame: ReceiptCropFrame,
        limits: ReceiptLimits,
        remainingImageBytes: Long,
        ensureActive: () -> Unit = {},
    ): ReceiptImageInput {
        val byteLimit = minOf(receiptMediaMaxEncodedBytes, limits.maxImageBytes, limits.maxTotalImageBytes, remainingImageBytes)
        if (byteLimit <= 0 || limits.maxImagePixels <= 0) throw invalidReceiptInput()
        ensureActive()
        synchronized(lock) {
            if (closed) throw CancellationException("Receipt crop closed")
            check(!encoding) { "A receipt crop is already encoding" }
            encoding = true
        }
        try {
            return encodeCrop(frame, limits.maxImagePixels, byteLimit.toInt()) {
                ensureActive()
                if (closed) throw CancellationException("Receipt crop closed")
            }
        } finally {
            synchronized(lock) {
                encoding = false
                if (closed) source.delete()
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            if (!previewExposed) previewBitmap?.recycle()
            previewBitmap = null
            if (!encoding) source.delete()
        }
    }

    private fun decodeCrop(frame: ReceiptCropFrame, ensureActive: () -> Unit): Bitmap {
        ensureActive()
        val working = decodeReceiptCropSource(source)
        var cropped: Bitmap? = null
        try {
            ensureActive()
            if (working.width != workingSize.width || working.height != workingSize.height) throw invalidReceiptInput()
            val crop = receiptCropPixels(frame, workingSize)
            // Materialize this rectangle before resizing so filtering cannot sample pixels outside it.
            return Bitmap.createBitmap(working, crop.x, crop.y, crop.size.width, crop.size.height).also { cropped = it }
        } finally {
            if (cropped !== working) working.recycle()
        }
    }

    private fun encodeCrop(
        frame: ReceiptCropFrame, pixelLimit: Long, byteLimit: Int, ensureActive: () -> Unit,
    ): ReceiptImageInput {
        val cropped = decodeCrop(frame, ensureActive)
        try {
            val croppedSize = ReceiptCropSize(cropped.width, cropped.height)
            val originalOutput = receiptCropOutputSize(croppedSize, maximumPixels = pixelLimit)
            val longest = maxOf(originalOutput.width, originalOutput.height)
            val format = if (imageType == ReceiptImageType.Png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            val profiles = if (imageType == ReceiptImageType.Png) pngProfiles else jpegProfiles
            for (profile in profiles) {
                ensureActive()
                val edge = maxOf(1, (longest * profile.scale).toInt())
                val size = receiptCropOutputSize(originalOutput, maximumEdge = edge, maximumPixels = pixelLimit)
                val scaled = Bitmap.createScaledBitmap(cropped, size.width, size.height, true)
                try {
                    val output = BoundedReceiptBytes(byteLimit)
                    val encoded = scaled.compress(format, profile.quality, output)
                    ensureActive()
                    if (!encoded || output.exceeded) continue
                    val bytes = output.toByteArray()
                    if (!imageType.matches(bytes)) throw invalidReceiptInput()
                    ensureActive()
                    return ReceiptImageInput(UUID.randomUUID().toString(), imageType, bytes, scaled.width, scaled.height)
                } finally {
                    if (scaled !== cropped) scaled.recycle()
                }
            }
        } finally {
            cropped.recycle()
        }
        throw invalidReceiptInput()
    }

    companion object {
        fun open(context: Context, uri: Uri, ensureActive: () -> Unit = {}): ReceiptCropMedia {
            val source = copyReceiptMediaSource(context, uri, ensureActive, receiptCropCache(context))
            var transferred = false
            try {
                val type = when (BoundedAttachmentBitmap.format(source)) {
                    AttachmentImageFormat.Jpeg -> ReceiptImageType.Jpeg
                    AttachmentImageFormat.Png -> ReceiptImageType.Png
                }
                ensureActive()
                val working = decodeReceiptCropSource(source)
                var preview: Bitmap? = null
                try {
                    ensureActive()
                    val size = ReceiptCropSize(working.width, working.height)
                    val small = receiptCropOutputSize(size, maximumEdge = receiptCropPreviewEdge)
                    val scaled = Bitmap.createScaledBitmap(working, small.width, small.height, true)
                    preview = scaled
                    ensureActive()
                    val session = ReceiptCropMedia(source, scaled, size, type)
                    transferred = true
                    return session
                } finally {
                    if (preview !== working || !transferred) working.recycle()
                    if (!transferred && preview !== working) preview?.recycle()
                }
            } finally {
                if (!transferred) source.delete()
            }
        }
    }
}

private val initializedCropCaches = mutableSetOf<File>()

/** At first use in this process, retire snapshots left by a previous process only in this cache. */
private fun receiptCropCache(context: Context): File = synchronized(initializedCropCaches) {
    val directory = File(context.applicationContext.cacheDir, "receipt-crop-v1")
    if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Receipt crop cache unavailable")
    if (directory !in initializedCropCaches) {
        directory.listFiles()?.forEach {
            if (it.isFile && it.name.startsWith("receipt-selection-") && it.extension == "tmp") it.delete()
        }
        initializedCropCaches += directory
    }
    directory
}

private fun decodeReceiptCropSource(source: File): Bitmap =
    BoundedAttachmentBitmap.decode(source, receiptCropWorkingEdge, maximumDecodedPixels = receiptCropMaxWorkingPixels)

private data class ReceiptCropProfile(val scale: Double, val quality: Int)
private val pngProfiles = listOf(1.0, 0.84, 0.70, 0.55).map { ReceiptCropProfile(it, 100) }
private val jpegProfiles = listOf(
    ReceiptCropProfile(1.0, 94),
    ReceiptCropProfile(1.0, 84),
    ReceiptCropProfile(0.84, 84),
    ReceiptCropProfile(0.70, 80),
    ReceiptCropProfile(0.55, 78),
)
