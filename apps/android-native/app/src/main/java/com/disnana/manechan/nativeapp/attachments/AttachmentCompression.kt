package com.disnana.manechan.nativeapp.attachments

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.DigestOutputStream
import java.security.MessageDigest
import kotlin.math.roundToInt

internal const val AttachmentLimit = 4
internal const val AttachmentMaxBytes = 8L * 1024 * 1024
internal const val AttachmentSourceLimit = 32L * 1024 * 1024

internal class AttachmentException(message: String) : IOException(message)

internal enum class CompressionMode(val title: String, val detail: String) {
    Automatic("自動", "画像の形式に合わせて圧縮します"),
    Lossless("可逆 PNG", "解像度を保ち、PNGで保存します"),
    Lossy("非可逆 JPEG", "JPEGで保存して容量を抑えます"),
}

internal enum class CompressionPreset(val title: String) {
    Speed("速さ優先"),
    Balanced("バランス"),
    Smaller("圧縮率優先"),
}

internal data class AttachmentCompressionSettings(
    val mode: CompressionMode = CompressionMode.Automatic,
    val preset: CompressionPreset = CompressionPreset.Balanced,
) {
    fun save(context: Context) {
        context.getSharedPreferences(Preferences, Context.MODE_PRIVATE).edit()
            .putString("mode", mode.name).putString("preset", preset.name).apply()
    }

    companion object {
        private const val Preferences = "transaction-attachment-compression"

        fun load(context: Context): AttachmentCompressionSettings {
            val preferences = context.getSharedPreferences(Preferences, Context.MODE_PRIVATE)
            return AttachmentCompressionSettings(
                CompressionMode.entries.firstOrNull { it.name == preferences.getString("mode", null) }
                    ?: CompressionMode.Automatic,
                CompressionPreset.entries.firstOrNull { it.name == preferences.getString("preset", null) }
                    ?: CompressionPreset.Balanced,
            )
        }
    }
}

internal enum class AttachmentImageFormat(val extension: String, val compressFormat: Bitmap.CompressFormat) {
    Jpeg("jpg", Bitmap.CompressFormat.JPEG),
    Png("png", Bitmap.CompressFormat.PNG),
}

internal val PngSignature = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)

internal object BoundedAttachmentBitmap {
    private fun invalidImage(): Nothing = throw AttachmentException("JPEGまたはPNGの静止画像を選んでください。")

    fun format(file: File, lossless: Boolean = false): AttachmentImageFormat {
        if (file.length() < 8) invalidImage()
        return RandomAccessFile(file, "r").use { input ->
            val signature = ByteArray(8).also(input::readFully)
            when {
                signature.contentEquals(PngSignature) -> {
                    validatePng(input, lossless)
                    AttachmentImageFormat.Png
                }
                signature[0] == 0xff.toByte() && signature[1] == 0xd8.toByte() &&
                    signature[2] == 0xff.toByte() -> AttachmentImageFormat.Jpeg
                else -> invalidImage()
            }
        }
    }

    private fun validatePng(input: RandomAccessFile, lossless: Boolean) {
        val length = input.length()
        if (length < 45 || input.readInt() != 13 || input.readInt() != 0x49484452) invalidImage()
        input.seek(24)
        val bitDepth = input.readUnsignedByte()
        if (lossless && bitDepth == 16) {
            throw AttachmentException("可逆保存には8ビット以下のPNGを選んでください。")
        }
        input.seek(33)
        repeat(256) {
            if (input.filePointer + 12 > length) invalidImage()
            val payload = input.readInt().toLong() and 0xffffffffL
            val type = input.readInt()
            val next = input.filePointer + payload + 4
            if (next > length) invalidImage()
            when (type) {
                0x49444154 -> return // IDAT
                0x6163544c, 0x6663544c, 0x66644154 -> invalidImage() // APNG
            }
            input.seek(next)
        }
        invalidImage()
    }

