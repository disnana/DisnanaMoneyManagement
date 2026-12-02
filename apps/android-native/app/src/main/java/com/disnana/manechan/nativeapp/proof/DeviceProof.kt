package com.disnana.manechan.nativeapp.proof

import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

private const val proofPrefix = "mane-device-proof-v1\n"
private const val maxBodyBytes = 4 * 1024 * 1024
private val challengePattern = Regex("[A-Za-z0-9_.-]{1,4096}")
private val nodePattern = Regex("[A-Za-z0-9_-]{1,64}")
private val receiptPath = Regex("/v1/ai/receipt-jobs/[A-Za-z0-9][A-Za-z0-9_-]{0,63}")
private val requestIdPattern = Regex("[\u0021-\u007e]{1,256}")
private val fingerprintPattern = Regex("[0-9a-f]{64}")
private val encodedSignaturePattern = Regex("[A-Za-z0-9_-]{1,256}")

internal enum class DeviceProofMethod { GET, POST }

internal data class DeviceCommitment(
    val method: DeviceProofMethod,
    val path: String,
    val bodySha256: String,
    val windowMillis: Long,
)

/** Digest the bytes the caller will dispatch, including an empty byte array for GET. */
internal fun deviceCommitment(method: DeviceProofMethod, path: String, body: ByteArray): DeviceCommitment {
    require(body.size <= maxBodyBytes && (method != DeviceProofMethod.GET || body.isEmpty()))
    val window = when {
        receiptPath.matches(path) -> if (method == DeviceProofMethod.POST) 60_000L else 5_000L
        method == DeviceProofMethod.GET && path in setOf("/v1/me", "/v1/credits", "/v1/ai/receipt-config") -> 5_000L
        method == DeviceProofMethod.POST && path in setOf("/auth/google", "/auth/refresh", "/auth/logout", "/v1/credits/history") -> 5_000L
        else -> throw IllegalArgumentException("Unsupported device proof operation")
    }
    return DeviceCommitment(method, path, sha256(body), window)
}

internal data class DeviceChallenge(
    val value: String,
    val requestId: String,
    val issuer: String,
    val windowMillis: Long,
) {
    fun validate(commitment: DeviceCommitment, assignedIssuer: String?) {
        require(challengePattern.matches(value) && requestIdPattern.matches(requestId))
        require(nodePattern.matches(issuer) && (assignedIssuer == null || assignedIssuer == issuer))
        require(windowMillis == commitment.windowMillis)
    }

    /** Timestamps are obtained locally from the same monotonic clock. */
    fun remainingMillis(receivedAtMillis: Long, nowMillis: Long): Long {
        require(nowMillis >= receivedAtMillis)
        return (windowMillis - (nowMillis - receivedAtMillis)).coerceAtLeast(0L)
    }
}

internal data class DevicePublicIdentity(val publicKey: String, val fingerprint: String)

internal fun devicePublicIdentity(key: PublicKey): DevicePublicIdentity =
    DevicePublicIdentity(base64Url(key.encoded), sha256(key.encoded))

internal fun deviceAdmissionHash(idToken: String, publicKeyFingerprint: String): String {
    require(fingerprintPattern.matches(publicKeyFingerprint))
    val tokenDigest = sha256(idToken.toByteArray(Charsets.UTF_8))
    return sha256("mane-login-integrity-v1\n$tokenDigest\n$publicKeyFingerprint".toByteArray(Charsets.UTF_8))
}

internal fun signDeviceChallenge(privateKey: PrivateKey, challenge: String): String {
    require(challengePattern.matches(challenge))
    val signer = Signature.getInstance("SHA256withECDSA")
    signer.initSign(privateKey)
    signer.update((proofPrefix + challenge).toByteArray(Charsets.UTF_8))
    return base64Url(signer.sign())
}

/** Used by the synthetic verifier. The caller controls the trusted public identity. */
internal fun verifyDeviceChallenge(identity: DevicePublicIdentity, challenge: String, signature: String): Boolean {
    if (!challengePattern.matches(challenge) || !encodedSignaturePattern.matches(signature)) return false
    return try {
        val encoded = Base64.getUrlDecoder().decode(identity.publicKey)
        if (sha256(encoded) != identity.fingerprint) return false
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(encoded))
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(key)
        verifier.update((proofPrefix + challenge).toByteArray(Charsets.UTF_8))
        verifier.verify(Base64.getUrlDecoder().decode(signature))
    } catch (_: java.security.GeneralSecurityException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }
}

private fun base64Url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
private fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
        val value = it.toInt() and 0xff
        "${hex[value ushr 4]}${hex[value and 15]}"
    }

private const val hex = "0123456789abcdef"
