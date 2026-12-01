package com.disnana.manechan.nativeapp.receipt

import android.content.Context
import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal fun receiptOwnerKey(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(Locale.ROOT, it) }

/** One recent paper result per account. Stored outside device backup, without images or card numbers. */
internal class LocalReceiptResultStore(context: Context, accountId: String) {
    private val directory = File(context.noBackupFilesDir, "receipt-results-v1")
    private val file = AtomicFile(File(directory, receiptOwnerKey(accountId)))

    fun read(): ReceiptJob? = synchronized(lock) {
        val input = try { file.openRead() } catch (_: FileNotFoundException) { return null }
        val data = input.use { source ->
            val buffer = ByteArray(8192)
            val output = ByteArrayOutputStream()
            while (true) {
                val count = source.read(buffer)
                if (count < 0) break
                if (count > maxBytes - output.size()) throw IOException("Receipt result exceeds limit")
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        val separator = data.indexOf('\n'.code.toByte())
        if (separator !in 1..64) throw IOException("Receipt result is unreadable")
        val id = data.copyOfRange(0, separator).toString(Charsets.US_ASCII)
        return try {
            ReceiptJson.parseJob(data.copyOfRange(separator + 1, data.size), id)
                .takeIf { it.state.terminal && it.settled && !it.resultExpired }
                ?: throw IOException("Receipt result is unreadable")
        } catch (_: Exception) {
            throw IOException("Receipt result is unreadable")
        }
    }

    fun save(job: ReceiptJob): Unit = synchronized(lock) {
        if (!job.state.terminal || !job.settled || job.resultExpired || job.groups.none { !it.documents.isNullOrEmpty() }) return
        val bytes = "${job.id}\n${receiptLocalResultJson(job)}".toByteArray(Charsets.UTF_8)
        if (bytes.size > maxBytes) throw IOException("Receipt result exceeds limit")
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Receipt result store unavailable")
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
            file.finishWrite(stream)
        } catch (error: IOException) {
            file.failWrite(stream)
            throw error
        }
        if (read()?.id != job.id) throw IOException("Receipt result was not stored")
    }

    fun delete(id: String): Unit = synchronized(lock) {
        if (read()?.id == id) file.delete()
        if (read()?.id == id) throw IOException("Receipt result was not deleted")
    }

    private companion object {
        const val maxBytes = 2 * 1024 * 1024 + 65
        val lock = Any()
    }
}

internal fun receiptLocalResultJson(job: ReceiptJob): JSONObject = JSONObject()
    .put("id", job.id).put("state", job.state.name)
    .put("accepted", job.accepted).put("settled", job.settled).put("price_version", job.priceVersion)
    .put("maximum_credit", job.maximumCredit).put("final_credit", job.finalCredit ?: JSONObject.NULL)
    .put("mode", job.mode?.wireName).put("result_expired", false)
    .put("groups", JSONArray(job.groups.map { group ->
        JSONObject().put("id", group.id).put("state", group.state.name)
            .put("error_code", group.errorCode).put("result", group.documents?.let { documents ->
                JSONObject().put("documents", JSONArray(documents.map(::localDocumentJson)))
            })
    }))

private fun localDocumentJson(document: ReceiptDocument): JSONObject = JSONObject()
    .put("source_image_ids", JSONArray(document.sourceImageIds)).put("document_type", document.documentType)
    .put("status", document.status.wireName).put("quality_reason", document.quality?.wireName ?: JSONObject.NULL)
    .put("merchant", document.merchant ?: JSONObject.NULL).put("date", document.date ?: JSONObject.NULL)
    .put("currency", document.currency ?: JSONObject.NULL).put("subtotal_minor", document.subtotalMinor ?: JSONObject.NULL)
    .put("discount_minor", document.discountMinor ?: JSONObject.NULL).put("tax_minor", document.taxMinor ?: JSONObject.NULL)
    .put("total_minor", document.totalMinor ?: JSONObject.NULL)
    .put("items", JSONArray(document.items.map { item ->
        JSONObject().put("name", item.name ?: JSONObject.NULL).put("amount_minor", item.amountMinor ?: JSONObject.NULL)
    })).put("payments", JSONArray())
