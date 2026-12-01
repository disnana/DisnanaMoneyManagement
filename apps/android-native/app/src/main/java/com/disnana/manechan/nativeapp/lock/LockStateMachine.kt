package com.disnana.manechan.nativeapp.lock

internal const val RELOCK_AFTER_MS = 5_000L

internal enum class LockVisibility { INACTIVE, FOREGROUND, BACKGROUND }
internal enum class LockPurpose { UNLOCK, ENABLE }

internal data class LockRequest(val id: Long, val purpose: LockPurpose)
internal data class LockPreferenceWrite(val id: Long, val enabled: Boolean)

internal sealed interface LockEvent {
    data object Paused : LockEvent
    data class Backgrounded(val at: Long) : LockEvent
    data class Resumed(val at: Long) : LockEvent
    data object UnlockRequested : LockEvent
    data class EnableRequested(val canAuthenticate: Boolean) : LockEvent
    data object DisableRequested : LockEvent
    data class AuthFinished(val id: Long, val authenticated: Boolean, val at: Long) : LockEvent
    data class PreferenceWritten(val id: Long, val saved: Boolean) : LockEvent
}

internal sealed interface LockEffect {
    data class Authenticate(val request: LockRequest) : LockEffect
    data class Persist(val write: LockPreferenceWrite) : LockEffect
}

internal data class LockState(
    val enabled: Boolean,
    val visibility: LockVisibility = LockVisibility.INACTIVE,
    val locked: Boolean = enabled,
    val authenticateOnFirstResume: Boolean = enabled,
    val backgroundAt: Long? = null,
    val pendingAuth: LockRequest? = null,
    val pendingWrite: LockPreferenceWrite? = null,
    val lastRequestId: Long = 0L,
) {
    val showCover: Boolean
        get() = enabled && (locked || visibility != LockVisibility.FOREGROUND)

    val busy: Boolean get() = pendingAuth != null || pendingWrite != null
}

internal data class LockStep(val state: LockState, val effect: LockEffect? = null)

/** Clock values are elapsed-realtime milliseconds, never wall clock or persisted. */
internal fun transition(state: LockState, event: LockEvent): LockStep = when (event) {
    LockEvent.Paused -> LockStep(
        if (state.visibility == LockVisibility.BACKGROUND) state
        else state.copy(visibility = LockVisibility.INACTIVE),
    )
    is LockEvent.Backgrounded -> LockStep(
        if (state.visibility == LockVisibility.BACKGROUND) state
        else state.copy(visibility = LockVisibility.BACKGROUND, backgroundAt = event.at),
    )
    is LockEvent.Resumed -> {
        val expired = state.enabled && state.backgroundAt?.let { event.at < it || event.at - it > RELOCK_AFTER_MS } == true
        val resumed = state.copy(
            visibility = LockVisibility.FOREGROUND,
            backgroundAt = null,
            locked = state.enabled && (state.locked || expired),
            authenticateOnFirstResume = false,
        )
        if (resumed.locked && (expired || state.authenticateOnFirstResume)) {
            requestAuth(resumed, LockPurpose.UNLOCK)
        } else LockStep(resumed)
    }
    LockEvent.UnlockRequested ->
        if (state.enabled && state.locked) requestAuth(state, LockPurpose.UNLOCK) else LockStep(state)
    is LockEvent.EnableRequested ->
        if (!state.enabled && event.canAuthenticate) requestAuth(state, LockPurpose.ENABLE) else LockStep(state)
    LockEvent.DisableRequested ->
        if (state.enabled && !state.locked && !state.busy && state.visibility == LockVisibility.FOREGROUND) {
            requestWrite(state, false)
        } else LockStep(state)
    is LockEvent.AuthFinished -> {
        val prompt = state.pendingAuth
        if (prompt?.id != event.id) LockStep(state)
        else {
            val cleared = state.copy(pendingAuth = null)
            if (!event.authenticated) LockStep(cleared)
            else {
                // The credential Activity can return success before this Activity resumes.
                val verified = if (cleared.visibility == LockVisibility.BACKGROUND) {
                    cleared.copy(backgroundAt = event.at)
                } else cleared
                when (prompt.purpose) {
                    LockPurpose.UNLOCK -> LockStep(verified.copy(locked = false))
                    LockPurpose.ENABLE -> requestWrite(verified, true)
                }
            }
        }
    }
    is LockEvent.PreferenceWritten -> {
        val write = state.pendingWrite
        if (write?.id != event.id) LockStep(state)
        else if (!event.saved) LockStep(state.copy(pendingWrite = null))
        else LockStep(state.copy(
            pendingWrite = null,
            enabled = write.enabled,
            locked = write.enabled && state.locked,
            authenticateOnFirstResume = false,
        ))
    }
}

private fun requestAuth(state: LockState, purpose: LockPurpose): LockStep {
    if (state.busy || state.visibility != LockVisibility.FOREGROUND) return LockStep(state)
    val request = LockRequest(id = state.lastRequestId + 1, purpose = purpose)
    return LockStep(
        state.copy(pendingAuth = request, lastRequestId = request.id),
        LockEffect.Authenticate(request),
    )
}

private fun requestWrite(state: LockState, enabled: Boolean): LockStep {
    val write = LockPreferenceWrite(id = state.lastRequestId + 1, enabled = enabled)
    return LockStep(
        state.copy(pendingWrite = write, lastRequestId = write.id),
        LockEffect.Persist(write),
    )
}
