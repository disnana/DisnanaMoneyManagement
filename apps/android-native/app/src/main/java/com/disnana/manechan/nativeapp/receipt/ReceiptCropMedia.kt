package com.disnana.manechan.nativeapp.receipt

import android.annotation.TargetApi
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import com.disnana.manechan.nativeapp.attachments.AttachmentException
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
    private val platformPhoto: Boolean,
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
        val working = decodeReceiptCropSource(source, platformPhoto)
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
        var scaled = cropped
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
                // JPEG tries a lower quality at the same size before reducing resolution.
                if (scaled.width != size.width || scaled.height != size.height) {
                    val previous = scaled
                    scaled = cropped
                    if (previous !== cropped) previous.recycle()
                    scaled = Bitmap.createScaledBitmap(cropped, size.width, size.height, true)
                }
                val output = BoundedReceiptBytes(byteLimit)
                val encoded = scaled.compress(format, profile.quality, output)
                ensureActive()
                if (!encoded || output.exceeded) continue
                val bytes = output.toByteArray()
                if (!imageType.matches(bytes)) throw invalidReceiptInput()
                ensureActive()
                return ReceiptImageInput(UUID.randomUUID().toString(), imageType, bytes, scaled.width, scaled.height)
            }
        } finally {
            if (scaled !== cropped) scaled.recycle()
            cropped.recycle()
        }
        throw invalidReceiptInput()
    }

    companion object {
        fun open(
            context: Context, uri: Uri, allowPlatformPhoto: Boolean = false, ensureActive: () -> Unit = {},
        ): ReceiptCropMedia {
            val source = copyReceiptMediaSource(context, uri, ensureActive, receiptCropCache(context))
            var transferred = false
            try {
                val type = when (try {
                    BoundedAttachmentBitmap.format(source)
                } catch (error: AttachmentException) {
                    if (!allowPlatformPhoto || Build.VERSION.SDK_INT < 28) throw error
                    null
                }) {
                    AttachmentImageFormat.Jpeg -> ReceiptImageType.Jpeg
                    AttachmentImageFormat.Png -> ReceiptImageType.Png
                    null -> null
                }
                ensureActive()
                val working = decodeReceiptCropSource(source, platformPhoto = type == null)
                var preview: Bitmap? = null
                try {
                    ensureActive()
                    val size = ReceiptCropSize(working.width, working.height)
                    val small = receiptCropOutputSize(size, maximumEdge = receiptCropPreviewEdge)
                    val scaled = Bitmap.createScaledBitmap(working, small.width, small.height, true)
                    preview = scaled
                    ensureActive()
                    val session = ReceiptCropMedia(source, scaled, size, type ?: ReceiptImageType.Jpeg, type == null)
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

private fun decodeReceiptCropSource(source: File, platformPhoto: Boolean): Bitmap {
    if (platformPhoto && Build.VERSION.SDK_INT >= 28) return decodePlatformReceiptPhoto(source)
    return BoundedAttachmentBitmap.decode(source, receiptCropWorkingEdge, maximumDecodedPixels = receiptCropMaxWorkingPixels)
}

@TargetApi(28)
private fun decodePlatformReceiptPhoto(source: File): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
        val (width, height) = info.size.let { it.width to it.height }
        // JPEG and PNG must pass the same validation as files, including the APNG rejection.
        if (info.isAnimated || info.mimeType in setOf("image/jpeg", "image/png") ||
            width !in 1..32_768 || height !in 1..32_768 || width.toLong() * height > 200_000_000L
        ) throw invalidReceiptInput()
        val size = receiptCropOutputSize(width, height, receiptCropWorkingEdge, receiptCropMaxWorkingPixels)
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        decoder.setTargetSize(size.width, size.height)
    }

private data class ReceiptCropProfile(val scale: Double, val quality: Int)
private val pngProfiles = listOf(1.0, 0.84, 0.70, 0.55).map { ReceiptCropProfile(it, 100) }
private val jpegProfiles = listOf(
    ReceiptCropProfile(1.0, 94),
    ReceiptCropProfile(1.0, 84),
    ReceiptCropProfile(0.84, 84),
    ReceiptCropProfile(0.70, 80),
    ReceiptCropProfile(0.55, 78),
)
