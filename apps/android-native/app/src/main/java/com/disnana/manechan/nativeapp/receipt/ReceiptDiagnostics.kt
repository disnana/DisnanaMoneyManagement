package com.disnana.manechan.nativeapp.receipt

import java.time.Instant
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class ReceiptDiagnosticSnapshot(val enabled: Boolean, val entries: List<String> = emptyList())

internal data class ReceiptProbeResult(
    val failure: ReceiptTraceOutcome? = null, val status: Int? = null, val rayId: String? = null,
)

/** Keeps bounded failure summaries in process memory. Only the user's switch is persisted. */
internal class ReceiptDiagnostics(
    enabled: Boolean,
    nodeId: String?,
    private val persistEnabled: (Boolean) -> Boolean,
    private val checkWithoutImage: suspend () -> ReceiptProbeResult,
    private val clock: () -> Instant = Instant::now,
    private val nanoTime: () -> Long = System::nanoTime,
) : ReceiptTraceRecorder {
    private val lock = Any()
    private val state = MutableStateFlow(ReceiptDiagnosticSnapshot(enabled))
    val snapshot = state.asStateFlow()
    private var generation = 0L
    private val node = nodeId?.takeIf(nodeIdPattern::matches) ?: "-"

    fun setEnabled(enabled: Boolean) = synchronized(lock) {
        if (enabled == state.value.enabled) return@synchronized
        if (!enabled) {
            replaceSnapshot(false)
            persistEnabled(false)
        } else if (persistEnabled(true)) {
            replaceSnapshot(true)
        }
    }

    fun clear() = synchronized(lock) { replaceSnapshot(state.value.enabled) }

    private fun replaceSnapshot(enabled: Boolean) {
        generation++
        state.value = ReceiptDiagnosticSnapshot(enabled)
    }

    override fun begin(operation: ReceiptTraceOperation): ReceiptTraceFailure? = synchronized(lock) {
        if (!state.value.enabled) return@synchronized null
        val version = generation
        val at = clock()
        val started = nanoTime()
        val recorded = AtomicBoolean()
        ReceiptTraceFailure { outcome, status, rayId ->
            synchronized(lock) {
                val current = state.value
                if (current.enabled && generation == version && recorded.compareAndSet(false, true)) {
                    val phase = if (operation == ReceiptTraceOperation.Probe) "challenge" else "request"
                    val name = operation.name.lowercase(Locale.ROOT)
                    val elapsed = (nanoTime() - started).coerceAtLeast(0L) / 1_000_000L
                    val record = buildString {
                        append(at).append(' ').append(name).append('/').append(phase)
                        append(" node=").append(node).append(' ').append(elapsed).append("ms ").append(outcome.wireName)
                        status?.takeIf { it in 100..599 }?.let { append(" HTTP=").append(it) }
                        rayId?.takeIf(rayIdPattern::matches)?.let { append(" ray=").append(it) }
                    }
                    state.value = current.copy(entries = current.entries.takeLast(maxDiagnosticEntries - 1) + record)
                }
            }
        }
    }

    suspend fun probe(): Boolean {
        val trace = begin(ReceiptTraceOperation.Probe) ?: return false
        val result = try {
            checkWithoutImage()
        } catch (error: CancellationException) {
            trace.report(ReceiptTraceOutcome.Cancelled, null, null)
            throw error
        } catch (_: Exception) {
            ReceiptProbeResult(ReceiptTraceOutcome.NetworkError)
        }
        result.failure?.let {
            trace.report(it, result.status, result.rayId)
            return false
        }
        return true
    }
}

private const val maxDiagnosticEntries = 40
private val nodeIdPattern = Regex("[A-Za-z0-9_-]{1,64}")
private val rayIdPattern = Regex("[0-9a-f]{16,32}(?:-[A-Z]{3})?", RegexOption.IGNORE_CASE)

private val ReceiptTraceOutcome.wireName: String get() = when (this) {
    ReceiptTraceOutcome.HttpError -> "http_error"
    ReceiptTraceOutcome.Timeout -> "timeout"
    ReceiptTraceOutcome.Cancelled -> "cancelled"
    ReceiptTraceOutcome.NetworkError -> "network_error"
    ReceiptTraceOutcome.InvalidResponse -> "invalid_response"
}
