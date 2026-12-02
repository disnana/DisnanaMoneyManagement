package com.disnana.manechan.nativeapp.receipt

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

private const val owner = "receiver-qa-account"
private val receipt = PendingReceipt("foreground-fixture", 1L)
private val waitingJob = """{"id":"${receipt.id}","state":"PROCESSING","accepted":true,"settled":false,"price_version":"trial","maximum_credit":1,"final_credit":null,"mode":"standard","groups":[{"id":"paper","state":"PROCESSING"}]}"""
private val completedJob = """{"id":"${receipt.id}","state":"COMPLETED","accepted":true,"settled":true,"price_version":"trial","maximum_credit":1,"final_credit":1,"mode":"standard","groups":[{"id":"paper","state":"COMPLETED","result":{"documents":[{"source_image_ids":["g1-p1"],"document_type":"itemized_receipt","status":"success","quality_reason":null,"merchant":"Foreground fixture","date":"2026-11-24","currency":"JPY","subtotal_minor":100,"discount_minor":null,"tax_minor":null,"total_minor":100,"items":[],"payments":[]}]}}]}"""

private class ReceiverFixture(suspended: suspend (ReceiptTransportRequest) -> ReceiptTransportResponse) :
    ReceiptPendingStore, ReceiptRecoveryArchive {
    override val accountId = owner
    var pointer: PendingReceipt? = null
    val archive = ConcurrentHashMap<String, ReceiptJob>()
    val events = CopyOnWriteArrayList<String>()
    @Volatile var pointerReadFailures = 0
    var failFirstArchive = false
    var failFirstClear = false
    val receiver = ReceiptReceiver(
        ReceiptWorkflow(ReceiptClient { request ->
            check(request.expectedAccountId == owner && request.path.endsWith(receipt.id))
            check(pointer == receipt)
            events += request.method.name
            suspended(request)
        }, this, owner, { 1L }, { receipt.id }),
        this,
    ) { delay ->
        delays.send(delay)
        advance.receive()
    }
    val delays = Channel<Long>(Channel.UNLIMITED)
    val advance = Channel<Unit>(Channel.UNLIMITED)

    override fun read(accountId: String): PendingReceipt? {
        check(accountId == owner)
        if (pointerReadFailures > 0) {
            pointerReadFailures--
            throw IOException("Pending fixture temporarily unavailable")
        }
        return pointer
    }

    override fun reserve(accountId: String, pending: PendingReceipt): Boolean {
        check(accountId == owner)
        if (pointer != null) return false
        pointer = pending
        return true
    }

    override fun clear(accountId: String, pending: PendingReceipt): Boolean {
        check(accountId == owner)
        if (pointer != pending) return false
        if (failFirstClear) {
            failFirstClear = false
            events += "clear-failed"
            throw IOException("Could not retire fixture pointer")
        }
        events += "clear"
        pointer = null
        return true
    }

    override fun readForRecovery(id: String): ReceiptJob? = archive[id]

    override fun retainThen(job: ReceiptJob, advance: () -> Boolean): Boolean {
        if (failFirstArchive) {
            failFirstArchive = false
            throw IOException("Archive fixture temporarily unavailable")
        }
        archive[job.id] = job
        events += "archive"
        return advance()
    }
}

private fun fixtureReply(body: String) = ReceiptTransportResponse(200, body.toByteArray(Charsets.UTF_8))

