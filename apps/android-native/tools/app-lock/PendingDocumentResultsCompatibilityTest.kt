package com.disnana.manechan.nativeapp.lock

private class DocumentScenario(enabled: Boolean) {
    val documents = PendingDocumentResults<String>()
    var lock = LockState(enabled)
    val delivered = mutableListOf<String?>()
    val owner = Any()

    fun event(event: LockEvent): LockEffect? {
        val next = transition(lock, event)
        lock = next.state
        return next.effect
    }

    fun resume(at: Long): LockEffect? {
        val effect = event(LockEvent.Resumed(at))
        documents.resumed(authorized = !lock.showCover, relocked = lock.locked)
        return effect
    }

    fun selectAndUnlock(effect: LockEffect?, at: Long) {
        check(effect is LockEffect.Authenticate && effect.request.purpose == LockPurpose.UNLOCK)
        event(LockEvent.AuthFinished(effect.request.id, true, at))
        documents.authorizationChanged(!lock.showCover && lock.visibility == LockVisibility.FOREGROUND)
    }

    fun launch(op: DocumentOperation = DocumentOperation.OPEN): Long =
        checkNotNull(documents.begin(op, owner, callback = delivered::add))

    fun leave(at: Long) {
        documents.pause()
        event(LockEvent.Paused)
        event(LockEvent.Backgrounded(at))
    }
}

private fun quickReturnsWhenResultArrivesBeforeResume() {
    for (delay in listOf(4_999L, 5_000L)) {
        val scenario = DocumentScenario(true)
        scenario.selectAndUnlock(scenario.resume(0L), 10L)
        scenario.launch(DocumentOperation.SAVE_JSON)
        scenario.leave(1_000L)
        scenario.documents.receive(DocumentOperation.SAVE_JSON, "fixture-output")
        check(scenario.delivered.isEmpty())
        check(scenario.resume(1_000L + delay) == null)
        check(scenario.delivered == listOf("fixture-output"))
        scenario.documents.authorizationChanged(true)
        check(scenario.delivered.size == 1)
        check(!scenario.documents.takeReselection())
    }
}

private fun expiredReturnsRejectEitherResultOrder() {
    for (resultFirst in listOf(true, false)) {
        val scenario = DocumentScenario(true)
        scenario.selectAndUnlock(scenario.resume(0L), 8L)
        scenario.launch(DocumentOperation.SAVE_CSV)
        scenario.leave(1_000L)
        if (resultFirst) scenario.documents.receive(DocumentOperation.SAVE_CSV, "unapproved-destination")
        val prompt = scenario.resume(6_001L)
        if (!resultFirst) scenario.documents.receive(DocumentOperation.SAVE_CSV, "unapproved-destination")
        check(scenario.delivered.isEmpty())
        check(!scenario.documents.takeReselection())
        scenario.selectAndUnlock(prompt, 6_007L)
        check(scenario.delivered.isEmpty())
        check(scenario.documents.takeReselection())
        check(!scenario.documents.takeReselection())
        scenario.launch(DocumentOperation.SAVE_CSV)
        scenario.leave(7_000L)
        scenario.resume(7_200L)
        scenario.documents.receive(DocumentOperation.SAVE_CSV, "second-safe-destination")
        check(scenario.delivered == listOf("second-safe-destination"))
    }
}

private fun firstPostResumeFenceAndCancellation() {
    val scenario = DocumentScenario(false)
    check(scenario.documents.begin(DocumentOperation.OPEN, scenario.owner, callback = scenario.delivered::add) == null)
    scenario.resume(0)
    scenario.launch()
    scenario.documents.receive(DocumentOperation.OPEN, null)
    check(scenario.delivered.isEmpty())
    scenario.documents.authorizationChanged(true)
    check(scenario.delivered.isEmpty())
    scenario.resume(10L)
    check(scenario.delivered == listOf(null))

    val failed = scenario.launch(DocumentOperation.SAVE_ARCHIVE)
    scenario.documents.launchFailed(failed + 1)
    check(scenario.delivered.size == 1)
    scenario.documents.launchFailed(failed)
    check(scenario.delivered == listOf(null, null))
}

