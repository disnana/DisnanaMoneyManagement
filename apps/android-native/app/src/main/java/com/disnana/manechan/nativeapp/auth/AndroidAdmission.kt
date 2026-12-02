package com.disnana.manechan.nativeapp.auth

import com.disnana.manechan.nativeapp.proof.DeviceChallenge
import com.disnana.manechan.nativeapp.proof.DeviceCommitment
import com.disnana.manechan.nativeapp.proof.DeviceProofMethod
import com.disnana.manechan.nativeapp.proof.DevicePublicIdentity
import com.disnana.manechan.nativeapp.proof.deviceAdmissionHash
import com.disnana.manechan.nativeapp.proof.deviceCommitment
import java.net.URI
import java.util.Base64
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject

private const val handshakeMillis = 4_000L
private const val admissionMillis = 25_000L
private const val maximumLoginBytes = 32 * 1024
internal const val maximumAdmissionResponseBytes = 64 * 1024
private const val maxWireInteger = 9_007_199_254_740_991L
private val issuerPattern = Regex("[A-Za-z0-9_-]{1,64}")
private val tokenPattern = Regex("[!-~]+")
private val jwtPart = Regex("[A-Za-z0-9_-]+")

internal fun interface AdmissionGoogle {
    /** Returning null represents cancellation of the account picker. */
    suspend fun idToken(deviceFingerprint: String): String?
}

internal fun interface AdmissionIntegrity {
    suspend fun token(requestHash: String): String
}

internal interface AdmissionDevice {
    suspend fun identity(): DevicePublicIdentity
    suspend fun sign(challenge: String): String
}

internal sealed interface AdmissionAuthorization {
    class Login(val publicKey: String) : AdmissionAuthorization
    class Account(val accessToken: String) : AdmissionAuthorization
    class Refresh(val sessionId: String) : AdmissionAuthorization
}

internal class AdmissionOperation(
    val origin: String,
    val expectedIssuer: String?,
    val commitment: DeviceCommitment,
    val authorization: AdmissionAuthorization,
)

internal class AdmissionChallenge(val challenge: DeviceChallenge, val receivedAtMillis: Long)

internal class SignedAdmission(
    val operation: AdmissionOperation,
    val challenge: DeviceChallenge,
    val signature: String,
    val body: ByteArray,
)

/** A future transport must reject redirects and bound responses before allocating their bytes. */
internal interface AdmissionEndpoint {
    suspend fun challenge(operation: AdmissionOperation): AdmissionChallenge
    suspend fun send(request: SignedAdmission): ByteArray
}

/** This is the verified account and session to store securely. Tokens do not have a generated toString. */
internal class AdmissionSession(
    val accountId: String,
    val issuer: String,
    val origin: String?,
    val sessionId: String,
    val accessToken: String,
    val refreshToken: String,
    val expiresAtSeconds: Long,
)

internal data class AdmissionSlot(val revision: Long, val signedIn: Boolean)

internal interface AdmissionSessionStore {
    fun slot(): AdmissionSlot

    /** Atomically persist only if this is still the same empty slot. This is the commit point. */
    fun saveIfUnchanged(expected: AdmissionSlot, session: AdmissionSession): Boolean
}

internal enum class AdmissionResult { SignedIn, AlreadySignedIn, Cancelled }
internal enum class AdmissionFailure { InvalidCredentials, InvalidResponse, TimedOut, SessionChanged }

internal class AdmissionException(
    val reason: AdmissionFailure,
    val mayHaveCommitted: Boolean = false,
) : Exception(reason.name)

/** The endpoint can report a definite rejection or an unavailable connection. */
internal class AdmissionRejected(val status: Int) : Exception("Admission endpoint rejected the request")
internal class AdmissionUnavailable(val mayHaveCommitted: Boolean) : Exception("Admission endpoint unavailable")

internal class AdmissionRoutes(val entry: String, issuerOrigins: Map<String, String>) {
    private val direct = issuerOrigins.toMap()

    init {
        require(isHttpsOrigin(entry))
        require(direct.all { (issuer, origin) -> issuerPattern.matches(issuer) && isHttpsOrigin(origin) })
    }

