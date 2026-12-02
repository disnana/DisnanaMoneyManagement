package com.disnana.manechan.nativeapp.auth

import com.disnana.manechan.nativeapp.proof.DeviceChallenge
import com.disnana.manechan.nativeapp.proof.DeviceProofMethod
import com.disnana.manechan.nativeapp.proof.deviceCommitment
import com.disnana.manechan.nativeapp.proof.devicePublicIdentity
import com.disnana.manechan.nativeapp.proof.signDeviceChallenge
import com.disnana.manechan.nativeapp.proof.verifyDeviceChallenge
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

private const val gateway = "https://gateway.invalid"
private const val nodeA = "edge-a"
private const val nodeB = "edge-b"
private const val originA = "https://a.invalid"
private const val originB = "https://b.invalid"
private const val account = "fixture-account"
private const val activeSessionId = "fixture-session"
private const val now = 1_800_000_000L

private enum class SessionScenario {
    Normal, NeedDirect, OldNodeDown, PostUncertain, BadCandidateOrigin, SameCandidateNode, AssignmentRejected,
    WrongRenewalSession, WrongRenewalIssuer, WrongRenewalOrigin, WrongRenewalAccount, Rejected, ChangeDuringRefresh,
    HoldRefresh, LogoutUnauthorized, LogoutRejected, LogoutOldNodeDown, ChangeDuringLogout,
}

private class SessionFixture(private val scenario: SessionScenario, secondsLeft: Long = 10L) :
    AdmissionDevice, AndroidSessionStore, AndroidSessionEndpoint {
    private val identityKey = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val publicIdentity = devicePublicIdentity(identityKey.public)
    private var current = AndroidSessionSnapshot(1, sessionFor(nodeA, originA.takeUnless { scenario == SessionScenario.NeedDirect },
        now + secondsLeft, "fixture-refresh"))
    private var pending: Pair<AdmissionOperation, DeviceChallenge>? = null
    private var challengeCount = 0
    var refreshes = 0
        private set
    var assignments = 0
        private set
    var logouts = 0
        private set
    val refreshing = CompletableDeferred<Unit>()
    val finishRefresh = CompletableDeferred<Unit>()
    val initial = current.session!!

    val flow = AndroidSessionLifecycle(
        AdmissionRoutes(gateway, mapOf(nodeA to originA, nodeB to originB)),
        this, this, this, { 1000L }, { now * 1_000L },
    )

    override suspend fun identity() = publicIdentity
    override suspend fun sign(challenge: String) = signDeviceChallenge(identityKey.private, challenge)
    override fun snapshot() = current

    override fun replaceIfUnchanged(expectedRevision: Long, session: AdmissionSession?): Boolean {
        if (current.revision != expectedRevision) return false
        current = AndroidSessionSnapshot(expectedRevision + 1, session)
        return true
    }

    override suspend fun assignNode(entry: String, body: ByteArray): ByteArray {
        check(entry == gateway)
        val fields = JSONObject(body.toString(Charsets.UTF_8))
        val source = checkNotNull(current.session)
        check(fields.keySet() == setOf("exclude", "session_id", "refresh_token"))
        check(fields.getString("exclude") == source.issuer && fields.getString("session_id") == source.sessionId &&
            fields.getString("refresh_token") == source.refreshToken)
        assignments++
        if (scenario == SessionScenario.AssignmentRejected) throw AdmissionRejected(401)
        return JSONObject()
            .put("id", if (scenario == SessionScenario.SameCandidateNode) nodeA else nodeB)
            .put("origin", if (scenario == SessionScenario.BadCandidateOrigin) "https://bad.invalid" else originB)
            .toString().toByteArray()
    }

    override suspend fun challenge(operation: AdmissionOperation): AdmissionChallenge {
        check(pending == null)
        val commitment = operation.commitment
        val issuer = checkNotNull(operation.expectedIssuer)
        val src = checkNotNull(current.session)
        check(operation.origin == if (issuer == nodeB) originB else src.origin ?: gateway)
        check(commitment.method == DeviceProofMethod.POST && commitment.windowMillis == 5_000L)
        when (commitment.path) {
            "/auth/refresh" -> {
                check((operation.authorization as AdmissionAuthorization.Refresh).sessionId == src.sessionId)
                if ((scenario == SessionScenario.OldNodeDown || scenario == SessionScenario.BadCandidateOrigin ||
                        scenario == SessionScenario.SameCandidateNode || scenario == SessionScenario.AssignmentRejected) && issuer == nodeA
                ) throw AdmissionUnavailable(mayHaveCommitted = false)
            }
            "/auth/logout" -> {
                check((operation.authorization as AdmissionAuthorization.Account).accessToken == src.accessToken)
                if (scenario == SessionScenario.LogoutOldNodeDown && issuer == nodeA) throw AdmissionUnavailable(mayHaveCommitted = false)
            }
            else -> error("unexpected path")
        }
        val challenge = DeviceChallenge("fixture-challenge-${++challengeCount}", "fixture-request-$challengeCount", issuer, 5000L)
        pending = operation to challenge
        return AdmissionChallenge(challenge, 1000L)
    }

    override suspend fun send(request: SignedAdmission): ByteArray {
        val (operation, challenge) = checkNotNull(pending)
        pending = null
        check(request.operation === operation && request.challenge == challenge)
        check(verifyDeviceChallenge(publicIdentity, challenge.value, request.signature))
        val commitment = operation.commitment
        check(commitment == deviceCommitment(commitment.method, commitment.path, request.body))
        val src = checkNotNull(current.session)
        if (commitment.path == "/auth/logout") {
            check(request.body.isEmpty())
            logouts++
            if (scenario == SessionScenario.LogoutUnauthorized && logouts == 1) throw AdmissionRejected(401)
            if (scenario == SessionScenario.LogoutRejected) throw AdmissionUnavailable(mayHaveCommitted = true)
            if (scenario == SessionScenario.ChangeDuringLogout) replaceIfUnchanged(current.revision, otherSession())
            return byteArrayOf()
        }

        val fields = JSONObject(request.body.toString(Charsets.UTF_8))
        check(fields.keySet() == setOf("session_id", "refresh_token"))
        check(fields.getString("session_id") == src.sessionId && fields.getString("refresh_token") == src.refreshToken)
        refreshes++
        if (scenario == SessionScenario.PostUncertain) throw AdmissionUnavailable(mayHaveCommitted = true)
        if (scenario == SessionScenario.Rejected) throw AdmissionRejected(401)
        if (scenario == SessionScenario.ChangeDuringRefresh) replaceIfUnchanged(current.revision, null)
        if (scenario == SessionScenario.HoldRefresh) {
            refreshing.complete(Unit)
            finishRefresh.await()
        }
        val returnedIssuer = if (scenario == SessionScenario.WrongRenewalIssuer) nodeB else challenge.issuer
        val returnedOrigin = when {
            scenario == SessionScenario.WrongRenewalOrigin -> null
            returnedIssuer == nodeB -> originB
            else -> src.origin
        }
        val renewed = sessionFor(returnedIssuer, returnedOrigin, now + 600L, "rotated-$refreshes",
            sessionId = if (scenario == SessionScenario.WrongRenewalSession) "new-session-id" else src.sessionId,
            accountId = if (scenario == SessionScenario.WrongRenewalAccount) "different-account" else src.accountId)
        return JSONObject().put("issuer_node_id", renewed.issuer).put("origin", renewed.origin)
            .put("session_id", renewed.sessionId).put("access_token", renewed.accessToken)
            .put("refresh_token", renewed.refreshToken).put("expires_at", renewed.expiresAtSeconds)
            .toString().toByteArray()
    }
}

