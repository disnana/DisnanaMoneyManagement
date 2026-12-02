package com.disnana.manechan.nativeapp.proof

import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

fun main() {
    val challengeBody = "{\"label\":\"合成レシート\",\"count\":2}\n".toByteArray(Charsets.UTF_8)
    val upload = deviceCommitment(DeviceProofMethod.POST, "/v1/ai/receipt-jobs/synthetic-draft", challengeBody)
    check(upload.windowMillis == 60_000L)
    check(upload.bodySha256 == "6cceab202af726a1be5a0af3f761a9634af3815fc8265cd9632b4c805128eb96")
    val get = deviceCommitment(DeviceProofMethod.GET, "/v1/ai/receipt-jobs/synthetic-draft", ByteArray(0))
    check(get.windowMillis == 5_000L)
    check(get.bodySha256 == "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")
    check(deviceCommitment(DeviceProofMethod.POST, "/v1/credits/history", "{}".toByteArray()).windowMillis == 5_000L)
    check(runCatching { deviceCommitment(DeviceProofMethod.GET, "/v1/credits", challengeBody) }.isFailure)
    for (invalid in listOf("/v1/ai/receipt-jobs/id?mode=qa", "/v1/ai/receipt-jobs/../id", "/v1/unknown")) {
        check(runCatching { deviceCommitment(DeviceProofMethod.POST, invalid, ByteArray(0)) }.isFailure)
    }
    check(deviceAdmissionHash("offline-sample-token", "a".repeat(64)) ==
        "8cc6a9d3ac9f5d74ec67a003b6d841bbcb7161547b14904b6b8177bc3dd7673e")

    val challenge = DeviceChallenge("synthetic.proof-token", "req-qa", "offline-qa", 60_000L)
    challenge.validate(upload, "offline-qa")
    check(challenge.remainingMillis(1_000L, 60_999L) == 1L)
    check(challenge.remainingMillis(1_000L, 61_000L) == 0L)
    check(runCatching { challenge.remainingMillis(1_001L, 1_000L) }.isFailure)
    check(runCatching { challenge.validate(upload, "other-qa") }.isFailure)
    check(runCatching { challenge.validate(get, "offline-qa") }.isFailure)
    check(runCatching { challenge.copy(requestId = "wrong\nrequest").validate(upload, "offline-qa") }.isFailure)
    check(runCatching { challenge.copy(value = "wrong token").validate(upload, "offline-qa") }.isFailure)

    val generator = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
    val pair = generator.generateKeyPair()
    val identity = devicePublicIdentity(pair.public)
    val signature = signDeviceChallenge(pair.private, challenge.value)
    check(!signature.contains('=') && !identity.publicKey.contains('='))
    val independentVerifier = Signature.getInstance("SHA256withECDSA").apply {
        initVerify(pair.public)
        update("mane-device-proof-v1\nsynthetic.proof-token".toByteArray(Charsets.UTF_8))
    }
    check(independentVerifier.verify(Base64.getUrlDecoder().decode(signature)))
    check(verifyDeviceChallenge(identity, challenge.value, signature))
    check(!verifyDeviceChallenge(identity, "updated-token", signature))
    check(!verifyDeviceChallenge(identity.copy(fingerprint = "0".repeat(64)), challenge.value, signature))
    check(!verifyDeviceChallenge(devicePublicIdentity(generator.generateKeyPair().public), challenge.value, signature))
    println("PASS Expo digest, timed challenge and issuer validation, P-256 DER signature and altered proof rejection")
}
