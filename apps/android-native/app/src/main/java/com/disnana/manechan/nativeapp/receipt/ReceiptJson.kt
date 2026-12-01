package com.disnana.manechan.nativeapp.receipt

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.time.Instant
import java.time.OffsetDateTime
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

private val timestampPattern =
    Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{1,9})?(?:Z|[+-][0-9]{2}:[0-9]{2})")
internal const val maxResultDocuments = 16
private const val maxResultItems = 200
private const val maxResultPayments = 20

internal object ReceiptJson {
    fun parseConfig(body: ByteArray): ReceiptConfig {
        val raw = parseObject(body)
        val version = raw.identifier("price_version")
        val credits = raw.integer("credits_per_image", 1)
        val modes = if (raw.has("modes")) {
            raw.array("modes", ReceiptMode.entries.size) { value ->
                val item = value.asObject()
                ReceiptTariff(
                    mode = ReceiptMode.parse(item.string("id")) ?: invalid(),
                    priceVersion = item.identifier("price_version"),
                    maxWaitSeconds = item.integer("max_wait_seconds", 1),
                    milliCreditsPerImage = item.integer("millicredits_per_image", 1),
                )
            }.also {
                if (it.isEmpty() || it.map(ReceiptTariff::mode).toSet().size != it.size) invalid()
            }
        } else {
            if (credits > maxExactInteger / 1_000) invalid()
            listOf(ReceiptTariff(ReceiptMode.Standard, version, credits * 1_000, null))
        }
        return ReceiptConfig(
            priceVersion = version,
            creditsPerImage = credits,
            limits = ReceiptLimits(
                maxGroups = raw.integer("max_groups", 1),
                maxImagesPerGroup = raw.integer("max_images_per_group", 1),
                maxTotalImages = raw.integer("max_total_images", 1),
                maxImageBytes = raw.integer("max_image_bytes", 1),
                maxTotalImageBytes = raw.integer("max_total_image_bytes", 1),
                maxImagePixels = raw.integer("max_image_pixels", 1),
                maxJsonBytes = raw.integer("max_json_bytes", 1),
            ),
            resultRetentionSeconds = if (raw.has("result_retention_seconds")) {
                raw.integer("result_retention_seconds", 1)
            } else null,
            intakePaused = raw.optionalBoolean("intake_paused"),
            modes = modes,
        )
    }

    fun parseJob(body: ByteArray, expectedId: String): ReceiptJob {
        val raw = parseObject(body)
        val id = raw.identifier("id")
        if (id != expectedId) invalid()
        return ReceiptJob(
            id = id,
            state = raw.jobState(),
            accepted = raw.boolean("accepted"),
            settled = raw.boolean("settled"),
            priceVersion = raw.identifier("price_version"),
            maximumCredit = raw.integer("maximum_credit", 0),
            finalCredit = raw.nullableInteger("final_credit", 0),
            mode = if (raw.has("mode")) ReceiptMode.parse(raw.string("mode")) ?: invalid() else null,
            deadline = if (raw.has("deadline")) parseTime(raw.string("deadline")) else null,
            resultExpiresAt = if (raw.has("result_expires_at")) {
                raw.nullableString("result_expires_at")?.let(::parseTime)
            } else null,
            resultExpired = raw.optionalBoolean("result_expired"),
            groups = raw.array("groups", 4) { value ->
                val group = value.asObject()
                ReceiptGroupResult(
                    id = group.identifier("id"),
                    state = group.jobState(),
                    documents = if (group.has("result")) {
                        group.get("result").asObject().array("documents", maxResultDocuments) {
                            parseDocument(it.asObject())
                        }
                    } else null,
                    errorCode = if (group.has("error_code")) group.string("error_code") else null,
                )
            },
        )
    }

    fun errorCode(body: ByteArray): String? =
        runCatching { parseObject(body).string("error").takeIf(receiptErrorCode::matches) }.getOrNull()

