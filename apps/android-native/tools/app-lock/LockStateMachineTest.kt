package com.disnana.manechan.nativeapp.lock

private class Scenario(enabled: Boolean) {
    var state = LockState(enabled)
        private set

    fun send(event: LockEvent): LockEffect? {
        val step = transition(state, event)
        state = step.state
        return step.effect
    }
}

private fun LockEffect?.authentication(purpose: LockPurpose): Long {
    check(this is LockEffect.Authenticate && request.purpose == purpose) { "Unexpected auth effect ${this}" }
    return request.id
}

private fun LockEffect?.preference(enabled: Boolean): Long {
    check(this is LockEffect.Persist && write.enabled == enabled) { "Unexpected write effect ${this}" }
    return write.id
}

private fun coldStartAndRetries() {
    val lock = Scenario(true)
    check(lock.state.showCover)
    val first = lock.send(LockEvent.Resumed(0)).authentication(LockPurpose.UNLOCK)
    check(lock.state.showCover && lock.state.busy)
    check(lock.send(LockEvent.Resumed(1)) == null)
    check(lock.send(LockEvent.UnlockRequested) == null)
    check(lock.send(LockEvent.AuthFinished(first + 10, true, 2)) == null)
    check(lock.state.showCover)
    check(lock.send(LockEvent.AuthFinished(first, false, 3)) == null)
    check(lock.state.showCover && !lock.state.busy)
    val second = lock.send(LockEvent.UnlockRequested).authentication(LockPurpose.UNLOCK)
    lock.send(LockEvent.AuthFinished(first, true, 4))
    check(lock.state.showCover && lock.state.pendingAuth?.id == second)
    lock.send(LockEvent.AuthFinished(second, true, 5))
    check(!lock.state.showCover)
    check(Scenario(true).state.showCover) // New process.
}

private fun backgroundAndBoundary() {
    val lock = Scenario(true)
    val request = lock.send(LockEvent.Resumed(1)).authentication(LockPurpose.UNLOCK)
    lock.send(LockEvent.AuthFinished(request, true, 2))
    lock.send(LockEvent.Paused)
    check(lock.state.showCover)
    check(lock.send(LockEvent.Resumed(50_000)) == null) // Pause only obscures.
    check(!lock.state.showCover)
    lock.send(LockEvent.Paused)
    lock.send(LockEvent.Backgrounded(51_000))
    check(lock.state.showCover)
    lock.send(LockEvent.Backgrounded(52_000)) // Does not extend the grace period.
    check(lock.send(LockEvent.Resumed(56_000)) == null) // Exactly 5000 ms is allowed.
    check(!lock.state.showCover)
    check(lock.send(LockEvent.Resumed(70_000)) == null) // A stale departure can't relock.
    lock.send(LockEvent.Backgrounded(71_000))
    lock.send(LockEvent.Paused)
    val relock = lock.send(LockEvent.Resumed(76_001)).authentication(LockPurpose.UNLOCK)
    check(lock.state.showCover && lock.state.pendingAuth?.id == relock)
    check(lock.send(LockEvent.Resumed(76_002)) == null)
}

private fun legacyCredentialActivityOrdering() {
    val beforeResume = Scenario(true)
    val first = beforeResume.send(LockEvent.Resumed(0)).authentication(LockPurpose.UNLOCK)
    beforeResume.send(LockEvent.Paused)
    beforeResume.send(LockEvent.Backgrounded(1))
    beforeResume.send(LockEvent.AuthFinished(first, true, 20_200))
    check(beforeResume.state.showCover) // Authentication never exposes the stopped Activity.
    check(beforeResume.send(LockEvent.Resumed(20_210)) == null)
    check(!beforeResume.state.showCover) // No duplicate prompt immediately after correct credential.

    val afterResume = Scenario(true)
    val second = afterResume.send(LockEvent.Resumed(0)).authentication(LockPurpose.UNLOCK)
    afterResume.send(LockEvent.Backgrounded(1))
    check(afterResume.send(LockEvent.Resumed(20_000)) == null)
    check(afterResume.state.showCover && afterResume.state.pendingAuth?.id == second)
    afterResume.send(LockEvent.AuthFinished(second, true, 20_001))
    check(!afterResume.state.showCover)
}

private fun preferenceWrites() {
    val settings = Scenario(false)
    check(settings.send(LockEvent.EnableRequested(true)) == null)
    check(settings.send(LockEvent.Resumed(0)) == null)
    check(settings.send(LockEvent.EnableRequested(false)) == null)
    val declined = settings.send(LockEvent.EnableRequested(true)).authentication(LockPurpose.ENABLE)
    settings.send(LockEvent.AuthFinished(declined, false, 1))
    check(!settings.state.enabled && !settings.state.busy)
    val started = settings.send(LockEvent.EnableRequested(true)).authentication(LockPurpose.ENABLE)
    val failedWrite = settings.send(LockEvent.AuthFinished(started, true, 2)).preference(true)
    check(settings.state.busy && !settings.state.enabled)
    settings.send(LockEvent.PreferenceWritten(failedWrite, false))
    check(!settings.state.enabled && !settings.state.busy)
    val next = settings.send(LockEvent.EnableRequested(true)).authentication(LockPurpose.ENABLE)
    val write = settings.send(LockEvent.AuthFinished(next, true, 3)).preference(true)
    settings.send(LockEvent.PreferenceWritten(failedWrite, true))
    check(!settings.state.enabled && settings.state.pendingWrite?.id == write)
    settings.send(LockEvent.PreferenceWritten(write, true))
    check(settings.state.enabled && !settings.state.showCover)
    settings.send(LockEvent.Paused)
    check(settings.send(LockEvent.DisableRequested) == null)
    settings.send(LockEvent.Resumed(4))
    val disable = settings.send(LockEvent.DisableRequested).preference(false)
    settings.send(LockEvent.PreferenceWritten(disable, false))
    check(settings.state.enabled)
    val retry = settings.send(LockEvent.DisableRequested).preference(false)
    settings.send(LockEvent.PreferenceWritten(retry, true))
    settings.send(LockEvent.Backgrounded(10))
    check(!settings.state.enabled && !settings.state.showCover)
    check(settings.send(LockEvent.Resumed(20_000)) == null)
}

fun main() {
    coldStartAndRetries()
    backgroundAndBoundary()
    legacyCredentialActivityOrdering()
    preferenceWrites()
    println("PASS lock state machine (cold start/retry; cover/relock bounds; credential lifecycle ordering; authenticated persistence)")
}
