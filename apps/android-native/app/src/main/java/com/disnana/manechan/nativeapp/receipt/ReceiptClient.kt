package com.disnana.manechan.nativeapp.receipt

import java.io.IOException
import java.util.Base64
import java.util.concurrent.CancellationException

private const val configPath = "/v1/ai/receipt-config"
private const val receiptJobsPath = "/v1/ai/receipt-jobs/"
private const val maxClientJsonBytes = 4 * 1024 * 1024
private const val maxConfigResponseBytes = 64 * 1024
private const val maxJobResponseBytes = 2 * 1024 * 1024

internal enum class ReceiptTraceOperation { Config, Upload, Poll, Probe }
internal enum class ReceiptTraceOutcome { HttpError, Timeout, Cancelled, NetworkError, InvalidResponse }

internal fun interface ReceiptTraceRecorder {
    fun begin(operation: ReceiptTraceOperation): ReceiptTraceFailure?
}

internal fun interface ReceiptTraceFailure {
    fun report(outcome: ReceiptTraceOutcome, status: Int?, rayId: String?)
}

enum class ReceiptHttpMethod { GET, POST }

/** The transport signs and sends these exact UTF-8 bytes, without reserializing the body. */
class ReceiptTransportRequest internal constructor(
    val method: ReceiptHttpMethod,
    val path: String,
    val body: String?,
    val expectedAccountId: String?,
    val challengeWindowMillis: Long,
    val deadlineMillis: Long,
    val maxResponseBytes: Int,
)

class ReceiptTransportResponse(val status: Int, val body: ByteArray, val rayId: String? = null)

/**
 * A native implementation must use the current authorized direct-node session and reject account
 * changes before sending. Refresh if necessary and acquire /auth/challenge for the exact method,
 * path and lowercase SHA-256 of [ReceiptTransportRequest.body] encoded as UTF-8 (or empty GET).
 *
 * Validate the issuer and challenge window, sign with the Android device key, and send the bearer
 * and X-Mane-Issuer/Challenge/Request-Id/Device-Signature headers. Reject redirects, bound body
 * reads and enforce the overall deadline including proof acquisition and response reading.
 *
 * Session restore, Credential Manager, Play Integrity and /auth/node reassignment belong to the
 * account layer. Route failover is allowed only before receipt upload bytes may have committed.
 * Throw [ReceiptTransportFailure] with a truthful [ReceiptTransportFailure.mayHaveCommitted] on
 * timeout/network failure. Do not log tokens, signed proof, uploaded image bytes or results.
 */
fun interface ReceiptTransport {
    suspend fun execute(request: ReceiptTransportRequest): ReceiptTransportResponse
}

class ReceiptTransportFailure(
    val status: Int?,
    val code: String,
    val mayHaveCommitted: Boolean,
) : IOException("Receipt transport failed")

class ReceiptApiException(
    val status: Int?,
    val code: String,
    val mayHaveCommitted: Boolean = false,
) : Exception(code)

/** Holds the job ID, account and exact body for polling or a deliberately authorized same-body retry. */
class ReceiptSubmission internal constructor(
    val id: String,
    val quote: ReceiptQuote,
    internal val request: ReceiptTransportRequest,
)

