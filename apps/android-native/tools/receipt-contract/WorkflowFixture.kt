package com.disnana.manechan.nativeapp.receipt

import java.util.concurrent.CancellationException
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

private fun <T> sync(block: suspend () -> T): T {
    var answer: Result<T>? = null
    block.startCoroutine(object : Continuation<T> {
        override val context = EmptyCoroutineContext
        override fun resumeWith(result: Result<T>) { answer = result }
    })
    return checkNotNull(answer).getOrThrow()
}

private class MemoryStore : ReceiptPendingStore {
    val rows = mutableMapOf<String, PendingReceipt>()
    override fun read(accountId: String) = rows[accountId]
    override fun reserve(accountId: String, pending: PendingReceipt): Boolean =
        rows.putIfAbsent(accountId, pending) == null
    override fun clear(accountId: String, pending: PendingReceipt): Boolean =
        rows.remove(accountId, pending)
}

fun main() {
    var time = 1_000L
    val store = MemoryStore()
    val calls = mutableListOf<ReceiptTransportRequest>()
    var response = ReceiptTransportResponse(503, """{"error":"receipt_unavailable"}""".toByteArray())
    var cancelTransport = false
    val client = ReceiptClient { request ->
        calls += request
        val account = checkNotNull(request.expectedAccountId)
        check(account == "account-a")
        val durable = checkNotNull(store.read(account))
        check(request.path.endsWith(durable.id))
        if (cancelTransport) throw CancellationException("Fixture cancelled")
        response
    }
    fun workflow(accountId: String = "account-a", id: String = "job-a") =
        ReceiptWorkflow(client, store, accountId, { time }, { id })

    val limits = ReceiptLimits(4, 2, 4, 2000, 5000, 5000, 8000)
    val config = ReceiptConfig("trial", 1, limits, null, false, listOf(ReceiptTariff(ReceiptMode.Standard, "trial", 1000, null)))
    val image = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 4, 5, 6, 7, 8)
    val page1 = ReceiptImageInput("page-a", ReceiptImageType.Jpeg, image, 10, 10)
    val page2 = ReceiptImageInput("page-b", ReceiptImageType.Jpeg, image, 10, 10)
    val page3 = ReceiptImageInput("page-c", ReceiptImageType.Jpeg, image, 10, 10)
    val draft = ReceiptDraft().addPage("group-a", page1, limits)
        .addPage("group-a", page2, limits).addPage("group-b", page3, limits)
    check(ReceiptDraft().remainingImages(limits, null) == 4)
    check(draft.remainingImages(limits, null) == 1)
    check(draft.remainingImages(limits, "group-a") == 0)
    check(draft.remainingImages(limits, "group-b") == 1)
    check(draft.remainingImages(limits, "missing") == 0)
    val higherServerLimits = limits.copy(maxTotalImages = 16, maxGroups = 8)
    check(draft.remainingImages(higherServerLimits, null) == 1)
    val page4 = ReceiptImageInput("page-d", ReceiptImageType.Jpeg, image, 10, 10)
    check(draft.addPage("group-c", page4, higherServerLimits).remainingImages(higherServerLimits, null) == 0)
    check(draft.movePageUp("group-a", 1).groups[0].images.map { it.id } == listOf("page-b", "page-a"))
    check(draft.removePage("group-b", "page-c").groups.map { it.id } == listOf("group-a"))
    check(runCatching { draft.addPage("group-a", ReceiptImageInput("page-d", ReceiptImageType.Jpeg, image, 10, 10), limits) }.isFailure)

    val flow = workflow()
    val quote = config.quote(draft.imageCount)
    val started = sync { flow.submit(config, quote, draft.groups) }
    check(started is ReceiptProgress.Awaiting && calls.size == 1)
    check(!flow.finish(started))
    check(runCatching { sync { workflow(id = "job-b").submit(config, quote, draft.groups) } }.exceptionOrNull() is ReceiptApiException)
    check(calls.size == 1)
    check(sync { workflow("another-account").poll() } == null && calls.size == 1)

    val restarted = workflow(id = "never-used")
    response = ReceiptTransportResponse(404, """{"error":"receipt_not_found"}""".toByteArray())
    time += 119_999L
    check(sync { restarted.poll() } is ReceiptProgress.Awaiting)
    time++
    val absent = checkNotNull(sync { restarted.poll() })
    check(absent is ReceiptProgress.Absent && !restarted.needsPolling(absent))
    check(!restarted.finish(absent.copy()))
    check(restarted.finish(absent) && restarted.pending() == null)
    check(calls.map { it.method } == listOf(ReceiptHttpMethod.POST, ReceiptHttpMethod.GET, ReceiptHttpMethod.GET))

    response = ReceiptTransportResponse(402, """{"error":"insufficient_credit"}""".toByteArray())
    check(runCatching { sync { workflow().submit(config, quote, draft.groups) } }.exceptionOrNull() is ReceiptApiException)
    check(workflow().pending() == null)
    cancelTransport = true
    check(runCatching { sync { workflow().submit(config, quote, draft.groups) } }.exceptionOrNull() is CancellationException)
    check(workflow().pending()?.id == "job-a")
    cancelTransport = false

    response = ReceiptTransportResponse(200, """{"id":"job-a","state":"COMPLETED","accepted":true,"settled":true,"price_version":"trial","maximum_credit":3,"final_credit":3,"groups":[]}""".toByteArray())
    val retry = workflow()
    val observed = checkNotNull(sync { retry.poll() })
    check(observed is ReceiptProgress.Observed && observed.job.finalCredit == 3L)
    check(!retry.needsPolling(observed))
    check(retry.finish(observed) && retry.pending() == null)
    println("PASS draft group ordering, durable pending, restart recovery, no duplicate POST, confirmed close")
}
