package com.disnana.manechan.nativeapp.auth

import com.disnana.manechan.nativeapp.proof.DeviceProofMethod
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

private const val nearExpiryMillis = 10_000L
private const val assignmentDeadlineMillis = 4_000L
private const val maxRefreshRequestBytes = 2 * 1024

internal interface AndroidSessionEndpoint : AdmissionEndpoint {
    /** POST /auth/node through the configured entry. The transport rejects redirects and bounds the response. */
    suspend fun assignNode(entry: String, body: ByteArray): ByteArray
}

internal class AndroidSessionSnapshot(val revision: Long, val session: AdmissionSession?)

internal interface AndroidSessionStore : AdmissionSessionStore {
    fun snapshot(): AndroidSessionSnapshot

    /** Atomically update the matching generation and increment it, even if logging out. */
    fun replaceIfUnchanged(expectedRevision: Long, session: AdmissionSession?): Boolean

    override fun slot(): AdmissionSlot = snapshot().let { AdmissionSlot(it.revision, it.session != null) }

    override fun saveIfUnchanged(expected: AdmissionSlot, session: AdmissionSession): Boolean =
        !expected.signedIn && replaceIfUnchanged(expected.revision, session)
}

/** The returned generation lets a caller renew after a definite 401 without rotating the same token twice. */
internal class AndroidSessionLifecycle(
    private val routes: AdmissionRoutes,
    device: AdmissionDevice,
    private val endpoint: AndroidSessionEndpoint,
    private val store: AndroidSessionStore,
    elapsedMillis: () -> Long,
    private val epochMillis: () -> Long,
) {
    private val serial = Mutex()
    private val proof = AdmissionProofRequests(device, endpoint, elapsedMillis)

    suspend fun forRequest(
        expectedAccountId: String? = null,
        requiresDirectNode: Boolean = false,
        rejectedRevision: Long? = null,
    ): AndroidSessionSnapshot {
        val initial = capture(expectedAccountId)
        return serial.withLock {
            val current = currentFor(initial)
            val session = requireNotNull(current.session)
            val directNeeded = requiresDirectNode && session.origin == null
            if (directNeeded || nearExpiry(session) || rejectedRevision == current.revision) {
                renew(current, directNeeded)
            } else current
        }
    }

    suspend fun signOut() {
        val initial = store.snapshot()
        if (initial.session == null) return
        serial.withLock {
            if (store.snapshot().session == null) return@withLock
            var current = currentFor(initial)
            if (nearExpiry(requireNotNull(current.session))) {
                current = try {
                    renew(current, directNeeded = false)
                } catch (rejected: AdmissionRejected) {
                    if (rejected.status == 401) return@withLock
                    throw rejected
                }
            }
            val revoked = try {
                revokeWithFallback(current)
            } catch (rejected: AdmissionRejected) {
                if (rejected.status != 401) throw rejected
                if (store.snapshot().session == null) return@withLock
                current = currentFor(initial)
                current = try {
                    renew(current, directNeeded = false)
                } catch (expired: AdmissionRejected) {
                    if (expired.status == 401) return@withLock
                    throw expired
                }
                revokeWithFallback(current)
            }
            replace(revoked, null)
        }
    }

    private suspend fun revokeWithFallback(current: AndroidSessionSnapshot): AndroidSessionSnapshot {
        try {
            revoke(current)
            return current
        } catch (failure: Exception) {
            if (!canReassign(current, failure)) throw failure
        }
        val reassigned = renew(current, directNeeded = true)
        revoke(reassigned)
        return reassigned
    }

    private suspend fun revoke(current: AndroidSessionSnapshot) {
        val session = requireNotNull(current.session)
        val (_, body) = proof.request(
            verifiedOrigin(session), session.issuer, DeviceProofMethod.POST, "/auth/logout", byteArrayOf(),
            AdmissionAuthorization.Account(session.accessToken),
        ) { checkCurrent(current) }
        if (body.isNotEmpty()) invalidSessionResponse()
    }

    private suspend fun renew(current: AndroidSessionSnapshot, directNeeded: Boolean): AndroidSessionSnapshot {
        val session = requireNotNull(current.session)
        try {
            val renewed = if (directNeeded) {
                renewOn(current, candidate(current))
            } else {
                try {
                    renewOn(current, SessionNode(session.issuer, session.origin))
                } catch (failure: Exception) {
                    if (!canReassign(current, failure)) throw failure
                    renewOn(current, candidate(current))
                }
            }
            return replace(current, renewed)
        } catch (rejected: AdmissionRejected) {
            if (rejected.status == 401) replace(current, null)
            throw rejected
        }
    }

    private suspend fun candidate(current: AndroidSessionSnapshot): SessionNode {
        val session = requireNotNull(current.session)
        checkCurrent(current)
        val body = refreshBody(session).put("exclude", session.issuer).toString().toByteArray(Charsets.UTF_8)
        if (body.size > maxRefreshRequestBytes) invalidSessionResponse()
        val reply = try {
            withTimeoutOrNull(assignmentDeadlineMillis) { endpoint.assignNode(routes.entry, body) }
        } catch (_: AdmissionRejected) {
            throw AdmissionUnavailable(mayHaveCommitted = false)
        } ?: throw AdmissionException(AdmissionFailure.TimedOut)
        checkCurrent(current)
        val node = readObject(reply)
        val issuer = node.opt("id") as? String ?: invalidSessionResponse()
        val origin = node.opt("origin") as? String ?: invalidSessionResponse()
        if (issuer == session.issuer || origin == session.origin || routes.assignedOrigin(issuer, origin) == null) {
            invalidSessionResponse()
        }
        return SessionNode(issuer, origin)
    }

    private suspend fun renewOn(current: AndroidSessionSnapshot, node: SessionNode): AdmissionSession {
        val session = requireNotNull(current.session)
        val body = refreshBody(session).toString().toByteArray(Charsets.UTF_8)
        if (body.size > maxRefreshRequestBytes) invalidSessionResponse()
        val (_, reply) = proof.request(
            verifiedOrigin(node.issuer, node.origin), node.issuer, DeviceProofMethod.POST, "/auth/refresh", body,
            AdmissionAuthorization.Refresh(session.sessionId),
        ) { checkCurrent(current) }
        val next = parseAssignment(reply, node.issuer, epochMillis() / 1_000L, routes)
        if (next.sessionId != session.sessionId || next.accountId != session.accountId ||
            (node.origin != null && next.origin != node.origin)
        ) invalidSessionResponse()
        return next
    }

    private fun capture(account: String?): AndroidSessionSnapshot {
        val current = store.snapshot()
        val session = current.session ?: throw AdmissionRejected(401)
        if (account != null && session.accountId != account) changedSession()
        return current
    }

    private fun currentFor(initial: AndroidSessionSnapshot): AndroidSessionSnapshot {
        val current = store.snapshot()
        if (current.session == null || current.session.sessionId != initial.session?.sessionId ||
            current.session.accountId != initial.session.accountId
        ) changedSession()
        return current
    }

    private suspend fun checkCurrent(expected: AndroidSessionSnapshot) {
        currentCoroutineContext().ensureActive()
        if (store.snapshot().revision != expected.revision) changedSession()
    }

    private suspend fun replace(current: AndroidSessionSnapshot, next: AdmissionSession?): AndroidSessionSnapshot {
        checkCurrent(current)
        if (!store.replaceIfUnchanged(current.revision, next)) changedSession()
        val saved = store.snapshot()
        if (saved.revision != current.revision + 1 || (saved.session == null) != (next == null)) changedSession()
        return saved
    }

    private fun verifiedOrigin(session: AdmissionSession) = verifiedOrigin(session.issuer, session.origin)

    private fun verifiedOrigin(issuer: String, origin: String?): String =
        routes.assignedOrigin(issuer, origin) ?: routes.entry

    private fun canReassign(current: AndroidSessionSnapshot, failure: Exception): Boolean =
        current.session?.origin != null && when (failure) {
            is AdmissionUnavailable -> !failure.mayHaveCommitted
            is AdmissionException -> failure.reason == AdmissionFailure.TimedOut && !failure.mayHaveCommitted
            else -> false
        }

    private fun nearExpiry(session: AdmissionSession) =
        session.expiresAtSeconds * 1_000L - epochMillis() < nearExpiryMillis

    private data class SessionNode(val issuer: String, val origin: String?)
}

private fun refreshBody(session: AdmissionSession) =
    JSONObject().put("session_id", session.sessionId).put("refresh_token", session.refreshToken)

private fun invalidSessionResponse(): Nothing = throw AdmissionException(AdmissionFailure.InvalidResponse)
private fun changedSession(): Nothing = throw AdmissionException(AdmissionFailure.SessionChanged)