fun main() = runBlocking {
    withTimeout(5_000L) {
        // Open the receipt route briefly, then leave it while a result is still pending.
        val terminal = AtomicBoolean()
        val reviewing = AtomicBoolean(true)
        val outside = ReceiverFixture { request ->
            check(request.method == ReceiptHttpMethod.GET)
            fixtureReply(if (terminal.get()) completedJob else waitingJob)
        }
        outside.pointer = receipt
        val watcher = launch { outside.receiver.watch({ true }, reviewing::get) }
        check(outside.delays.receive() == 2_500L)
        reviewing.set(false)
        outside.advance.send(Unit)
        check(outside.delays.receive() == 5_000L)
        terminal.set(true)
        outside.advance.send(Unit)
        outside.receiver.state.first { it.archived?.id == receipt.id }
        check(outside.archive.keys == setOf(receipt.id) && outside.pointer == null)
        check(outside.events == listOf("GET", "GET", "GET", "archive", "clear"))
        watcher.cancelAndJoin()

        // A lock/background/account switch invalidates the in-flight GET before it reaches storage.
        val authorized = AtomicBoolean(true)
        val requested = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val gate = ReceiverFixture {
            requested.complete(Unit)
            release.await()
            fixtureReply(completedJob)
        }
        gate.pointer = receipt
        val locked = launch { gate.receiver.watch(authorized::get) { false } }
        requested.await()
        authorized.set(false)
        release.complete(Unit)
        locked.cancelAndJoin()
        check(gate.archive.isEmpty() && gate.pointer == receipt)
        authorized.set(true)
        val unlocked = launch { gate.receiver.watch(authorized::get) { false } }
        gate.receiver.state.first { it.archived?.id == receipt.id }
        check(gate.events == listOf("GET", "GET", "archive", "clear"))
        unlocked.cancelAndJoin()

        // The watcher remains idle until the screen reserves a pointer, and cannot replay its POST.
        val submit = ReceiverFixture { request ->
            fixtureReply(if (request.method == ReceiptHttpMethod.POST) waitingJob else completedJob)
        }
        val receiving = launch { submit.receiver.watch({ true }) { true } }
        submit.receiver.state.first { it.loaded }
        check(submit.events.isEmpty())
        val limits = ReceiptLimits(4, 2, 4, 2000, 5000, 5000, 8000)
        val config = ReceiptConfig("trial", 1, limits, null, false, listOf(ReceiptTariff(ReceiptMode.Standard, "trial", 1_000, null)))
        val page = ReceiptImageInput("page-1", ReceiptImageType.Jpeg,
            byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 4, 5, 6, 7, 8), 10, 10)
        submit.receiver.submit(config, config.quote(1), listOf(ReceiptGroupInput("paper", listOf(page))))
        submit.receiver.state.first { it.archived?.id == receipt.id }
        check(submit.events == listOf("POST", "GET", "archive", "clear"))
        receiving.cancelAndJoin()

        // Foreground receives local I/O errors too. Once a result is durable,
        // retrying pointer removal must reuse it rather than send another GET.
        val interrupted = ReceiverFixture { fixtureReply(completedJob) }.apply {
            pointer = receipt
            pointerReadFailures = 1
            failFirstArchive = true
            failFirstClear = true
        }
        val retrying = launch { interrupted.receiver.watch({ true }) { false } }
        check(interrupted.delays.receive() == 5_000L)
        check(interrupted.receiver.state.value.failure == ReceiptReceiveFailure.PendingStorage)
        check(interrupted.events.isEmpty())
        interrupted.advance.send(Unit)
        check(interrupted.delays.receive() == 10_000L)
        check(interrupted.receiver.state.value.failure == ReceiptReceiveFailure.ResultStorage)
        check(interrupted.events == listOf("GET"))
        interrupted.advance.send(Unit)
        check(interrupted.delays.receive() == 20_000L)
        check(interrupted.events == listOf("GET", "GET", "archive", "clear-failed"))
        interrupted.advance.send(Unit)
        interrupted.receiver.state.first { it.archived?.id == receipt.id }
        check(interrupted.events == listOf("GET", "GET", "archive", "clear-failed", "archive", "clear"))
        check(interrupted.pointer == null)
        retrying.cancelAndJoin()

        val unavailable = ReceiverFixture { error("Polling should not start before the pointer can be read") }.apply {
            pointer = receipt
            pointerReadFailures = 7
        }
        val bounded = launch { unavailable.receiver.watch({ true }) { false } }
        for (expected in listOf(5_000L, 10_000L, 20_000L, 40_000L, 60_000L)) {
            check(unavailable.delays.receive() == expected)
            unavailable.advance.send(Unit)
        }
        check(withTimeoutOrNull(100L) { unavailable.delays.receive() } == null)
        check(unavailable.pointerReadFailures == 1 && unavailable.events.isEmpty() && unavailable.pointer == receipt)
        bounded.cancelAndJoin()
    }
    println("PASS foreground receipt handoff, cancellation, bounded storage recovery and no duplicate POST")
}
