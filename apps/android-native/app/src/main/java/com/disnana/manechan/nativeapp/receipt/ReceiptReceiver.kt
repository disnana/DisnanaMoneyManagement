package com.disnana.manechan.nativeapp.receipt

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class ReceiptArchiveEvent(val revision: Int, val id: String)

internal data class ReceiptReceiverState(
    val loaded: Boolean = false,
    val pending: PendingReceipt? = null,
    val progress: ReceiptProgress? = null,
    val failure: ReceiptReceiveFailure? = null,
    val archived: ReceiptArchiveEvent? = null,
)

internal sealed interface ReceiptReceiveFailure {
    data object PendingStorage : ReceiptReceiveFailure
    data object ResultStorage : ReceiptReceiveFailure
    class Request(val cause: ReceiptApiException) : ReceiptReceiveFailure
}

/** One receiver per connected account, shared across the receipt route and the unlocked app. */
internal class ReceiptReceiver(
    private val workflow: ReceiptWorkflow,
    private val archive: ReceiptRecoveryArchive,
    private val wait: suspend (Long) -> Unit = { delay(it) },
) {
    private val serial = Mutex()
    private val mutableState = MutableStateFlow(ReceiptReceiverState())
    private val requests = MutableStateFlow(0L)
    val state = mutableState.asStateFlow()

    fun recheck() { requests.update { it + 1 } }

    suspend fun submit(config: ReceiptConfig, quote: ReceiptQuote, groups: List<ReceiptGroupInput>) {
        serial.withLock {
            try {
                val result = withContext(Dispatchers.IO) { workflow.submit(config, quote, groups) }
                mutableState.update { it.copy(loaded = true, pending = result.pending, progress = result, failure = null) }
            } finally {
                // The pointer can survive an uncertain response or cancellation.
                recheck()
            }
        }
    }

    suspend fun finish(progress: ReceiptProgress): Boolean = serial.withLock {
        val finished = withContext(Dispatchers.IO) { workflow.finish(progress, archive) }
        if (finished) {
            mutableState.update { it.copy(pending = null, progress = null, failure = null) }
            recheck()
        }
        finished
    }

    /** With no pending pointer the collector waits for submission, a recheck, or a new foreground visit. */
    suspend fun watch(stillAuthorized: () -> Boolean, reviewing: () -> Boolean) {
        requests.collectLatest {
            val job = currentCoroutineContext()
            recoverPending({ job.isActive && stillAuthorized() }, reviewing)
        }
    }

    private suspend fun recoverPending(active: () -> Boolean, reviewing: () -> Boolean) {
        var failures = 0
        var interval = 0L
        var mode: ReceiptMode? = null
        var pointerRead = false

        while (active()) {
            try {
                val continuePolling = serial.withLock {
                    if (!active()) return@withLock false
                    if (!pointerRead) {
                        val found = refreshPointer(active)
                        pointerRead = true
                        if (!found) return@withLock false
                    }
                    val recovery = withContext(Dispatchers.IO) { workflow.recover(archive, active) }
                    if (!active()) return@withLock false
                    if (recovery == null) {
                        refreshPointer(active)
                        return@withLock false
                    }
                    val progress = recovery.progress
                    if (recovery.archived) {
                        mutableState.update {
                            val archived = ReceiptArchiveEvent((it.archived?.revision ?: 0) + 1, progress.pending.id)
                            it.copy(pending = null, progress = null, failure = null, archived = archived)
                        }
                        return@withLock false
                    }
                    mode = (progress as? ReceiptProgress.Observed)?.job?.mode ?: mode
                    mutableState.update { it.copy(pending = progress.pending, progress = progress, failure = null) }
                    workflow.needsPolling(progress)
                }
                failures = 0
                if (!continuePolling) return
            } catch (error: ReceiptApiException) {
                if (!active()) return
                mutableState.update { it.copy(failure = ReceiptReceiveFailure.Request(error)) }
                if (error.status == 401 || error.status == 403 || ++failures >= 6) return
            } catch (_: IOException) {
                if (!active()) return
                mutableState.update {
                    if (pointerRead) it.copy(failure = ReceiptReceiveFailure.ResultStorage)
                    else it.copy(loaded = false, failure = ReceiptReceiveFailure.PendingStorage)
                }
                if (++failures >= 6) return
            }
            val bounds = pollBounds(mode, reviewing())
            interval = (interval * 2).coerceIn(bounds.first, bounds.second)
            wait(interval)
        }
    }

    private suspend fun refreshPointer(active: () -> Boolean): Boolean {
        if (!active()) return false
        val pointer = withContext(Dispatchers.IO) { workflow.pending() }
        if (!active()) return false
        mutableState.update {
            it.copy(loaded = true, pending = pointer, progress = it.progress?.takeIf { progress -> progress.pending == pointer },
                failure = null)
        }
        return pointer != null
    }

    private fun pollBounds(mode: ReceiptMode?, reviewing: Boolean): Pair<Long, Long> = when (mode) {
        ReceiptMode.Background -> 30_000L to 60_000L
        ReceiptMode.Batch -> 60_000L to 120_000L
        else -> if (reviewing) 2_500L to 15_000L else 5_000L to 60_000L
    }
}
