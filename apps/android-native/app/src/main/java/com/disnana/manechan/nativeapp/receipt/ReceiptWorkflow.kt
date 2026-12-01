package com.disnana.manechan.nativeapp.receipt

import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

private const val missingGraceMillis = 120_000L
private const val settlementGraceMillis = 15 * 60_000L

data class PendingReceipt(val id: String, val startedAtMillis: Long) {
    init {
        require(receiptIdentifier.matches(id) && startedAtMillis in 1..maxExactInteger)
    }
}

/** Implementations must durably compare-and-set one pointer per account before returning success. */
interface ReceiptPendingStore {
    fun read(accountId: String): PendingReceipt?
    fun reserve(accountId: String, pending: PendingReceipt): Boolean
    fun clear(accountId: String, pending: PendingReceipt): Boolean
}

sealed interface ReceiptProgress {
    val pending: PendingReceipt

    data class Awaiting(override val pending: PendingReceipt) : ReceiptProgress
    data class Observed(override val pending: PendingReceipt, val job: ReceiptJob) : ReceiptProgress
    data class Absent(override val pending: PendingReceipt) : ReceiptProgress
}

internal data class ReceiptRecovery(val progress: ReceiptProgress, val archived: Boolean)

class ReceiptWorkflow(
    private val client: ReceiptClient,
    private val store: ReceiptPendingStore,
    private val accountId: String,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    init { require(accountId.isNotBlank() && accountId.length <= 255) }

    private val inFlight = AtomicBoolean(false)
    private var latestProgress: ReceiptProgress? = null

    fun pending(): PendingReceipt? = store.read(accountId)

    suspend fun submit(config: ReceiptConfig, quote: ReceiptQuote, groups: List<ReceiptGroupInput>): ReceiptProgress =
        exclusive {
            val pending = PendingReceipt(newId(), clockMillis())
            val submission = client.prepareSubmission(pending.id, accountId, config, quote, groups)
            if (!store.reserve(accountId, pending)) throw ReceiptApiException(409, "receipt_already_pending")
            val next = try {
                val job = client.submit(submission)
                if (store.read(accountId) != pending) throw ReceiptApiException(401, "account_changed", true)
                ReceiptProgress.Observed(pending, job)
            } catch (error: ReceiptApiException) {
                if (error.mayHaveCommitted) {
                    ReceiptProgress.Awaiting(pending)
                } else {
                    store.clear(accountId, pending)
                    throw error
                }
            }
            // Cancellation and unexpected failure leave the pointer intact for GET recovery.
            next.also { latestProgress = it }
        }

    suspend fun poll(): ReceiptProgress? = exclusive {
        val pending = store.read(accountId) ?: return@exclusive null
        observe(pending).takeIf { store.read(accountId) == pending }.also { latestProgress = it }
    }

    /** A foreground caller can recover a job without resubmitting it or losing a saved result after a restart. */
    internal suspend fun recover(archive: ReceiptRecoveryArchive, stillAuthorized: () -> Boolean): ReceiptRecovery? = exclusive {
        require(archive.accountId == accountId)
        if (!stillAuthorized()) return@exclusive null
        val pending = store.read(accountId) ?: return@exclusive null
        val saved = archive.readForRecovery(pending.id)?.takeIf { it.id == pending.id && it.hasArchivableResult() }
        if (!stillAuthorized() || store.read(accountId) != pending) return@exclusive null
        val next = if (saved != null) ReceiptProgress.Observed(pending, saved) else observe(pending)
        if (!stillAuthorized() || store.read(accountId) != pending) return@exclusive null
        latestProgress = next
        val job = (next as? ReceiptProgress.Observed)?.job
        val archived = job != null && job.hasArchivableResult() && archive.retainThen(job) {
            stillAuthorized() && store.clear(accountId, pending)
        }
        if (archived) latestProgress = null
        if (!stillAuthorized() || (!archived && store.read(accountId) != pending)) return@exclusive null
        ReceiptRecovery(next, archived)
    }

    private suspend fun observe(pending: PendingReceipt): ReceiptProgress = try {
        ReceiptProgress.Observed(pending, client.getJob(pending.id, accountId))
    } catch (error: ReceiptApiException) {
        if (error.status != 404) throw error
        if (clockMillis() - pending.startedAtMillis >= missingGraceMillis) ReceiptProgress.Absent(pending)
        else ReceiptProgress.Awaiting(pending)
    }

    fun needsPolling(progress: ReceiptProgress): Boolean = when (progress) {
        is ReceiptProgress.Awaiting -> true
        is ReceiptProgress.Absent -> false
        is ReceiptProgress.Observed -> !progress.job.state.terminal &&
            (progress.job.deadline?.toEpochMilli()?.let { clockMillis() - it < settlementGraceMillis } ?: true)
    }

    /** Explicitly close a missing or terminal job that does not have a downloadable document. */
    fun finish(progress: ReceiptProgress): Boolean = finish(progress, null)

    internal fun finish(progress: ReceiptProgress, archive: ReceiptRecoveryArchive?): Boolean {
        require(archive == null || archive.accountId == accountId)
        if (!inFlight.compareAndSet(false, true)) return false
        return try {
            if (latestProgress !== progress) return false
            val mayFinish = when (progress) {
                is ReceiptProgress.Absent ->
                    clockMillis() - progress.pending.startedAtMillis >= missingGraceMillis
                is ReceiptProgress.Awaiting -> false
                is ReceiptProgress.Observed -> progress.job.state.terminal && progress.job.settled
            }
            if (!mayFinish || store.read(accountId) != progress.pending) return false
            val job = (progress as? ReceiptProgress.Observed)?.job
            val finished = if (job != null && job.hasArchivableResult()) {
                archive?.retainThen(job) { store.clear(accountId, progress.pending) } == true
            } else {
                store.clear(accountId, progress.pending)
            }
            if (finished) latestProgress = null
            finished
        } finally {
            inFlight.set(false)
        }
    }

    private suspend fun <T> exclusive(block: suspend () -> T): T {
        if (!inFlight.compareAndSet(false, true)) throw ReceiptApiException(null, "receipt_busy")
        return try { block() } finally { inFlight.set(false) }
    }
}
