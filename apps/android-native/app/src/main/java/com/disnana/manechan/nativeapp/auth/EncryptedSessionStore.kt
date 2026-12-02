package com.disnana.manechan.nativeapp.auth

import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal const val maximumSavedSessionBytes = 64 * 1024
private const val ivBytes = 12
private const val tagBytes = 16
private const val snapshotBytes = Long.SIZE_BYTES + 1
private const val sessionFieldCount = 6
private const val accountMaxBytes = 255 * 4
private const val originMaxBytes = 2 * 1024
private const val tokenMaxBytes = 32 * 1024
private const val maxExpiry = 9_007_199_254_740_991L
private const val transformation = "AES/GCM/NoPadding"
private val recordVersion = byteArrayOf(0x4d, 0x41, 0x4e, 0x45, 0x01)
private val sessionIssuer = Regex("[A-Za-z0-9_-]{1,64}")
private val token = Regex("[!-~]+")

internal class SavedAndroidSessionException : IOException("Unable to access the saved Android account")

internal interface SessionRecordStorage {
    fun <T> locked(operation: () -> T): T
    fun read(): ByteArray?
    fun key(createIfMissing: Boolean): SecretKey
    fun write(sealed: ByteArray)
}

/** A missing record is the initial empty state. Logout persists a new, still-authenticated generation. */
internal class EncryptedSessionStore(private val storage: SessionRecordStorage) : AndroidSessionStore {
    override fun snapshot(): AndroidSessionSnapshot = guarded {
        storage.locked { readSnapshot() }
    }

    override fun replaceIfUnchanged(expectedRevision: Long, session: AdmissionSession?): Boolean = guarded {
        storage.locked {
            val current = readSnapshot()
            if (current.revision != expectedRevision) return@locked false
            check(current.revision < Long.MAX_VALUE)
            val next = AndroidSessionSnapshot(current.revision + 1L, session)
            val key = storage.key(createIfMissing = current.revision == 0L)
            storage.write(SessionRecordCodec.seal(next, key))
            true
        }
    }

    private fun readSnapshot(): AndroidSessionSnapshot {
        val record = storage.read() ?: return AndroidSessionSnapshot(0L, null)
        return SessionRecordCodec.open(record, storage.key(createIfMissing = false))
    }

    private inline fun <T> guarded(operation: () -> T): T = try {
        operation()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Avoid transporting provider details, input values, or credential-bearing causes.
        throw SavedAndroidSessionException()
    }
}

internal object SessionRecordCodec {
    fun seal(snapshot: AndroidSessionSnapshot, key: SecretKey): ByteArray {
        val plaintext = encode(snapshot)
        try {
            val cipher = Cipher.getInstance(transformation)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            check(iv.size == ivBytes)
            cipher.updateAAD(recordVersion)
            return recordVersion + iv + cipher.doFinal(plaintext)
        } finally {
            plaintext.fill(0)
        }
    }

    fun open(record: ByteArray, key: SecretKey): AndroidSessionSnapshot {
        val headerBytes = recordVersion.size + ivBytes
        require(record.size in (headerBytes + tagBytes + snapshotBytes)..maximumSavedSessionBytes)
        require(recordVersion.indices.all { record[it] == recordVersion[it] })
        val cipher = Cipher.getInstance(transformation)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(tagBytes * 8, record, recordVersion.size, ivBytes))
        cipher.updateAAD(recordVersion)
        val plaintext = cipher.doFinal(record, headerBytes, record.size - headerBytes)
        return try {
            decode(plaintext)
        } finally {
            plaintext.fill(0)
        }
    }

    private fun encode(snapshot: AndroidSessionSnapshot): ByteArray {
        require(snapshot.revision > 0L)
        val session = snapshot.session ?: return ByteBuffer.allocate(snapshotBytes).putLong(snapshot.revision).put(0).array()
        verifyFields(session)
        val fields = arrayOf(session.accountId, session.issuer, session.origin, session.sessionId, session.accessToken, session.refreshToken)
        val encoded = arrayOfNulls<ByteArray>(sessionFieldCount)
        try {
            fields.forEachIndexed { index, value -> encoded[index] = value?.toByteArray(Charsets.UTF_8) }
            val size = snapshotBytes + Long.SIZE_BYTES + (sessionFieldCount * Int.SIZE_BYTES) +
                encoded.sumOf { it?.size ?: 0 }
            val overhead = recordVersion.size + ivBytes + tagBytes
            require(size <= maximumSavedSessionBytes - overhead)
            return ByteBuffer.allocate(size).apply {
                putLong(snapshot.revision)
                put(1)
                putLong(session.expiresAtSeconds)
                encoded.forEach {
                    putInt(it?.size ?: -1)
                    if (it != null) put(it)
                }
            }.array()
        } finally {
            encoded.forEach { it?.fill(0) }
        }
    }

    private fun decode(plaintext: ByteArray): AndroidSessionSnapshot {
        val input = ByteBuffer.wrap(plaintext)
        val revision = input.long
        require(revision > 0L)
        val session = when (input.get().toInt()) {
            0 -> null
            1 -> {
                val expiry = input.long
                AdmissionSession(
                    accountId = requireNotNull(readField(input, accountMaxBytes)),
                    issuer = requireNotNull(readField(input, 64)),
                    origin = readField(input, originMaxBytes),
                    sessionId = requireNotNull(readField(input, 256)),
                    accessToken = requireNotNull(readField(input, tokenMaxBytes)),
                    refreshToken = requireNotNull(readField(input, tokenMaxBytes)),
                    expiresAtSeconds = expiry,
                ).also(::verifyFields)
            }
            else -> throw IllegalArgumentException("Invalid saved account record")
        }
        require(!input.hasRemaining())
        return AndroidSessionSnapshot(revision, session)
    }

    private fun verifyFields(session: AdmissionSession) {
        require(session.accountId.isNotBlank() && session.accountId.length <= 255 &&
            Charsets.UTF_8.newEncoder().canEncode(session.accountId))
        require(sessionIssuer.matches(session.issuer))
        require(session.origin == null || session.origin.length in 1..originMaxBytes && token.matches(session.origin))
        require(session.expiresAtSeconds in 1..maxExpiry)
        require(session.sessionId.length in 1..256 && token.matches(session.sessionId))
        require(session.accessToken.length in 1..tokenMaxBytes && token.matches(session.accessToken))
        require(session.refreshToken.length in 1..tokenMaxBytes && token.matches(session.refreshToken))
    }

    private fun readField(input: ByteBuffer, limit: Int): String? {
        val length = input.int
        if (length == -1) return null
        require(length in 1..limit && length <= input.remaining())
        val bytes = ByteArray(length)
        try {
            input.get(bytes)
            return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        } finally {
            bytes.fill(0)
        }
    }
}