/** No requests are sent unless an authorized transport is supplied. */
class ReceiptClient internal constructor(
    private val transport: ReceiptTransport, private val traces: ReceiptTraceRecorder?,
) {
    constructor(transport: ReceiptTransport) : this(transport, null)

    suspend fun fetchConfig(): ReceiptConfig =
        execute(get(configPath, null, maxConfigResponseBytes), ReceiptJson::parseConfig)

    fun prepareSubmission(
        jobId: String,
        accountId: String,
        config: ReceiptConfig,
        approvedQuote: ReceiptQuote,
        groups: List<ReceiptGroupInput>,
    ): ReceiptSubmission {
        val path = jobPath(jobId)
        if (accountId.isEmpty() || accountId.length > 255) throw invalidReceiptInput()
        if (config.intakePaused) throw ReceiptApiException(503, "receipt_intake_paused")

        val limits = config.limits
        if (groups.isEmpty() || groups.size.toLong() > limits.maxGroups) throw invalidReceiptInput()
        val groupIds = HashSet<String>()
        var images = 0
        var totalBytes = 0L
        var totalEncodedBytes = 0L
        for (group in groups) {
            if (!receiptIdentifier.matches(group.id) || !groupIds.add(group.id) ||
                group.images.isEmpty() || group.images.size.toLong() > limits.maxImagesPerGroup
            ) throw invalidReceiptInput()
            val imageIds = HashSet<String>()
            for (image in group.images) {
                val size = image.bytes.size.toLong()
                if (!receiptIdentifier.matches(image.id) || !imageIds.add(image.id) ||
                    image.width < 1 || image.height < 1 || image.width.toLong() * image.height > limits.maxImagePixels ||
                    size > limits.maxImageBytes || !image.type.matches(image.bytes)
                ) throw invalidReceiptInput()
                images += 1
                totalBytes += size
                totalEncodedBytes += ((size + 2) / 3) * 4
                if (images.toLong() > limits.maxTotalImages || totalBytes > limits.maxTotalImageBytes ||
                    totalEncodedBytes > maxClientJsonBytes
                ) throw invalidReceiptInput()
            }
        }

        val currentQuote = config.quote(images, approvedQuote.mode)
        if (!receiptIdentifier.matches(currentQuote.priceVersion) || currentQuote != approvedQuote) {
            throw ReceiptApiException(409, "quote_changed")
        }
        val emptyDataLength = encodeGroups(groups, withImages = false).length
        if (emptyDataLength + totalEncodedBytes > minOf(maxClientJsonBytes.toLong(), limits.maxJsonBytes)) {
            throw invalidReceiptInput()
        }
        // Identifiers passed the ASCII whitelist above. Mode and MIME strings are fixed enums.
        // Build this constrained JSON directly so Base64 '/' does not need extra escapes.
        val body = """{"maximum_credit":${currentQuote.maximumCredit},"price_version":"${currentQuote.priceVersion}","mode":"${currentQuote.mode.wireName}","request":${encodeGroups(groups, withImages = true)}}"""
        return ReceiptSubmission(
            id = jobId,
            quote = currentQuote,
            request = ReceiptTransportRequest(
                method = ReceiptHttpMethod.POST, path = path, body = body, expectedAccountId = accountId,
                challengeWindowMillis = 60_000, deadlineMillis = 80_000, maxResponseBytes = maxJobResponseBytes,
            ),
        )
    }

    suspend fun submit(submission: ReceiptSubmission): ReceiptJob =
        execute(submission.request) { ReceiptJson.parseJob(it, submission.id) }

    suspend fun getJob(id: String, expectedAccountId: String): ReceiptJob {
        if (expectedAccountId.isEmpty() || expectedAccountId.length > 255) throw invalidReceiptInput()
        return execute(get(jobPath(id), expectedAccountId, maxJobResponseBytes)) { ReceiptJson.parseJob(it, id) }
    }

    private suspend fun <T> execute(request: ReceiptTransportRequest, parse: (ByteArray) -> T): T {
        val posting = request.method == ReceiptHttpMethod.POST
        val trace = traces?.begin(when {
            request.path == configPath -> ReceiptTraceOperation.Config
            posting -> ReceiptTraceOperation.Upload
            else -> ReceiptTraceOperation.Poll
        })
        val response = try {
            transport.execute(request)
        } catch (error: CancellationException) {
            trace?.report(ReceiptTraceOutcome.Cancelled, null, null)
            throw error
        } catch (error: ReceiptTransportFailure) {
            val code = error.code.takeIf(receiptErrorCode::matches) ?: errorCode(error.status)
            val outcome = when {
                code == "receipt_timeout" || error.status == 408 -> ReceiptTraceOutcome.Timeout
                error.status != null -> ReceiptTraceOutcome.HttpError
                else -> ReceiptTraceOutcome.NetworkError
            }
            trace?.report(outcome, error.status, null)
            val paused = error.status == 503 && code == "receipt_intake_paused"
            throw ReceiptApiException(error.status, code, posting && error.mayHaveCommitted && !paused)
        } catch (_: IOException) {
            trace?.report(ReceiptTraceOutcome.NetworkError, null, null)
            // The transport did not identify the phase. Do not retry an ambiguous upload.
            throw ReceiptApiException(null, "receipt_unavailable", posting)
        }
        if (response.body.size > request.maxResponseBytes) {
            trace?.report(ReceiptTraceOutcome.InvalidResponse, response.status, response.rayId)
            throw ReceiptApiException(response.status, "invalid_receipt_response", posting)
        }
        if (response.status !in 200..299) {
            trace?.report(ReceiptTraceOutcome.HttpError, response.status, response.rayId)
            val code = ReceiptJson.errorCode(response.body) ?: errorCode(response.status)
            val paused = response.status == 503 && code == "receipt_intake_paused"
            val ambiguous = response.status in 300..399 || response.status == 408 || response.status >= 500
            throw ReceiptApiException(response.status, code, posting && ambiguous && !paused)
        }
        return try {
            parse(response.body)
        } catch (_: Exception) {
            trace?.report(ReceiptTraceOutcome.InvalidResponse, response.status, response.rayId)
            throw ReceiptApiException(response.status, "invalid_receipt_response", posting)
        }
    }

    private fun get(path: String, accountId: String?, maxBytes: Int) =
        ReceiptTransportRequest(ReceiptHttpMethod.GET, path, null, accountId, 5_000, 30_000, maxBytes)

    private fun jobPath(id: String): String {
        if (!receiptIdentifier.matches(id)) throw invalidReceiptInput()
        return receiptJobsPath + id
    }

    private fun errorCode(status: Int?): String = when (status) {
        400 -> "invalid_receipt_request"
        401 -> "login_required"
        402 -> "insufficient_credit"
        404 -> "receipt_not_found"
        409 -> "request_conflict"
        else -> "receipt_unavailable"
    }

    private fun encodeGroups(groups: List<ReceiptGroupInput>, withImages: Boolean) = buildString {
        val encoder = Base64.getEncoder()
        append("{\"groups\":[")
        groups.forEachIndexed { groupIndex, group ->
            if (groupIndex > 0) append(',')
            append("{\"id\":\"").append(group.id).append("\",\"images\":[")
            group.images.forEachIndexed { imageIndex, image ->
                if (imageIndex > 0) append(',')
                append("{\"id\":\"").append(image.id).append("\",\"mime_type\":\"").append(image.type.mimeType)
                append("\",\"data\":\"")
                if (withImages) append(encoder.encodeToString(image.bytes))
                append("\"}")
            }
            append("]}")
        }
        append("]}")
    }
}
