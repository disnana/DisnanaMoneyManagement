package com.disnana.manechan.nativeapp.receipt

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import org.json.JSONObject

private fun <T> runSync(block: suspend () -> T): T {
    var answer: Result<T>? = null
    block.startCoroutine(object : Continuation<T> {
        override val context = EmptyCoroutineContext
        override fun resumeWith(result: Result<T>) { answer = result }
    })
    return checkNotNull(answer).getOrThrow()
}

private fun expectError(code: String, uncertain: Boolean = false, block: () -> Unit) {
    val error = runCatching(block).exceptionOrNull() as? ReceiptApiException
    check(error?.code == code && error.mayHaveCommitted == uncertain) { "Unexpected receipt error" }
}

fun main() {
    val configJson = """{
      "price_version":"trial-v1","credits_per_image":1,
      "max_groups":4,"max_images_per_group":4,"max_total_images":4,
      "max_image_bytes":2097152,"max_total_image_bytes":3145728,
      "max_image_pixels":12000000,"max_json_bytes":4194304,"result_retention_seconds":86400
    }"""
    val modesJson = configJson.trim().dropLast(1) + """,
      "modes":[{"id":"standard","price_version":"trial-v1","max_wait_seconds":20,"millicredits_per_image":1000},
      {"id":"background","price_version":"flex-v1","max_wait_seconds":7200,"millicredits_per_image":650}]}"""
    val pending = """{"id":"receipt-1","state":"SUBMISSION_UNKNOWN","accepted":true,"settled":false,
        "price_version":"flex-v1","mode":"background","maximum_credit":2,"final_credit":null,
        "deadline":"2026-12-01T12:30:45.123456789+09:00","groups":[{"id":"group-a","state":"PROCESSING"}]}"""
    val complete = """{"id":"receipt-1","state":"PARTIAL","accepted":true,"settled":true,
      "price_version":"flex-v1","mode":"background","maximum_credit":2,"final_credit":1,"result_expired":false,
      "result_expires_at":"2026-12-01T12:30:45Z",
      "groups":[{"id":"group-a","state":"COMPLETED","result":{"documents":[{
      "source_image_ids":["photo-a"],"document_type":"payment_receipt","status":"partial","quality_reason":"blur",
      "merchant":"店","date":"2026-12-01","currency":"JPY","subtotal_minor":null,"discount_minor":null,"tax_minor":50,
      "total_minor":150,"items":[{"name":"商品","amount_minor":150}],"payments":[{"method":"card","brand":null,
      "issuer":null,"last_four":"6789","payment_label":null,"amount_minor":150}]}]}}]}"""

    var result = ReceiptTransportResponse(200, modesJson.toByteArray())
    var failure: ReceiptTransportFailure? = null
    var last: ReceiptTransportRequest? = null
    var calls = 0
    val client = ReceiptClient(ReceiptTransport {
        last = it
        calls += 1
        failure?.let { error -> throw error }
        result
    })

    val config = runSync { client.fetchConfig() }
    check(last?.path == "/v1/ai/receipt-config" && last?.method == ReceiptHttpMethod.GET && last?.body == null)
    check(last?.challengeWindowMillis == 5_000L && last?.deadlineMillis == 30_000L)
    check(ReceiptJson.parseConfig(configJson.toByteArray()).quote(3).maximumCredit == 3L)
    val quote = config.quote(3, ReceiptMode.Background)
    check(quote.maximumCredit == 2L && quote.priceVersion == "flex-v1")

    val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xe0.toByte(), 1, 2, 3, 4)
    val groups = listOf(ReceiptGroupInput("group-a", listOf("photo-a", "photo-b", "photo-c").map {
        ReceiptImageInput(it, ReceiptImageType.Jpeg, jpeg, 640, 480)
    }))
    expectError("invalid_receipt_request") { client.prepareSubmission("../../bad", "account-a", config, quote, groups) }
    expectError("quote_changed") { client.prepareSubmission("receipt-1", "account-a", config, quote.copy(maximumCredit = 1), groups) }
    expectError("receipt_intake_paused") {
        client.prepareSubmission("receipt-1", "account-a", config.copy(intakePaused = true), quote, groups)
    }
    val submission = client.prepareSubmission("receipt-1", "account-a", config, quote, groups)
    result = ReceiptTransportResponse(202, pending.toByteArray())
    val job = runSync { client.submit(submission) }
    check(job.state == ReceiptJobState.SUBMISSION_UNKNOWN && !job.state.terminal && job.finalCredit == null)
    val request = checkNotNull(last)
    check(request.path == "/v1/ai/receipt-jobs/receipt-1" && request.expectedAccountId == "account-a")
    check(request.deadlineMillis == 80_000L && request.challengeWindowMillis == 60_000L)
    val payload = JSONObject(request.body)
    check(payload.getLong("maximum_credit") == 2L && payload.getString("mode") == "background")
    val images = payload.getJSONObject("request").getJSONArray("groups").getJSONObject(0).getJSONArray("images")
    check(images.length() == 3 && images.getJSONObject(0).getString("data").startsWith("/9j/"))

    result = ReceiptTransportResponse(200, complete.toByteArray())
    val document = runSync { client.getJob("receipt-1", "account-a") }.groups[0].documents?.single()
    check(document?.merchant == "店" && document.quality == ReceiptQuality.Blur && document.payments.single().lastFour == "6789")
    check(last?.method == ReceiptHttpMethod.GET && last?.expectedAccountId == "account-a")

    val before = calls
    result = ReceiptTransportResponse(503, """{"error":"receipt_intake_paused"}""".toByteArray())
    expectError("receipt_intake_paused") { runSync { client.submit(submission) } }
    result = ReceiptTransportResponse(503, """{"error":"receipt_unavailable"}""".toByteArray())
    expectError("receipt_unavailable", true) { runSync { client.submit(submission) } }
    result = ReceiptTransportResponse(202, pending.replace("receipt-1", "wrong-id").toByteArray())
    expectError("invalid_receipt_response", true) { runSync { client.submit(submission) } }
    failure = ReceiptTransportFailure(null, "receipt_timeout", true)
    expectError("receipt_timeout", true) { runSync { client.submit(submission) } }
    failure = ReceiptTransportFailure(null, "receipt_timeout", false)
    expectError("receipt_timeout") { runSync { client.submit(submission) } }
    check(calls == before + 5)
    failure = null
    result = ReceiptTransportResponse(200, (configJson + "[0]").toByteArray())
    expectError("invalid_receipt_response") { runSync { client.fetchConfig() } }
    result = ReceiptTransportResponse(200, ("[".repeat(40) + "]".repeat(40)).toByteArray())
    expectError("invalid_receipt_response") { runSync { client.fetchConfig() } }
    result = ReceiptTransportResponse(200, configJson.replace("12000000", "9007199254740992").toByteArray())
    expectError("invalid_receipt_response") { runSync { client.fetchConfig() } }
    println("PASS receipt contract fixtures")
}
