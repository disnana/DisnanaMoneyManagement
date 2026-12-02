package com.disnana.manechan.nativeapp.auth

import com.disnana.manechan.nativeapp.proof.DeviceChallenge
import com.disnana.manechan.nativeapp.proof.DeviceProofMethod
import com.disnana.manechan.nativeapp.proof.deviceAdmissionHash
import com.disnana.manechan.nativeapp.proof.deviceCommitment
import com.disnana.manechan.nativeapp.proof.devicePublicIdentity
import com.disnana.manechan.nativeapp.proof.signDeviceChallenge
import com.disnana.manechan.nativeapp.proof.verifyDeviceChallenge
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

private const val entry = "https://entry.invalid"
private const val direct = "https://node-a.invalid"
private const val issuer = "test-a"
private const val account = "synthetic-account"
private const val sessionId = "synthetic-session"
private const val now = 1_800_000_000L
private const val expires = now + 600L
private const val googleProof = "fixture-id-token"
private const val integrityProof = "fixture-integrity-token"

private enum class Scenario {
    Direct, ViaEntry, PickerCancelled, MalformedId, WrongIssuer, WrongOrigin, SessionMismatch,
    AccessExpired, WrongAccessIssuer, SubjectMismatch, CancelledBeforeCommit, SlotChanged, CasLost,
    ChallengeExpired, WrongAccountChallenge, BadProof,
}

private class Fixture(private val scenario: Scenario) : AdmissionEndpoint, AdmissionDevice, AdmissionSessionStore {
    private val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val identity = devicePublicIdentity(pair.public)
    private val tokenKey = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    private val directSession = scenario != Scenario.ViaEntry
    private val access = issueAccess(
        sessionId,
        if (scenario == Scenario.AccessExpired) now else expires,
        if (scenario == Scenario.WrongAccessIssuer) "test-b" else issuer.takeIf { directSession },
    )
    private var slot = AdmissionSlot(0, false)
    private var clock = 1_000L
    private var attempt: Pair<AdmissionOperation, DeviceChallenge>? = null
    var persisted: AdmissionSession? = null
        private set
    var sends = 0
        private set
    var googleCalls = 0
        private set
    var integrityCalls = 0
        private set

    val flow = AndroidAdmission(
        routes = AdmissionRoutes(entry, mapOf(issuer to direct)),
        google = AdmissionGoogle { nonceFingerprint ->
            googleCalls++
            check(nonceFingerprint == identity.fingerprint)
            when (scenario) {
                Scenario.PickerCancelled -> null
                Scenario.MalformedId -> "invalid token"
                else -> googleProof
            }
        },
        integrity = AdmissionIntegrity { requestHash ->
            integrityCalls++
            check(requestHash == deviceAdmissionHash(googleProof, identity.fingerprint))
            integrityProof
        },
        device = this,
        endpoint = this,
        store = this,
        elapsedMillis = { clock },
        epochSeconds = { now },
    )

    override suspend fun identity() = identity

    override suspend fun sign(challenge: String): String {
        if (scenario == Scenario.ChallengeExpired) clock += 5_000L
        return if (scenario == Scenario.BadProof) "invalid" else signDeviceChallenge(pair.private, challenge)
    }

    override suspend fun challenge(operation: AdmissionOperation): AdmissionChallenge {
        check(operation.commitment.windowMillis == 5_000L && attempt == null)
        when (operation.commitment.path) {
            "/auth/google" -> {
                check(operation.origin == entry && operation.expectedIssuer == null)
                check((operation.authorization as AdmissionAuthorization.Login).publicKey == identity.publicKey)
            }
            "/v1/me" -> {
                check(operation.origin == if (directSession) direct else entry)
                check(operation.expectedIssuer == issuer)
                verifyAccess((operation.authorization as AdmissionAuthorization.Account).accessToken)
            }
            else -> error("Unexpected operation")
        }
        val node = if (operation.commitment.path == "/v1/me" && scenario == Scenario.WrongAccountChallenge) "test-b" else issuer
        val challenge = DeviceChallenge("fixture-challenge-$sends", "fixture-request-$sends", node, 5_000L)
        attempt = operation to challenge
        return AdmissionChallenge(challenge, clock)
    }

