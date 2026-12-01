package com.disnana.manechan.nativeapp.receipt

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest

/** Stores opaque job pointers outside Android cloud backup. No images, credentials or result data. */
internal class LocalReceiptPendingStore(context: Context) : ReceiptPendingStore {
    private val directory = File(context.noBackupFilesDir, "receipt-pending")

    override fun read(accountId: String): PendingReceipt? = synchronized(fileLock) {
        read(file(accountId), owner(accountId))
    }

    override fun reserve(accountId: String, pending: PendingReceipt): Boolean = synchronized(fileLock) {
        val owner = owner(accountId)
        val file = file(accountId)
        if (read(file, owner) != null) return@synchronized false
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Receipt store unavailable")

        val output = file.startWrite()
        try {
            output.write("1\n$owner\n${pending.id}\n${pending.startedAtMillis}".toByteArray(Charsets.UTF_8))
            output.fd.sync()
            file.finishWrite(output)
        } catch (error: IOException) {
            file.failWrite(output)
            throw error
        }
        if (read(file, owner) != pending) throw IOException("Receipt pointer was not saved")
        true
    }

    override fun clear(accountId: String, pending: PendingReceipt): Boolean = synchronized(fileLock) {
        val owner = owner(accountId)
        val file = file(accountId)
        if (read(file, owner) != pending) return@synchronized false
        file.delete()
        if (read(file, owner) != null) throw IOException("Receipt pointer was not cleared")
        true
    }

    private fun file(accountId: String): AtomicFile = AtomicFile(File(directory, owner(accountId)))

    private fun owner(accountId: String): String {
        require(accountId.isNotBlank() && accountId.length <= 255)
        return MessageDigest.getInstance("SHA-256").digest(accountId.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> (byte.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    private fun read(file: AtomicFile, owner: String): PendingReceipt? {
        val bytes = try {
            file.openRead().use { input ->
                val buffer = ByteArray(512)
                var count = 0
                while (count < buffer.size) {
                    val next = input.read(buffer, count, buffer.size - count)
                    if (next == -1) break
                    count += next
                }
                if (count == buffer.size) throw IOException("Invalid receipt pointer")
                buffer.copyOf(count)
            }
        } catch (error: FileNotFoundException) {
            if (file.baseFile.exists()) throw error
            return null
        }
        val fields = bytes.toString(Charsets.UTF_8).split('\n')
        val id = fields.getOrNull(2)
        val startedAt = fields.getOrNull(3)?.toLongOrNull()
        if (fields.size != 4 || fields[0] != "1" || fields[1] != owner || id == null ||
            !receiptIdentifier.matches(id) || startedAt == null || startedAt !in 1..maxExactInteger
        ) throw IOException("Invalid receipt pointer")
        return PendingReceipt(id, startedAt)
    }

    private companion object { val fileLock = Any() }
}
