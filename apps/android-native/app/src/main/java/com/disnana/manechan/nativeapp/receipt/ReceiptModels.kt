package com.disnana.manechan.nativeapp.receipt

import java.time.Instant

enum class ReceiptMode(val wireName: String) {
    Standard("standard"), Background("background"), Batch("batch");

    companion object {
        internal fun parse(value: String) = entries.firstOrNull { it.wireName == value }
    }
}

enum class ReceiptJobState(val terminal: Boolean) {
    QUEUED(false), CLAIMED(false), SUBMITTING(false), SUBMISSION_UNKNOWN(false), PROCESSING(false),
    SETTLING(false), COMPLETED(true), PARTIAL(true), FAILED(true), CANCELLED(true), EXPIRED(true),
}

enum class ReceiptDocumentStatus(val wireName: String) {
    Success("success"), Partial("partial"), OutOfScope("out_of_scope"), Unreadable("unreadable");

    companion object {
        internal fun parse(value: String) = entries.firstOrNull { it.wireName == value }
    }
}

enum class ReceiptQuality(val wireName: String) { Blur("blur"), Glare("glare") }

enum class ReceiptImageType(val mimeType: String) {
    Jpeg("image/jpeg"), Png("image/png");

    internal fun matches(bytes: ByteArray): Boolean = when (this) {
        Jpeg -> bytes.size >= 8 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() &&
            bytes[2] == 0xff.toByte()
        Png -> bytes.size >= pngSignature.size && pngSignature.indices.all { bytes[it] == pngSignature[it] }
    }

    private companion object {
        val pngSignature = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
    }
}

data class ReceiptTariff(
    val mode: ReceiptMode,
    val priceVersion: String,
    val milliCreditsPerImage: Long,
    val maxWaitSeconds: Long?,
)

data class ReceiptLimits(
    val maxGroups: Long,
    val maxImagesPerGroup: Long,
    val maxTotalImages: Long,
    val maxImageBytes: Long,
    val maxTotalImageBytes: Long,
    val maxImagePixels: Long,
    val maxJsonBytes: Long,
)

data class ReceiptConfig(
    val priceVersion: String,
    val creditsPerImage: Long,
    val limits: ReceiptLimits,
    val resultRetentionSeconds: Long?,
    val intakePaused: Boolean,
    val modes: List<ReceiptTariff>,
) {
    fun quote(imageCount: Int, mode: ReceiptMode? = null): ReceiptQuote {
        if (imageCount <= 0 || imageCount.toLong() > limits.maxTotalImages) throw invalidReceiptInput()
        val tariff = if (mode == null) modes.firstOrNull { it.mode == ReceiptMode.Standard } ?: modes.firstOrNull()
        else modes.firstOrNull { it.mode == mode }
        if (tariff == null) throw ReceiptApiException(409, "quote_changed")
        if (tariff.milliCreditsPerImage !in 1..maxExactInteger / imageCount) throw invalidReceiptInput()
        val milliCredits = tariff.milliCreditsPerImage * imageCount
        val maximumCredit = milliCredits / 1_000 + if (milliCredits % 1_000 == 0L) 0 else 1
        return ReceiptQuote(tariff.mode, tariff.priceVersion, imageCount, maximumCredit)
    }
}

data class ReceiptQuote(
    val mode: ReceiptMode,
    val priceVersion: String,
    val imageCount: Int,
    val maximumCredit: Long,
)

/** Image bytes are private to the picker/transport flow. Do not log or persist them as diagnostics. */
class ReceiptImageInput(
    val id: String,
    val type: ReceiptImageType,
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
)

data class ReceiptGroupInput(val id: String, val images: List<ReceiptImageInput>)

data class ReceiptJob(
    val id: String,
    val state: ReceiptJobState,
    val accepted: Boolean,
    val settled: Boolean,
    val priceVersion: String,
    val maximumCredit: Long,
    val finalCredit: Long?,
    val mode: ReceiptMode?,
    val deadline: Instant?,
    val resultExpiresAt: Instant?,
    val resultExpired: Boolean,
    val groups: List<ReceiptGroupResult>,
)

internal fun ReceiptJob.hasArchivableResult(): Boolean = state.terminal && settled && !resultExpired &&
    groups.any { !it.documents.isNullOrEmpty() }

internal interface ReceiptRecoveryArchive {
    val accountId: String

    /** Only return an intact archived result for this account and job. */
    fun readForRecovery(id: String): ReceiptJob?

    /** Verify durable retention before advancing the matching pending pointer under the archive's write lock. */
    fun retainThen(job: ReceiptJob, advance: () -> Boolean): Boolean
}

data class ReceiptGroupResult(
    val id: String,
    val state: ReceiptJobState,
    val documents: List<ReceiptDocument>?,
    val errorCode: String?,
)

data class ReceiptDocument(
    val sourceImageIds: List<String>,
    val documentType: String,
    val status: ReceiptDocumentStatus,
    val quality: ReceiptQuality?,
    val merchant: String?,
    val date: String?,
    val currency: String?,
    val subtotalMinor: Long?,
    val discountMinor: Long?,
    val taxMinor: Long?,
    val totalMinor: Long?,
    val items: List<ReceiptItem>,
    val payments: List<ReceiptPayment>,
)

data class ReceiptItem(val name: String?, val amountMinor: Long?)

data class ReceiptPayment(
    val method: String?,
    val brand: String?,
    val issuer: String?,
    val lastFour: String?,
    val label: String?,
    val amountMinor: Long?,
)

internal const val maxExactInteger = 9_007_199_254_740_991L
internal val receiptIdentifier = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")
internal val receiptCardLastFour = Regex("[0-9]{4}")
internal val receiptErrorCode = Regex("[a-z][a-z0-9_]{0,63}")

internal fun invalidReceiptInput() = ReceiptApiException(400, "invalid_receipt_request")
