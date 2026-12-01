package com.disnana.manechan.nativeapp.receipt

import android.content.Context
import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal fun receiptOwnerKey(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(Locale.ROOT, it) }

internal data class LocalReceiptSummary(
    val id: String,
    val savedAt: Long,
    val state: ReceiptJobState,
    val documentCount: Int,
    val merchant: String?,
)

private val merchantControl = Regex("[\\u0000-\\u001f\\u007f-\\u009f]")
private fun receiptMerchant(value: String): String = value.replace(merchantControl, " ").trim().let {
    val length = minOf(it.codePointCount(0, it.length), 100)
    it.substring(0, it.offsetByCodePoints(0, length))
}

private fun documents(job: ReceiptJob): Sequence<ReceiptDocument> =
    job.groups.asSequence().flatMap { it.documents.orEmpty().asSequence() }

private fun summarize(job: ReceiptJob, savedAt: Long): LocalReceiptSummary = LocalReceiptSummary(
    job.id, savedAt, job.state, documents(job).count(),
    documents(job).mapNotNull { it.merchant?.let(::receiptMerchant) }.firstOrNull(String::isNotEmpty),
)

/** Downloaded results are immutable, individually deletable, and outside Android device backup. */
internal class LocalReceiptResultStore(
    context: Context,
    override val accountId: String,
    private val clock: () -> Long = System::currentTimeMillis,
) : ReceiptRecoveryArchive {
    private val ownerKey = receiptOwnerKey(accountId)
    private val directory = File(File(context.noBackupFilesDir, "receipt-results-v2"), ownerKey)
    private val legacy = AtomicFile(File(File(context.noBackupFilesDir, "receipt-results-v1"), ownerKey))

    init { require(accountId.isNotBlank() && accountId.length <= 255) }

    fun list(): List<LocalReceiptSummary> = synchronized(lock) {
        val previous = migrateLegacy()
        if (!directory.isDirectory) return listOfNotNull(previous?.summary)
        val names = directory.list() ?: throw IOException("Receipt result store unavailable")
        val indexed = names.asSequence().map { it.removeSuffix(".bak") }
            .filter { it.endsWith(".result") }.map { it.removeSuffix(".result") }
            .filter(receiptIdentifier::matches).distinct().mapNotNull { id ->
                try { readFile(id) { summary(id, it) } } catch (_: IOException) { null }
            }
        (indexed.filter { it.id != previous?.job?.id } + listOfNotNull(previous?.summary))
            .sortedWith(compareByDescending<LocalReceiptSummary> { it.savedAt }.thenBy { it.id }).toList()
    }

    fun read(id: String): ReceiptJob? = synchronized(lock) {
        require(receiptIdentifier.matches(id))
        val previous = migrateLegacy()
        previous?.job?.takeIf { it.id == id } ?: readJob(id)
    }

    override fun readForRecovery(id: String): ReceiptJob? = try {
        read(id)
    } catch (_: IOException) {
        // A retained file must parse before it can replace a pending GET. A fresh GET can repair it.
        null
    }

    override fun retainThen(job: ReceiptJob, advance: () -> Boolean): Boolean = synchronized(lock) {
        save(job) && advance()
    }

    fun save(job: ReceiptJob): Boolean = synchronized(lock) {
        require(receiptIdentifier.matches(job.id))
        if (migrateLegacy()?.job?.id == job.id) return true
        val existing = try { readJob(job.id) } catch (_: IOException) { null }
        if (existing != null) return true
        if (!job.hasArchivableResult()) return false
        write(job, clock())
        true
    }

    fun delete(id: String): Unit = synchronized(lock) {
        require(receiptIdentifier.matches(id))
        if (migrateLegacy()?.job?.id == id) deleteChecked(legacy)
        deleteChecked(resultFile(id))
    }

    private fun deleteChecked(file: AtomicFile) {
        file.delete()
        val base = file.baseFile
        if (base.exists() || File(base.path + ".bak").exists() || File(base.path + ".new").exists()) {
            throw IOException("Receipt result was not deleted")
        }
    }

    private data class LegacyResult(val job: ReceiptJob, val summary: LocalReceiptSummary)

    private fun migrateLegacy(): LegacyResult? {
        val timestamp = legacy.baseFile.lastModified().takeIf { it in 1L..maxDateMillis } ?: clock()
        val job = try {
            legacy.openRead().use { source ->
                val data = readBounded(source, maxJobBytes + 65)
                val separator = data.indexOf('\n'.code.toByte())
                if (separator !in 1..64) throw IOException("Receipt result is unreadable")
                val id = data.copyOfRange(0, separator).toString(Charsets.US_ASCII)
                decodeJob(id, data.copyOfRange(separator + 1, data.size))
            }
        } catch (_: IOException) {
            return null
        }
        val existing = try { readJob(job.id) } catch (_: IOException) { null }
        if (existing == null) {
            try {
                write(job, timestamp)
            } catch (_: IOException) {
                return LegacyResult(job, summarize(job, timestamp))
            }
        }
        legacy.delete()
        return null
    }

    private fun readJob(id: String): ReceiptJob? = readFile(id) { input ->
        val metadata = summary(id, input)
        val job = decodeJob(id, readBounded(input, maxJobBytes))
        if (job.state != metadata.state || documents(job).count() != metadata.documentCount) {
            throw IOException("Receipt result is unreadable")
        }
        job
    }

    private inline fun <T> readFile(id: String, body: (DataInputStream) -> T): T? {
        val file = resultFile(id)
        val stream = try { file.openRead() } catch (_: FileNotFoundException) { return null }
        return DataInputStream(stream.buffered()).use(body)
    }

    private fun summary(id: String, input: DataInputStream): LocalReceiptSummary {
        val savedAt = input.readLong()
        val count = input.readInt()
        val stateName = input.readUTF()
        val state = ReceiptJobState.entries.firstOrNull { it.name == stateName }
        val merchant = receiptMerchant(input.readUTF()).ifEmpty { null }
        if (savedAt !in 1L..maxDateMillis || count <= 0 || state?.terminal != true) {
            throw IOException("Receipt result is unreadable")
        }
        return LocalReceiptSummary(id, savedAt, state, count, merchant)
    }

    private fun write(job: ReceiptJob, savedAt: Long) {
        val body = receiptLocalResultJson(job).toString().toByteArray(Charsets.UTF_8)
        if (body.size > maxJobBytes || savedAt !in 1L..maxDateMillis) throw IOException("Receipt result exceeds limit")
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Receipt result store unavailable")
        val file = resultFile(job.id)
        val stream = file.startWrite()
        try {
            val writer = DataOutputStream(stream)
            val metadata = summarize(job, savedAt)
            writer.writeLong(savedAt)
            writer.writeInt(metadata.documentCount)
            writer.writeUTF(job.state.name)
            writer.writeUTF(metadata.merchant.orEmpty())
            writer.write(body)
            writer.flush()
            stream.fd.sync()
            file.finishWrite(stream)
        } catch (error: IOException) {
            file.failWrite(stream)
            throw error
        }
        if (readJob(job.id) == null) throw IOException("Receipt result was not stored")
    }

    private fun resultFile(id: String) = AtomicFile(File(directory, "$id.result"))

    private fun decodeJob(id: String, body: ByteArray): ReceiptJob = try {
        if (!receiptIdentifier.matches(id)) throw IOException("Receipt result is unreadable")
        ReceiptJson.parseJob(body, id).takeIf(ReceiptJob::hasArchivableResult) ?: throw IOException("Receipt result is unreadable")
    } catch (_: Exception) {
        throw IOException("Receipt result is unreadable")
    }

    private fun readBounded(source: InputStream, limit: Int): ByteArray {
        val buffer = ByteArray(8192)
        val output = ByteArrayOutputStream()
        while (true) {
            val count = source.read(buffer)
            if (count < 0) return output.toByteArray()
            if (count > limit - output.size()) throw IOException("Receipt result exceeds limit")
            output.write(buffer, 0, count)
        }
    }

    private companion object {
        const val maxJobBytes = 2 * 1024 * 1024
        const val maxDateMillis = 8_640_000_000_000_000L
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
    })).put("payments", JSONArray(document.payments.map { payment ->
        JSONObject().put("method", payment.method ?: JSONObject.NULL)
            .put("brand", payment.brand ?: JSONObject.NULL)
            .put("issuer", payment.issuer ?: JSONObject.NULL)
            .put("last_four", payment.lastFour?.takeIf(receiptCardLastFour::matches) ?: JSONObject.NULL)
            .put("payment_label", payment.label ?: JSONObject.NULL)
            .put("amount_minor", payment.amountMinor ?: JSONObject.NULL)
    }))
