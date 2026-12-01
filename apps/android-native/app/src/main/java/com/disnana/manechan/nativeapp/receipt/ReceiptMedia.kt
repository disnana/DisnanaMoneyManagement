package com.disnana.manechan.nativeapp.receipt

import android.content.Context
import android.net.Uri
import com.disnana.manechan.nativeapp.attachments.AttachmentSourceLimit
import java.io.File
import java.io.IOException
import java.io.OutputStream

internal const val receiptMediaMaxEncodedBytes = 2L * 1024 * 1024

/** Snapshot the provider once. The caller owns this generated cache file after success. */
internal fun copyReceiptMediaSource(
    context: Context, uri: Uri, ensureActive: () -> Unit = {}, directory: File = context.cacheDir,
): File {
    if (uri.scheme != "content") throw invalidReceiptInput()
    ensureActive()
    val source = File.createTempFile("receipt-selection-", ".tmp", directory)
    var completed = false
    try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            source.outputStream().buffered().use { output ->
                val buffer = ByteArray(32 * 1024)
                var remaining = AttachmentSourceLimit
                while (true) {
                    ensureActive()
                    val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining + 1).toInt())
                    if (read == -1) break
                    if (read == 0) throw IOException("Receipt stream unavailable")
                    if (read > remaining) throw invalidReceiptInput()
                    output.write(buffer, 0, read)
                    remaining -= read
                }
            }
        } ?: throw invalidReceiptInput()
        ensureActive()
        completed = true
        return source
    } finally {
        if (!completed) source.delete()
    }
}

/** Reject oversized encodes before an unbounded byte array is retained. */
internal class BoundedReceiptBytes(private val limit: Int) : OutputStream() {
    init { require(limit in 1..receiptMediaMaxEncodedBytes.toInt()) }

    private var storage = ByteArray(minOf(64 * 1024, limit))
    private var size = 0
    var exceeded: Boolean = false
        private set

    override fun write(value: Int) {
        if (reserve(1)) storage[size++] = value.toByte()
    }

    override fun write(bytes: ByteArray, offset: Int, count: Int) {
        if (offset < 0 || count < 0 || offset > bytes.size - count) throw IndexOutOfBoundsException()
        if (!reserve(count)) return
        bytes.copyInto(storage, size, offset, offset + count)
        size += count
    }

    fun toByteArray(): ByteArray = storage.copyOf(size)

    private fun reserve(count: Int): Boolean {
        if (count > limit - size) exceeded = true
        if (exceeded) return false
        val needed = size + count
        if (needed > storage.size) storage = storage.copyOf(minOf(limit, maxOf(needed, storage.size * 2)))
        return true
    }
}