private fun sessionFor(
    issuer: String,
    origin: String?,
    expiry: Long,
    refreshToken: String,
    sessionId: String = activeSessionId,
    accountId: String = account,
): AdmissionSession {
    val claims = JSONObject().put("sub", accountId).put("jti", sessionId).put("exp", expiry)
    if (origin != null) claims.put("node", issuer)
    val body = Base64.getUrlEncoder().withoutPadding().encodeToString(claims.toString().toByteArray())
    return AdmissionSession(accountId, issuer, origin, sessionId, "fixture.$body.signature", refreshToken, expiry)
}

private fun otherSession() = sessionFor(nodeB, originB, now + 600L, "other-refresh", "other-session", "other-account")

fun main() = runBlocking {
    val threshold = SessionFixture(SessionScenario.Normal)
    check(threshold.flow.forRequest(expectedAccountId = account).revision == 1L && threshold.refreshes == 0)
    check(runCatching { threshold.flow.forRequest("other-account") }.exceptionOrNull() is AdmissionException)
    check(threshold.flow.forRequest(rejectedRevision = 1).revision == 2L && threshold.refreshes == 1)
    check(threshold.flow.forRequest(rejectedRevision = 1).revision == 2L && threshold.refreshes == 1)

    val near = SessionFixture(SessionScenario.Normal, secondsLeft = 9)
    val renewed = near.flow.forRequest()
    val nextSession = checkNotNull(renewed.session)
    check(renewed.revision == 2L && nextSession.sessionId == activeSessionId && near.refreshes == 1)
    check(nextSession.expiresAtSeconds == now + 600L && nextSession.refreshToken == "rotated-1")

    val direct = SessionFixture(SessionScenario.NeedDirect)
    check(direct.flow.forRequest(requiresDirectNode = true).session?.origin == originB)
    check(direct.assignments == 1 && direct.refreshes == 1)
    val reassigned = SessionFixture(SessionScenario.OldNodeDown, 0)
    check(reassigned.flow.forRequest().session?.issuer == nodeB)
    check(reassigned.assignments == 1 && reassigned.refreshes == 1)

    for (scenario in listOf(SessionScenario.BadCandidateOrigin, SessionScenario.SameCandidateNode, SessionScenario.WrongRenewalSession,
        SessionScenario.WrongRenewalIssuer, SessionScenario.WrongRenewalOrigin, SessionScenario.WrongRenewalAccount)
    ) {
        val fixture = SessionFixture(scenario, 1)
        val error = runCatching { fixture.flow.forRequest() }.exceptionOrNull() as? AdmissionException
        check(error?.reason == AdmissionFailure.InvalidResponse) { "$scenario result $error" }
        check(fixture.snapshot().revision == 1L && fixture.snapshot().session === fixture.initial)
    }
    val unassigned = SessionFixture(SessionScenario.AssignmentRejected, 1)
    check(runCatching { unassigned.flow.forRequest() }.exceptionOrNull() is AdmissionUnavailable)
    check(unassigned.snapshot().session === unassigned.initial && unassigned.refreshes == 0)
    val unknown = SessionFixture(SessionScenario.PostUncertain, 1)
    val uncertain = runCatching { unknown.flow.forRequest() }.exceptionOrNull() as? AdmissionUnavailable
    check(uncertain?.mayHaveCommitted == true && unknown.assignments == 0 && unknown.refreshes == 1)
    check(unknown.snapshot().session === unknown.initial)
    val rejected = SessionFixture(SessionScenario.Rejected, 1)
    check((runCatching { rejected.flow.forRequest() }.exceptionOrNull() as? AdmissionRejected)?.status == 401)
    check(rejected.snapshot().revision == 2L && rejected.snapshot().session == null)

    val stale = SessionFixture(SessionScenario.ChangeDuringRefresh, 1)
    val staleFailure = runCatching { stale.flow.forRequest() }.exceptionOrNull() as? AdmissionException
    check(staleFailure?.reason == AdmissionFailure.SessionChanged && stale.snapshot().session == null)

    val concurrent = SessionFixture(SessionScenario.HoldRefresh, 1)
    val first = async { concurrent.flow.forRequest() }
    concurrent.refreshing.await()
    val second = async(start = CoroutineStart.UNDISPATCHED) { concurrent.flow.forRequest() }
    concurrent.finishRefresh.complete(Unit)
    check(first.await().revision == 2L && second.await().revision == 2L && concurrent.refreshes == 1)

    val queued = SessionFixture(SessionScenario.HoldRefresh, 1)
    val firstQueued = async { queued.flow.forRequest() }
    queued.refreshing.await()
    val signOut = async(start = CoroutineStart.UNDISPATCHED) { queued.flow.signOut() }
    queued.finishRefresh.complete(Unit)
    check(firstQueued.await().revision == 2L)
    signOut.await()
    check(queued.logouts == 1 && queued.snapshot().revision == 3L && queued.snapshot().session == null)

    val signedOut = SessionFixture(SessionScenario.Normal)
    signedOut.flow.signOut()
    signedOut.flow.signOut()
    check(signedOut.snapshot().session == null && signedOut.logouts == 1 && signedOut.refreshes == 0)
    val recovered = SessionFixture(SessionScenario.LogoutUnauthorized)
    recovered.flow.signOut()
    check(recovered.snapshot().session == null && recovered.logouts == 2 && recovered.refreshes == 1)
    val logoutReassigned = SessionFixture(SessionScenario.LogoutOldNodeDown)
    logoutReassigned.flow.signOut()
    check(logoutReassigned.snapshot().session == null && logoutReassigned.assignments == 1 &&
        logoutReassigned.refreshes == 1 && logoutReassigned.logouts == 1)
    val failedLogout = SessionFixture(SessionScenario.LogoutRejected)
    check(runCatching { failedLogout.flow.signOut() }.exceptionOrNull() is AdmissionUnavailable)
    check(failedLogout.snapshot().session === failedLogout.initial && failedLogout.assignments == 0)
    val staleLogout = SessionFixture(SessionScenario.ChangeDuringLogout)
    val logoutFailure = runCatching { staleLogout.flow.signOut() }.exceptionOrNull() as? AdmissionException
    check(logoutFailure?.reason == AdmissionFailure.SessionChanged && staleLogout.snapshot().session?.accountId == "other-account")
    println("PASS session refresh, node assignment, parallel calls and logout")
}