private fun lostOwnerKeepsTheSlotUntilTheOriginalResultArrives() {
    val scenario = DocumentScenario(false)
    scenario.resume(0L)
    scenario.launch()
    scenario.leave(100L)
    scenario.documents.ownerClosed(Any())
    scenario.documents.ownerClosed(scenario.owner)
    scenario.resume(200L)
    check(scenario.documents.begin(DocumentOperation.OPEN, Any(), callback = scenario.delivered::add) == null)
    scenario.documents.receive(DocumentOperation.OPEN, "old-owner")
    check(scenario.delivered.isEmpty() && scenario.documents.takeReselection())
    scenario.launch()
    scenario.resume(300L)
    scenario.documents.receive(DocumentOperation.OPEN, "current-owner")
    check(scenario.delivered == listOf("current-owner"))
}

private fun wrongKeyAndProcessRecreationNeverDeliver() {
    val old = DocumentScenario(false)
    old.resume(0L)
    old.launch(DocumentOperation.SAVE_PNG)
    old.documents.receive(DocumentOperation.SAVE_JPEG, "wrong-key")
    check(old.delivered.isEmpty() && old.documents.takeReselection())
    old.resume(1L)
    old.documents.receive(DocumentOperation.SAVE_PNG, "right-key")
    check(old.delivered == listOf("right-key"))

    val restarted = DocumentScenario(false)
    restarted.documents.receive(DocumentOperation.SAVE_JSON, "result-with-no-owner")
    check(restarted.delivered.isEmpty() && !restarted.documents.takeReselection())
    restarted.resume(20L)
    check(restarted.delivered.isEmpty() && restarted.documents.takeReselection())
}

private fun multipleResultsPreserveOrderAndRequireAuthorization() {
    val gate = PendingDocumentResults<List<String>>()
    val delivered = mutableListOf<List<String>?>()
    val owner = Any()
    val selection = listOf("second-file", "first-file")
    for (operation in listOf(DocumentOperation.OPEN_MULTIPLE, DocumentOperation.PICK_MULTIPLE_PHOTOS)) {
        delivered.clear()
        gate.resumed(authorized = true, relocked = false)
        checkNotNull(gate.begin(operation, owner, callback = delivered::add))
        gate.pause()
        gate.receive(DocumentOperation.OPEN, listOf("unrelated-single-file"))
        gate.receive(operation, selection)
        check(delivered.isEmpty())
        gate.resumed(authorized = true, relocked = false)
        check(delivered.single() == selection)
        check(gate.takeReselection())

        checkNotNull(gate.begin(operation, owner, callback = delivered::add))
        gate.pause()
        gate.receive(operation, selection)
        gate.resumed(authorized = false, relocked = true)
        gate.authorizationChanged(true)
        check(delivered.size == 1 && gate.takeReselection())
    }
}

private fun cameraOutputIsDiscardedOnlyWhenUnclaimed() {
    val operation = DocumentOperation.TAKE_PHOTO
    val gate = PendingDocumentResults<String>()
    var deleted = 0
    val discard = { deleted += 1 }
    val delivered = mutableListOf<String?>()
    val owner = Any()
    fun start() {
        gate.resumed(authorized = true, relocked = false)
        checkNotNull(gate.begin(operation, owner, callback = delivered::add))
        gate.pause()
    }

    start()
    gate.receive(operation, "before-relock", discard)
    check(deleted == 0)
    gate.resumed(authorized = false, relocked = true)
    check(deleted == 1 && delivered.isEmpty())

    start()
    gate.resumed(authorized = false, relocked = true)
    gate.receive(operation, "after-relock", discard)
    check(deleted == 2 && delivered.isEmpty())

    start()
    gate.receive(operation, "owner-cleared", discard)
    gate.clear()
    gate.clear()
    check(deleted == 3 && delivered.isEmpty())

    start()
    gate.ownerClosed(owner)
    gate.receive(operation, "owner-closed-before-result", discard)
    check(deleted == 4 && delivered.isEmpty())

    start()
    gate.receive(operation, "accepted", discard)
    gate.resumed(authorized = true, relocked = false)
    gate.clear()
    check(deleted == 4 && delivered == listOf("accepted"))
}

fun main() {
    quickReturnsWhenResultArrivesBeforeResume()
    expiredReturnsRejectEitherResultOrder()
    firstPostResumeFenceAndCancellation()
    lostOwnerKeepsTheSlotUntilTheOriginalResultArrives()
    wrongKeyAndProcessRecreationNeverDeliver()
    multipleResultsPreserveOrderAndRequireAuthorization()
    cameraOutputIsDiscardedOnlyWhenUnclaimed()
    println("PASS SAF gate: short and expired resumes, delivery ordering, cancellation, stale owner/key, recreation")
}
