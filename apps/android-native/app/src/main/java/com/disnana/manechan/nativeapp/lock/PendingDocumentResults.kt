package com.disnana.manechan.nativeapp.lock

internal enum class DocumentOperation(val registryKey: String, val mimeType: String? = null) {
    OPEN("mane.documents.open"),
    OPEN_MULTIPLE("mane.documents.open.multiple"),
    PICK_PHOTO("mane.documents.photo"),
    PICK_MULTIPLE_PHOTOS("mane.documents.photo.multiple"),
    TAKE_PHOTO("mane.documents.camera"),
    SAVE_JSON("mane.documents.save.json", "application/json"),
    SAVE_CSV("mane.documents.save.csv", "text/csv"),
    SAVE_ARCHIVE("mane.documents.save.attachment-archive", "application/octet-stream"),
    SAVE_JPEG("mane.documents.save.jpeg", "image/jpeg"),
    SAVE_PNG("mane.documents.save.png", "image/png"),
}

internal enum class DocumentPurpose { JSON_READ, MONEMY_READ, ADD_IMAGE }

internal sealed interface DocumentScope {
    data object Loading : DocumentScope
    data object Unavailable : DocumentScope
    data object Recovery : DocumentScope
    data class Ledger(val generation: String?) : DocumentScope
    data class Attachment(val generation: String?, val transactionId: String) : DocumentScope
}

internal data class DocumentDestination(
    val visit: String,
    val purpose: DocumentPurpose,
    val scope: DocumentScope,
) {
    val verified: Boolean get() = scope != DocumentScope.Loading && scope != DocumentScope.Unavailable
}

/** Serializes selected documents behind the Activity's post-resume authorization. Main thread only. */
internal class PendingDocumentResults<T : Any> {
    private data class Outcome<T : Any>(val selected: T?, val onDiscard: (() -> Unit)?)

    private class Request<T : Any>(
        val id: Long,
        val operation: DocumentOperation,
        var owner: Any?,
        var callback: ((T?) -> Unit)?,
        val destination: DocumentDestination?,
    ) {
        var suspended = false
        var abandoned = false
        var returnedAfterLaunch = false
        var outcome: Outcome<T>? = null
    }

    private var request: Request<T>? = null
    private var nextId = 0L
    private var deliveryAllowed = false
    private var reselectionNeeded = false

    fun begin(
        operation: DocumentOperation,
        owner: Any,
        destination: DocumentDestination? = null,
        callback: (T?) -> Unit,
    ): Long? {
        if (!deliveryAllowed || request != null) return null
        val id = ++nextId
        request = Request(id, operation, owner, callback, destination?.takeIf { it.verified })
        return id
    }

    fun launchFailed(id: Long) {
        val existing = request?.takeIf { it.id == id } ?: return
        request = null
        existing.outcome?.onDiscard?.invoke()
        if (deliveryAllowed) existing.callback?.invoke(null)
    }

    fun clear() {
        val outcome = request?.outcome
        request = null
        deliveryAllowed = false
        outcome?.onDiscard?.invoke()
    }

    fun pause() {
        deliveryAllowed = false
    }

    fun resumed(authorized: Boolean, relocked: Boolean) {
        deliveryAllowed = authorized && !relocked
        val existing = request
        if (existing != null) {
            existing.returnedAfterLaunch = true
            if (!existing.abandoned && existing.destination != null) {
                // Resolve the current destination after this resume, including quick trips.
                existing.owner = null
                existing.callback = null
                existing.suspended = true
            } else if (relocked) {
                reject(existing)
            }
        }
        deliverIfReady()
    }

    /** The auth prompt can succeed without causing a second Activity resume. */
    fun authorizationChanged(authorized: Boolean) {
        deliveryAllowed = authorized
        deliverIfReady()
    }

    fun receive(operation: DocumentOperation, selected: T?, onDiscard: (() -> Unit)? = null) {
        val existing = request?.takeIf { it.operation == operation }
        if (existing == null) {
            if (selected != null) reselectionNeeded = true
            onDiscard?.invoke()
            return
        }
        if (existing.outcome != null) {
            onDiscard?.invoke()
            return
        }
        if (existing.abandoned) {
            request = null
            if (selected != null) reselectionNeeded = true
            onDiscard?.invoke()
            return
        }
        existing.outcome = Outcome(selected, onDiscard)
        deliverIfReady()
    }

    fun currentVisit(visit: String, unavailablePurpose: DocumentPurpose?) {
        val existing = request ?: return
        val destination = existing.destination ?: return
        if (!existing.abandoned && (destination.visit != visit || destination.purpose == unavailablePurpose)) {
            reject(existing)
        }
    }

    fun reconnect(destination: DocumentDestination, owner: Any, callback: (T?) -> Unit) {
        val existing = request?.takeIf { it.suspended } ?: return
        val original = existing.destination ?: return
        if (!deliveryAllowed || destination.visit != original.visit || destination.purpose != original.purpose) return
        if (destination.scope == DocumentScope.Loading) return
        if (destination.scope != original.scope) {
            reject(existing)
            return
        }
        existing.suspended = false
        existing.owner = owner
        existing.callback = callback
        deliverIfReady()
    }

    fun ownerClosed(owner: Any) {
        request?.takeIf { it.owner === owner }?.let(::reject)
    }

    fun takeReselection(): Boolean {
        if (!deliveryAllowed || !reselectionNeeded) return false
        reselectionNeeded = false
        return true
    }

    private fun reject(existing: Request<T>) {
        existing.abandoned = true
        existing.suspended = false
        existing.owner = null
        existing.callback = null
        val outcome = existing.outcome
        if (outcome != null) {
            if (outcome.selected != null) reselectionNeeded = true
            request = null
            outcome.onDiscard?.invoke()
        }
        // Keep an empty slot until the registry answers the abandoned operation.
        // Otherwise a late result on the same fixed key could match a newer launch.
    }

    private fun deliverIfReady() {
        val existing = request ?: return
        val outcome = existing.outcome ?: return
        val callback = existing.callback ?: return
        if (!deliveryAllowed || !existing.returnedAfterLaunch) return
        request = null
        callback(outcome.selected)
    }
}
