package com.disnana.manechan.nativeapp.receipt

import java.time.Instant
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

fun main() {
    val test: suspend () -> Unit = {
        val instant = Instant.parse("2026-12-01T01:02:03Z")
        var nanos = 0L
        var preference = false
        var probeCalls = 0
        val diagnostics = ReceiptDiagnostics(
            false, "untrusted node\nprivate",
            persistEnabled = { preference = it; true },
            checkWithoutImage = {
                if (++probeCalls == 1) ReceiptProbeResult()
                else ReceiptProbeResult(ReceiptTraceOutcome.HttpError, 503, "0123456789abcdef-NRT")
            },
            clock = { instant }, nanoTime = { nanos },
        )
        check(diagnostics.begin(ReceiptTraceOperation.Upload) == null)
        check(!diagnostics.probe() && probeCalls == 0)
        diagnostics.setEnabled(true)
        check(preference && diagnostics.probe() && diagnostics.snapshot.value.entries.isEmpty())
        check(!diagnostics.probe())
        check(diagnostics.snapshot.value.entries.single() ==
            "2026-12-01T01:02:03Z probe/challenge node=- 0ms http_error HTTP=503 ray=0123456789abcdef-NRT")
        val discarded = checkNotNull(diagnostics.begin(ReceiptTraceOperation.Poll))
        diagnostics.clear()
        discarded.report(ReceiptTraceOutcome.NetworkError, null, null)
        check(diagnostics.snapshot.value.entries.isEmpty())
        val duplicate = checkNotNull(diagnostics.begin(ReceiptTraceOperation.Config))
        nanos += 13_400_000L
        duplicate.report(ReceiptTraceOutcome.InvalidResponse, 999, "raw header\nprivate-token")
        duplicate.report(ReceiptTraceOutcome.NetworkError, null, null)
        check(diagnostics.snapshot.value.entries.single().endsWith("node=- 13ms invalid_response"))
        repeat(42) { index ->
            checkNotNull(diagnostics.begin(ReceiptTraceOperation.Upload))
                .report(ReceiptTraceOutcome.HttpError, 450 + index, null)
        }
        val recent = diagnostics.snapshot.value.entries
        check(recent.size == 40 && recent.first().endsWith("HTTP=452") && recent.last().endsWith("HTTP=491"))
        val sinceDisable = checkNotNull(diagnostics.begin(ReceiptTraceOperation.Poll))
        diagnostics.setEnabled(false)
        check(!preference && diagnostics.snapshot.value.entries.isEmpty())
        diagnostics.setEnabled(true)
        sinceDisable.report(ReceiptTraceOutcome.NetworkError, null, null)
        check(diagnostics.snapshot.value.entries.isEmpty())

        var response = ReceiptTransportResponse(404,
            """{"error":"receipt_not_found","private":"do not store"}""".toByteArray(), "0123456789abcdef-NRT")
        val client = ReceiptClient({ response }, diagnostics)
        check(runCatching { client.getJob("private-job-id", "private-account-id") }.exceptionOrNull() is ReceiptApiException)
        response = ReceiptTransportResponse(200, """{"unexpected":"private response body"}""".toByteArray())
        check(runCatching { client.fetchConfig() }.exceptionOrNull() is ReceiptApiException)
        response = ReceiptTransportResponse(200,
            """{"price_version":"test","credits_per_image":1,"max_groups":1,"max_images_per_group":1,"max_total_images":1,"max_image_bytes":1024,"max_total_image_bytes":1024,"max_image_pixels":1024,"max_json_bytes":2048}""".toByteArray())
        check(client.fetchConfig().priceVersion == "test")
        val logged = diagnostics.snapshot.value.entries
        check(logged.size == 2 && "poll/request" in logged[0] && "HTTP=404" in logged[0])
        check("config/request" in logged[1] && "invalid_response HTTP=200" in logged[1])
        check(logged.none { "private" in it || "do not store" in it })
        val restarted = ReceiptDiagnostics(preference, "offline-qa", { true }, { ReceiptProbeResult() })
        check(restarted.snapshot.value.enabled && restarted.snapshot.value.entries.isEmpty())
        println("PASS diagnostics opt-in, failure-only probe, redaction, capped log, stale trace fencing and restart")
    }
    test.startCoroutine(object : Continuation<Unit> {
        override val context = EmptyCoroutineContext
        override fun resumeWith(result: Result<Unit>) { result.getOrThrow() }
    })
}
