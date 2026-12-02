package com.disnana.manechan.nativeapp.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

private const val keyStoreProvider = "AndroidKeyStore"
private const val sessionKeyAlias = "mane_native_account_aes_v1"
private const val sessionRecordName = "mane-native-account-v1"
private val savedSessionLock = Any()

/** Call on a worker when wiring the offline authentication primitives into an Android route. */
internal class AndroidSavedSessionStore(context: Context) : AndroidSessionStore by EncryptedSessionStore(
    AndroidSessionRecordStorage(context.applicationContext),
)

private class AndroidSessionRecordStorage(context: Context) : SessionRecordStorage {
    private val directory = context.noBackupFilesDir
    private val atomic = AtomicFile(File(directory, sessionRecordName))
    private val lockFile = File(directory, "$sessionRecordName.lock")

    override fun <T> locked(operation: () -> T): T = synchronized(savedSessionLock) {
        RandomAccessFile(lockFile, "rw").use { lock ->
            lock.channel.lock().use { operation() }
        }
    }

    override fun read(): ByteArray? {
        val input = try {
            atomic.openRead()
        } catch (_: FileNotFoundException) {
            // A committed tombstone remains present. A leftover .new alone is an uncommitted first write.
            check(!atomic.baseFile.exists() && !File(directory, "$sessionRecordName.bak").exists())
            return null
        }
        return input.use {
            val buffer = ByteArray(4 * 1024)
            val sealed = ByteArrayOutputStream()
            while (true) {
                val count = it.read(buffer)
                if (count < 0) break
                check(sealed.size() + count <= maximumSavedSessionBytes)
                sealed.write(buffer, 0, count)
            }
            sealed.toByteArray()
        }
    }

    override fun write(sealed: ByteArray) {
        require(sealed.size in 1..maximumSavedSessionBytes)
        val output = atomic.startWrite()
        try {
            output.write(sealed)
            output.fd.sync()
        } catch (error: Exception) {
            atomic.failWrite(output)
            throw error
        }
        atomic.finishWrite(output)
        // AtomicFile.finishWrite does not propagate every recoverable filesystem failure.
        check(read()?.contentEquals(sealed) == true)
    }

    override fun key(createIfMissing: Boolean): SecretKey {
        val store = KeyStore.getInstance(keyStoreProvider).apply { load(null) }
        if (store.containsAlias(sessionKeyAlias)) return checkNotNull(store.getKey(sessionKeyAlias, null) as? SecretKey)
        check(createIfMissing)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, keyStoreProvider).run {
            init(KeyGenParameterSpec.Builder(sessionKeyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setKeySize(256)
                .build())
            generateKey()
        }
    }
}
