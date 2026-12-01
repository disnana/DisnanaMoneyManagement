package com.disnana.manechan.nativeapp.lock

private class ReattachmentScenario(
    private val destination: DocumentDestination = DocumentDestination(
        "visit-1", DocumentPurpose.JSON_READ, DocumentScope.Ledger(null),
    ),
) {
    val documents = PendingDocumentResults<String>()
    val events = mutableListOf<Pair<String, String?>>()
    val originalOwner = Any()
    private val newOwner = Any()

    init {
        documents.resumed(authorized = true, relocked = false)
        checkNotNull(documents.begin(DocumentOperation.OPEN, originalOwner, destination) {
            events += "stale" to it
        })
        documents.pause()
    }

    fun result(selected: String? = "selected") {
        documents.receive(DocumentOperation.OPEN, selected)
    }

    fun returned(relocked: Boolean = true) {
        documents.resumed(authorized = !relocked, relocked = relocked)
    }

    fun authenticate() = documents.authorizationChanged(true)

    fun attach(current: DocumentDestination = destination) {
        documents.reconnect(current, newOwner) { events += "current" to it }
    }
}

fun main() {
    ReattachmentScenario().apply {
        result()
        returned()
        documents.ownerClosed(originalOwner)
        attach()
        check(events.isEmpty())
        authenticate()
        check(events.isEmpty())
        attach()
        check(events == listOf("current" to "selected"))
        attach()
        check(events.size == 1)
    }

    ReattachmentScenario().apply {
        returned(relocked = false)
        result()
        check(events.isEmpty())
        attach()
        check(events.single() == ("current" to "selected"))
    }

    ReattachmentScenario().apply {
        returned()
        authenticate()
        attach()
        check(events.isEmpty())
        result(null)
        check(events.single() == ("current" to null))
        check(!documents.takeReselection())
    }

    ReattachmentScenario().apply {
        returned()
        authenticate()
        result()
        attach(DocumentDestination("visit-1", DocumentPurpose.MONEMY_READ, DocumentScope.Ledger(null)))
        attach(DocumentDestination("visit-1", DocumentPurpose.JSON_READ, DocumentScope.Loading))
        check(events.isEmpty() && !documents.takeReselection())
        attach()
        check(events.size == 1)
    }

    ReattachmentScenario().apply {
        returned()
        authenticate()
        result()
        attach(DocumentDestination("visit-1", DocumentPurpose.JSON_READ, DocumentScope.Ledger("changed")))
        attach()
        check(events.isEmpty() && documents.takeReselection())
    }

    ReattachmentScenario(DocumentDestination("visit-1", DocumentPurpose.ADD_IMAGE, DocumentScope.Attachment("original", "tx"))).apply {
        returned()
        documents.currentVisit("visit-1", DocumentPurpose.ADD_IMAGE)
        authenticate()
        check(documents.begin(DocumentOperation.OPEN, Any()) {} == null)
        result()
        check(events.isEmpty() && documents.takeReselection())
        checkNotNull(documents.begin(DocumentOperation.OPEN, Any()) {})
    }

    ReattachmentScenario().apply {
        returned()
        authenticate()
        documents.currentVisit("visit-2", null)
        result()
        attach()
        check(events.isEmpty() && documents.takeReselection())
    }

    ReattachmentScenario(DocumentDestination("visit-1", DocumentPurpose.JSON_READ, DocumentScope.Recovery)).apply {
        returned()
        result()
        authenticate()
        attach()
        check(events.single() == ("current" to "selected"))
    }

    val newProcess = PendingDocumentResults<String>()
    newProcess.receive(DocumentOperation.OPEN, "stale")
    check(!newProcess.takeReselection())
    newProcess.resumed(authorized = true, relocked = false)
    check(newProcess.takeReselection())
    println("PASS: secure document reattachment (9 scenarios)")
}