    fun decode(
        file: File, maximumEdge: Int, fullResolution: Boolean = false, maximumDecodedPixels: Long = 12_500_000L,
    ): Bitmap {
        require(maximumEdge in 1..4096 && maximumDecodedPixels in 1..12_500_000L)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        val longest = maxOf(width, height)
        val pixels = width.toLong() * height
        if (width !in 1..32_768 || height !in 1..32_768 || pixels > 200_000_000L) invalidImage()
        if (fullResolution && (longest > maximumEdge || pixels > maximumDecodedPixels)) {
            throw AttachmentException("可逆 PNGの解像度上限を超えています。圧縮設定を変更するか、小さい画像を選んでください。")
        }
        var sampling = 1
        if (!fullResolution) {
            // Codec sampling uses powers of two. Bound the decoded allocation before any exact resize.
            while ((longest + sampling - 1) / sampling > maximumEdge * 3 / 2 ||
                (width + sampling - 1) / sampling * ((height + sampling - 1) / sampling).toLong() > maximumDecodedPixels
            ) sampling *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampling
            inPreferredConfig = Bitmap.Config.ARGB_8888
            if (fullResolution && bounds.outMimeType == "image/png") {
                inPremultiplied = false
            } else {
                inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
            }
        }
        val bitmap = BitmapFactory.decodeFile(file.path, options) ?: invalidImage()
        val transformed = try {
            val orientation = if (bounds.outMimeType == "image/jpeg") jpegOrientation(file) else Matrix()
            val scale = maximumEdge.toFloat() / maxOf(bitmap.width, bitmap.height)
            if (scale < 1f) orientation.postScale(scale, scale)
            if (orientation.isIdentity) bitmap else Bitmap.createBitmap(
                bitmap, 0, 0, bitmap.width, bitmap.height, orientation, true,
            )
        } catch (exception: Exception) {
            bitmap.recycle()
            throw exception
        }
        if (transformed !== bitmap) bitmap.recycle()
        return transformed
    }

    private fun jpegOrientation(file: File): Matrix {
        val value = try {
            ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } catch (_: IOException) {
            ExifInterface.ORIENTATION_NORMAL
        }
        return Matrix().apply {
            when (value) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
            }
        }
    }
}

private data class EncodingProfile(val edge: Int, val quality: Int)
private val balanced = listOf(EncodingProfile(3072, 92), EncodingProfile(2304, 85), EncodingProfile(1440, 80))

internal class EncodedAttachment(val format: AttachmentImageFormat, val digest: ByteArray)

internal fun encodeAttachmentCandidate(destination: File, encode: (OutputStream) -> Boolean): ByteArray? {
    val digest = MessageDigest.getInstance("SHA-256")
    val encoded = DigestOutputStream(destination.outputStream(), digest).buffered().use(encode)
    return if (encoded && destination.length() in 1L..AttachmentMaxBytes) digest.digest() else null
}

internal fun compressAttachment(source: File, destination: File, settings: AttachmentCompressionSettings): EncodedAttachment {
    val lossless = settings.mode == CompressionMode.Lossless
    val input = BoundedAttachmentBitmap.format(source, lossless)
    val output = when (settings.mode) {
        CompressionMode.Automatic -> input
        CompressionMode.Lossless -> AttachmentImageFormat.Png
        CompressionMode.Lossy -> AttachmentImageFormat.Jpeg
    }
    val profiles = when (settings.mode) {
        CompressionMode.Lossless -> listOf(EncodingProfile(4096, 100))
        CompressionMode.Automatic -> balanced
        CompressionMode.Lossy -> when (settings.preset) {
            CompressionPreset.Speed -> listOf(EncodingProfile(2048, 88))
            CompressionPreset.Balanced -> balanced
            CompressionPreset.Smaller -> listOf(EncodingProfile(1600, 76), EncodingProfile(1280, 70))
        }
    }

    val original = BoundedAttachmentBitmap.decode(source, profiles.first().edge, lossless)
    try {
        for (profile in profiles) {
            val scale = profile.edge.toFloat() / maxOf(original.width, original.height)
            val bitmap = if (scale >= 1f) original else Bitmap.createScaledBitmap(
                original, (original.width * scale).roundToInt().coerceAtLeast(1),
                (original.height * scale).roundToInt().coerceAtLeast(1), true,
            )
            try {
                val digest = encodeAttachmentCandidate(destination) {
                    bitmap.compress(output.compressFormat, profile.quality, it)
                }
                if (digest != null) return EncodedAttachment(output, digest)
            } finally {
                if (bitmap !== original) bitmap.recycle()
            }
        }
    } finally {
        original.recycle()
    }
    throw AttachmentException("8 MiB以内に保存できませんでした。圧縮設定を変更するか、小さい画像を選んでください。")
}