    override suspend fun send(request: SignedAdmission): ByteArray {
        val (operation, challenge) = checkNotNull(attempt)
        attempt = null
        check(request.operation === operation && request.challenge == challenge)
        check(verifyDeviceChallenge(identity, challenge.value, request.signature)) { "invalid synthetic device proof" }
        val commitment = operation.commitment
        check(commitment == deviceCommitment(commitment.method, commitment.path, request.body))
        sends++
        return when (commitment.path) {
            "/auth/google" -> {
                check(commitment.method == DeviceProofMethod.POST)
                val body = JSONObject(request.body.toString(Charsets.UTF_8))
                check(body.keySet() == setOf("id_token", "integrity_token", "device_public_key"))
                check(body.getString("id_token") == googleProof && body.getString("integrity_token") == integrityProof)
                check(body.getString("device_public_key") == identity.publicKey)
                JSONObject().apply {
                    put("issuer_node_id", if (scenario == Scenario.WrongIssuer) "test-b" else issuer)
                    if (directSession) put("origin", if (scenario == Scenario.WrongOrigin) "https://elsewhere.invalid" else direct)
                    put("session_id", if (scenario == Scenario.SessionMismatch) "different-session" else sessionId)
                    put("access_token", access)
                    put("refresh_token", "synthetic-refresh")
                    put("expires_at", if (scenario == Scenario.AccessExpired) now else expires)
                }.toString().toByteArray()
            }
            "/v1/me" -> {
                check(commitment.method == DeviceProofMethod.GET && request.body.isEmpty())
                if (scenario == Scenario.SlotChanged) slot = AdmissionSlot(1, true)
                if (scenario == Scenario.CancelledBeforeCommit) currentCoroutineContext().cancel()
                JSONObject().put("subject", if (scenario == Scenario.SubjectMismatch) "different-account" else account)
                    .toString().toByteArray()
            }
            else -> error("Unexpected operation")
        }
    }

    override fun slot() = slot

    override fun saveIfUnchanged(expected: AdmissionSlot, session: AdmissionSession): Boolean {
        if (scenario == Scenario.CasLost || expected != slot || slot.signedIn) return false
        persisted = session
        slot = AdmissionSlot(slot.revision + 1, true)
        return true
    }

    private fun issueAccess(id: String, expiry: Long, node: String?): String {
        val header = JSONObject().put("alg", "EdDSA").toString().toByteArray()
        val claims = JSONObject().put("jti", id).put("sub", account).put("exp", expiry)
        if (node != null) claims.put("node", node)
        val unsigned = "${encoded(header)}.${encoded(claims.toString().toByteArray())}"
        val signature = Signature.getInstance("Ed25519").apply {
            initSign(tokenKey.private)
            update(unsigned.toByteArray())
        }.sign()
        return "$unsigned.${encoded(signature)}"
    }

    private fun verifyAccess(candidate: String) {
        val split = candidate.split('.')
        check(split.size == 3)
        val signature = Signature.getInstance("Ed25519").apply {
            initVerify(tokenKey.public)
            update("${split[0]}.${split[1]}".toByteArray())
        }
        check(signature.verify(Base64.getUrlDecoder().decode(split[2])))
        check(candidate == access)
    }
}

private fun encoded(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

fun main() = runBlocking {
    for (scenario in listOf(Scenario.Direct, Scenario.ViaEntry)) {
        val fixture = Fixture(scenario)
        check(fixture.flow.signIn() == AdmissionResult.SignedIn && fixture.sends == 2)
        val session = checkNotNull(fixture.persisted)
        check(session.accountId == account && session.sessionId == sessionId && session.issuer == issuer)
        check(session.origin == direct.takeIf { scenario == Scenario.Direct } && session.expiresAtSeconds == expires)
        check(fixture.flow.signIn() == AdmissionResult.AlreadySignedIn && fixture.googleCalls == 1)
    }
    val cancelled = Fixture(Scenario.PickerCancelled)
    check(cancelled.flow.signIn() == AdmissionResult.Cancelled && cancelled.persisted == null &&
        cancelled.integrityCalls == 0 && cancelled.sends == 0)
    val aborted = Fixture(Scenario.CancelledBeforeCommit)
    var propagated = false
    launch {
        try {
            aborted.flow.signIn()
        } catch (_: CancellationException) {
            propagated = true
            throw CancellationException()
        }
    }.join()
    check(propagated && aborted.sends == 2 && aborted.persisted == null)
    val cases = mapOf(
        Scenario.MalformedId to (AdmissionFailure.InvalidCredentials to 0),
        Scenario.WrongIssuer to (AdmissionFailure.InvalidResponse to 1),
        Scenario.WrongOrigin to (AdmissionFailure.InvalidResponse to 1),
        Scenario.SessionMismatch to (AdmissionFailure.InvalidResponse to 1),
        Scenario.AccessExpired to (AdmissionFailure.InvalidResponse to 1),
        Scenario.WrongAccessIssuer to (AdmissionFailure.InvalidResponse to 1),
        Scenario.SubjectMismatch to (AdmissionFailure.InvalidResponse to 2),
        Scenario.SlotChanged to (AdmissionFailure.SessionChanged to 2),
        Scenario.CasLost to (AdmissionFailure.SessionChanged to 2),
        Scenario.ChallengeExpired to (AdmissionFailure.TimedOut to 0),
        Scenario.WrongAccountChallenge to (AdmissionFailure.InvalidResponse to 1),
    )
    for ((scenario, result) in cases) {
        val fixture = Fixture(scenario)
        val failure = runCatching { fixture.flow.signIn() }.exceptionOrNull()
        check((failure as? AdmissionException)?.reason == result.first) { "$scenario failed differently: $failure" }
        check(fixture.sends == result.second && fixture.persisted == null)
    }
    val badProof = Fixture(Scenario.BadProof)
    check(runCatching { badProof.flow.signIn() }.exceptionOrNull() is IllegalStateException)
    check(badProof.sends == 0 && badProof.persisted == null)
    println("PASS 16 synthetic Android admission scenarios with signed challenges and account confirmation")
}