    fun assignedOrigin(issuer: String, value: String?): String? {
        if (!issuerPattern.matches(issuer)) invalidResponse()
        if (value == null || value == entry) return null
        if (direct[issuer] != value) invalidResponse()
        return value
    }
}

internal class AndroidAdmission(
    private val routes: AdmissionRoutes,
    private val google: AdmissionGoogle,
    private val integrity: AdmissionIntegrity,
    private val device: AdmissionDevice,
    endpoint: AdmissionEndpoint,
    private val store: AdmissionSessionStore,
    elapsedMillis: () -> Long,
    private val epochSeconds: () -> Long,
) {
    private val serial = Mutex()
    private val proof = AdmissionProofRequests(device, endpoint, elapsedMillis)

    suspend fun signIn(): AdmissionResult = serial.withLock {
        val slot = store.slot()
        if (slot.signedIn) return@withLock AdmissionResult.AlreadySignedIn
        val identity = device.identity()
        checkSlot(slot)
        val idToken = google.idToken(identity.fingerprint)
        checkSlot(slot)
        if (idToken == null) return@withLock AdmissionResult.Cancelled
        if (!validToken(idToken, maximumLoginBytes)) fail(AdmissionFailure.InvalidCredentials)
        val requestHash = try {
            deviceAdmissionHash(idToken, identity.fingerprint)
        } catch (_: IllegalArgumentException) {
            fail(AdmissionFailure.InvalidCredentials)
        }
        val integrityToken = integrity.token(requestHash)
        checkSlot(slot)
        if (!validToken(integrityToken, maximumLoginBytes)) fail(AdmissionFailure.InvalidCredentials)
        val loginBody = JSONObject().put("id_token", idToken).put("integrity_token", integrityToken)
            .put("device_public_key", identity.publicKey).toString().toByteArray(Charsets.UTF_8)
        if (loginBody.size > maximumLoginBytes) fail(AdmissionFailure.InvalidCredentials)

        val session = withTimeoutOrNull(admissionMillis) {
            val (challengeIssuer, body) = proof.request(
                routes.entry, null, DeviceProofMethod.POST, "/auth/google", loginBody,
                AdmissionAuthorization.Login(identity.publicKey),
            ) { checkSlot(slot) }
            val next = parseAssignment(body, challengeIssuer, epochSeconds(), routes)
            val (_, verifiedAccount) = proof.request(
                next.origin ?: routes.entry, next.issuer, DeviceProofMethod.GET, "/v1/me", byteArrayOf(),
                AdmissionAuthorization.Account(next.accessToken),
            ) { checkSlot(slot) }
            val subject = readObject(verifiedAccount).opt("subject") as? String ?: invalidResponse()
            if (subject.isBlank() || subject.length > 255 || subject != next.accountId || next.expiresAtSeconds <= epochSeconds()) {
                invalidResponse()
            }
            next
        } ?: fail(AdmissionFailure.TimedOut)

        checkSlot(slot)
        if (!store.saveIfUnchanged(slot, session)) fail(AdmissionFailure.SessionChanged)
        AdmissionResult.SignedIn
    }

    private suspend fun checkSlot(expected: AdmissionSlot) {
        currentCoroutineContext().ensureActive()
        if (store.slot() != expected) fail(AdmissionFailure.SessionChanged)
    }

}

