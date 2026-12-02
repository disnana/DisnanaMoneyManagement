package com.disnana.manechan.nativeapp.proof

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.spec.ECGenParameterSpec

/** The private key stays inside the app's Android Keystore. Call on a worker dispatcher. */
internal object AndroidDeviceProof {
    private const val provider = "AndroidKeyStore"
    private const val alias = "mane_native_device_proof_v1"
    private val lock = Any()

    fun publicIdentity(): DevicePublicIdentity = synchronized(lock) {
        val store = keyStore()
        if (!store.containsAlias(alias)) {
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, provider).apply {
                initialize(spec)
                generateKeyPair()
            }
        }
        devicePublicIdentity(checkNotNull(store.getCertificate(alias)).publicKey)
    }

    fun sign(challenge: String): String = synchronized(lock) {
        val entry = checkNotNull(keyStore().getEntry(alias, null) as? KeyStore.PrivateKeyEntry)
        signDeviceChallenge(entry.privateKey, challenge)
    }

    private fun keyStore() = KeyStore.getInstance(provider).apply { load(null) }
}