    private fun parseDocument(value: JSONObject): ReceiptDocument = ReceiptDocument(
        sourceImageIds = value.array("source_image_ids", 4) { it.asString() }.also { if (it.isEmpty()) invalid() },
        documentType = value.string("document_type"),
        status = ReceiptDocumentStatus.parse(value.string("status")) ?: invalid(),
        quality = value.nullableString("quality_reason")?.let { reason ->
            ReceiptQuality.entries.firstOrNull { it.wireName == reason } ?: invalid()
        },
        merchant = value.nullableString("merchant"),
        date = value.nullableString("date"),
        currency = value.nullableString("currency"),
        subtotalMinor = value.nullableInteger("subtotal_minor"),
        discountMinor = value.nullableInteger("discount_minor"),
        taxMinor = value.nullableInteger("tax_minor"),
        totalMinor = value.nullableInteger("total_minor"),
        items = value.array("items", maxResultItems) {
            val item = it.asObject()
            ReceiptItem(item.nullableString("name"), item.nullableInteger("amount_minor"))
        },
        payments = value.array("payments", maxResultPayments) {
            val payment = it.asObject()
            ReceiptPayment(
                method = payment.nullableString("method"),
                brand = payment.nullableString("brand"),
                issuer = payment.nullableString("issuer"),
                lastFour = payment.nullableString("last_four")?.takeIf(receiptCardLastFour::matches),
                label = payment.nullableString("payment_label"),
                amountMinor = payment.nullableInteger("amount_minor"),
            )
        },
    )

    private fun parseObject(body: ByteArray): JSONObject {
        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(body)).toString()
        checkNesting(text)
        val tokener = JSONTokener(text)
        val value = tokener.nextValue().asObject()
        if (tokener.nextClean() != '\u0000') invalid()
        return value
    }

    private fun checkNesting(text: String) {
        var depth = 0
        var inString = false
        var escaped = false
        for (character in text) {
            if (inString) {
                if (character < ' ') invalid()
                if (escaped) escaped = false
                else if (character == '\\') escaped = true
                else if (character == '"') inString = false
            } else {
                when (character) {
                    '"' -> inString = true
                    '{', '[' -> if (++depth > 32) invalid()
                    '}', ']' -> if (--depth < 0) invalid()
                    '/', '#', '\'', '\u0000' -> invalid()
                }
            }
        }
        if (depth != 0 || inString) invalid()
    }

    private fun parseTime(value: String): Instant {
        if (!timestampPattern.matches(value)) invalid()
        return OffsetDateTime.parse(value).toInstant()
    }

    private fun JSONObject.jobState(): ReceiptJobState {
        val state = string("state")
        return ReceiptJobState.entries.firstOrNull { it.name == state } ?: invalid()
    }

    private fun JSONObject.identifier(key: String): String = string(key).takeIf(receiptIdentifier::matches) ?: invalid()
    private fun JSONObject.string(key: String): String = get(key).asString()
    private fun JSONObject.boolean(key: String): Boolean = get(key) as? Boolean ?: invalid()
    private fun JSONObject.optionalBoolean(key: String): Boolean = if (has(key)) boolean(key) else false
    private fun JSONObject.integer(key: String, minimum: Long): Long = get(key).asInteger(minimum)
    private fun JSONObject.nullableInteger(key: String, minimum: Long = -maxExactInteger): Long? =
        get(key).let { if (it === JSONObject.NULL) null else it.asInteger(minimum) }

    private fun JSONObject.nullableString(key: String): String? =
        get(key).let { if (it === JSONObject.NULL) null else it.asString().also { text -> if (text.length > 1_024) invalid() } }

    private inline fun <T> JSONObject.array(key: String, limit: Int, read: (Any?) -> T): List<T> {
        val array = get(key) as? JSONArray ?: invalid()
        if (array.length() > limit) invalid()
        return List(array.length()) { read(array.get(it)) }
    }

    private fun Any?.asObject(): JSONObject = this as? JSONObject ?: invalid()
    private fun Any?.asString(): String = this as? String ?: invalid()

    private fun Any?.asInteger(minimum: Long): Long {
        val number = (this as? Number)?.toDouble() ?: invalid()
        val integer = number.toLong()
        if (!number.isFinite() || integer !in minimum..maxExactInteger || integer.toDouble() != number) invalid()
        return integer
    }

    private fun invalid(): Nothing = throw JSONException("Invalid receipt response")
}