internal class AdmissionProofRequests(
    private val device: AdmissionDevice,
    private val endpoint: AdmissionEndpoint,
    private val elapsedMillis: () -> Long,
) {
    suspend fun request(
        origin: String,
        issuer: String?,
        method: DeviceProofMethod,
        path: String,
        body: ByteArray,
        credentials: AdmissionAuthorization,
        checkCurrent: suspend () -> Unit,
    ): Pair<String, ByteArray> {
        checkCurrent()
        val commitment = deviceCommitment(method, path, body)
        val operation = AdmissionOperation(origin, issuer, commitment, credentials)
        val startedAt = elapsedMillis()
        val received = try {
            withTimeoutOrNull(handshakeMillis) { endpoint.challenge(operation) }
        } catch (_: AdmissionUnavailable) {
            throw AdmissionUnavailable(mayHaveCommitted = false)
        } ?: fail(AdmissionFailure.TimedOut)
        checkCurrent()
        val now = elapsedMillis()
        if (now - startedAt >= handshakeMillis) fail(AdmissionFailure.TimedOut)
        val proof = received.challenge
        try {
            proof.validate(commitment, issuer)
            require(received.receivedAtMillis in startedAt..now)
        } catch (_: IllegalArgumentException) {
            invalidResponse()
        }
        val signature = device.sign(proof.value)
        checkCurrent()
        val left = try {
            proof.remainingMillis(received.receivedAtMillis, elapsedMillis())
        } catch (_: IllegalArgumentException) {
            invalidResponse()
        }
        if (left == 0L) fail(AdmissionFailure.TimedOut)
        val answer = withTimeoutOrNull(left) {
            checkCurrent()
            endpoint.send(SignedAdmission(operation, proof, signature, body))
        } ?: throw AdmissionException(AdmissionFailure.TimedOut, mayHaveCommitted = method == DeviceProofMethod.POST)
        checkCurrent()
        if (answer.size > maximumAdmissionResponseBytes || (answer.isEmpty() && path != "/auth/logout")) invalidResponse()
        return proof.issuer to answer
    }
}

internal fun parseAssignment(body: ByteArray, issuer: String, now: Long, routes: AdmissionRoutes): AdmissionSession {
    val assignment = readObject(body)
    if (assignment.opt("issuer_node_id") != issuer) invalidResponse()
    val origin = when (val raw = assignment.opt("origin")) {
        null, JSONObject.NULL -> null
        is String -> routes.assignedOrigin(issuer, raw)
        else -> invalidResponse()
    }
    val sessionId = readToken(assignment, "session_id", 256)
    val accessToken = readToken(assignment, "access_token")
    val refreshToken = readToken(assignment, "refresh_token")
    val expiresAt = readEpoch(assignment.opt("expires_at"))
    if (expiresAt <= now) invalidResponse()

    // The endpoint verifies the access token during /v1/me. These claims only bind
    // the authenticated account to the separate assignment fields before persistence.
    val parts = accessToken.split('.')
    if (parts.size != 3 || !parts.all(jwtPart::matches)) invalidResponse()
    val claims = try {
        readObject(Base64.getUrlDecoder().decode(parts[1]))
    } catch (_: IllegalArgumentException) {
        invalidResponse()
    }
    val node = claims.opt("node")
    if (claims.opt("jti") != sessionId || readEpoch(claims.opt("exp")) != expiresAt ||
        (node != null && node != issuer) || (origin != null && node != issuer)
    ) invalidResponse()
    val subject = claims.opt("sub") as? String ?: invalidResponse()
    if (subject.isBlank() || subject.length > 255) invalidResponse()
    return AdmissionSession(subject, issuer, origin, sessionId, accessToken, refreshToken, expiresAt)
}

internal fun readObject(raw: ByteArray): JSONObject {
    if (raw.size !in 1..maximumAdmissionResponseBytes) invalidResponse()
    return try {
        JSONObject(raw.toString(Charsets.UTF_8))
    } catch (_: JSONException) {
        invalidResponse()
    }
}

private fun readToken(source: JSONObject, key: String, limit: Int = maximumLoginBytes): String {
    val token = source.opt(key) as? String ?: invalidResponse()
    if (!validToken(token, limit)) invalidResponse()
    return token
}

private fun validToken(token: String, limit: Int): Boolean = token.length in 1..limit && tokenPattern.matches(token)

private fun readEpoch(value: Any?): Long = when (value) {
    is Int -> value.toLong().takeIf { it > 0 } ?: invalidResponse()
    is Long -> value.takeIf { it in 1..maxWireInteger } ?: invalidResponse()
    else -> invalidResponse()
}

private fun isHttpsOrigin(value: String): Boolean {
    val uri = try {
        URI(value)
    } catch (_: java.net.URISyntaxException) {
        return false
    }
    return uri.scheme == "https" && uri.host != null && uri.userInfo == null && uri.rawAuthority != null &&
        uri.path.isEmpty() && uri.query == null && uri.fragment == null && (uri.port == -1 || uri.port in 1..65_535)
}

private fun fail(reason: AdmissionFailure): Nothing = throw AdmissionException(reason)
private fun invalidResponse(): Nothing = fail(AdmissionFailure.InvalidResponse)
