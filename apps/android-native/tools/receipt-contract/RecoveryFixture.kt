package com.disnana.manechan.nativeapp.receipt

import java.io.IOException
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

private fun <T> syncRecovery(block: suspend () -> T): T {
    var completed: Result<T>? = null
    block.startCoroutine(object : Continuation<T> {
        override val context = EmptyCoroutineContext
        override fun resumeWith(result: Result<T>) { completed = result }
    })
    return checkNotNull(completed).getOrThrow()
}

private class PendingStore(private val events: MutableList<String>) : ReceiptPendingStore {
    var active: PendingReceipt? = null
    var failClear = false
    override fun read(accountId: String): PendingReceipt? = active
    override fun reserve(accountId: String, pending: PendingReceipt): Boolean = error("Unexpected POST")
    override fun clear(accountId: String, pending: PendingReceipt): Boolean {
        if (active != pending) return false
        events += "clear:${pending.id}"
        if (failClear) throw IOException("Cannot clear")
        active = null
        return true
    }
}

private class ResultArchive(override val accountId: String, private val events: MutableList<String>) : ReceiptRecoveryArchive {
    val durable = mutableMapOf<String, ReceiptJob>()
    var failSave = false
    var beforeAdvance: () -> Unit = {}
    override fun readForRecovery(id: String): ReceiptJob? = durable[id]
    override fun retainThen(job: ReceiptJob, advance: () -> Boolean): Boolean {
        if (failSave) throw IOException("Cannot save")
        durable.putIfAbsent(job.id, job)
        events += "durable:${job.id}"
        beforeAdvance()
        return advance()
    }
}

fun main() {
    val owner = "fixture-account"
    val pointer = PendingReceipt("result-1", 1_000L)
    val events = mutableListOf<String>()
    val store = PendingStore(events).also { it.active = pointer }
    val archive = ResultArchive(owner, events)
    var authorized = true
    val canContinue = { authorized }
    var onGet: () -> Unit = {}
    var settled = true
    var expired = false
    val client = ReceiptClient { request ->
        check(request.method == ReceiptHttpMethod.GET)
        check(request.expectedAccountId == owner && request.path.endsWith("/${pointer.id}"))
        events += "get:${pointer.id}"
        onGet()
        val body = """{"id":"${pointer.id}","state":"COMPLETED","accepted":true,"settled":$settled,"price_version":"trial","maximum_credit":1,"final_credit":1,"result_expired":$expired,"groups":[{"id":"paper","state":"COMPLETED","result":{"documents":[{"source_image_ids":["g1-p1"],"document_type":"itemized_receipt","status":"success","quality_reason":null,"merchant":"Fixture","date":"2026-11-24","currency":"JPY","subtotal_minor":100,"discount_minor":null,"tax_minor":null,"total_minor":100,"items":[],"payments":[]}]}}]}"""
        ReceiptTransportResponse(200, body.toByteArray())
    }
    val flow = ReceiptWorkflow(client, store, owner)
    fun recover() = syncRecovery { flow.recover(archive, canContinue) }

    archive.failSave = true
    check(runCatching(::recover).exceptionOrNull() is IOException)
    check(store.active == pointer && events == listOf("get:${pointer.id}"))
    archive.failSave = false
    events.clear()
    store.failClear = true
    check(runCatching(::recover).exceptionOrNull() is IOException)
    check(store.active == pointer && archive.durable.containsKey(pointer.id))
    check(events == listOf("get:${pointer.id}", "durable:${pointer.id}", "clear:${pointer.id}"))

    // Restart after durable save but before the matching pointer was removed. No network is necessary.
    events.clear()
    store.failClear = false
    val restarted = ReceiptWorkflow(client, store, owner)
    val retained = checkNotNull(syncRecovery { restarted.recover(archive, canContinue) })
    check(retained.archived && retained.progress is ReceiptProgress.Observed && store.active == null)
    check(events == listOf("durable:${pointer.id}", "clear:${pointer.id}"))
    check(recover() == null)

    events.clear()
    archive.durable.clear()
    store.active = pointer
    onGet = { authorized = false }
    check(recover() == null && store.active == pointer && archive.durable.isEmpty())
    check(events == listOf("get:${pointer.id}"))
    authorized = true
    onGet = { store.active = pointer.copy(startedAtMillis = 2_000L) }
    check(recover() == null && store.active?.startedAtMillis == 2_000L && archive.durable.isEmpty())
    onGet = {}
    store.active = pointer
    archive.beforeAdvance = { authorized = false }
    check(recover() == null && store.active == pointer && archive.durable.containsKey(pointer.id))
    authorized = true
    archive.beforeAdvance = { store.active = pointer.copy(startedAtMillis = 2_000L) }
    check(recover() == null && store.active?.startedAtMillis == 2_000L && archive.durable.containsKey(pointer.id))
    archive.beforeAdvance = {}
    store.active = pointer

    archive.durable.clear()
    settled = false
    check(recover()?.archived == false && store.active == pointer && archive.durable.isEmpty())
    settled = true
    expired = true
    check(recover()?.archived == false && store.active == pointer && archive.durable.isEmpty())
    expired = false

    events.clear()
    check(runCatching { syncRecovery { flow.recover(ResultArchive("different-account", events), canContinue) } }.exceptionOrNull() is IllegalArgumentException)
    check(events.isEmpty())
    val progress = checkNotNull(syncRecovery { flow.poll() })
    check(!flow.finish(progress) && store.active == pointer)
    check(flow.finish(progress, archive) && store.active == null)
    check(events == listOf("get:${pointer.id}", "durable:${pointer.id}", "clear:${pointer.id}"))
    println("PASS recovery ordering, archive and pointer failures, cached resume, authorization, and explicit close")
}
