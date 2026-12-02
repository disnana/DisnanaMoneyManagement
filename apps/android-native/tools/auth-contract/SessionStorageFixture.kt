package com.disnana.manechan.nativeapp.auth

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.io.path.deleteExisting

private const val accountLabel = "保存テスト・専用アカウント"
private const val access = "fixture-private-access-token"
private const val refresh = "fixture-private-refresh-token"

private fun storedSession(accessToken: String = access, refreshToken: String = refresh, origin: String? = null) =
    AdmissionSession(accountLabel, "storage-a", origin, "storage-session", accessToken, refreshToken, 1_800_000_000L)

private class FixtureDisk(
    private val path: Path, private val monitor: Any, private val explicitKey: SecretKey?,
    private val failWrite: Boolean = false,
) : SessionRecordStorage {
    override fun <T> locked(operation: () -> T): T = synchronized(monitor, operation)

    override fun read(): ByteArray? = if (Files.exists(path)) Files.readAllBytes(path) else null

    override fun key(createIfMissing: Boolean): SecretKey =
        explicitKey ?: error("Missing private key for $access. Create? $createIfMissing")

    override fun write(sealed: ByteArray) {
        if (failWrite) throw IOException("Provider details must remain private: $access")
        val staged = Files.createTempFile(path.parent, "staged-", ".enc")
        try {
            Files.write(staged, sealed)
            Files.move(staged, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(staged)
        }
    }
}

fun main() {
    val directory = Files.createTempDirectory("mane-session-storage-test")
    val record = directory.resolve("session.enc")
    val monitor = Any()
    val keyGenerator = KeyGenerator.getInstance("AES").apply { init(256) }
    val key = keyGenerator.generateKey()
    fun open(readKey: SecretKey? = key, failWrite: Boolean = false) =
        EncryptedSessionStore(FixtureDisk(record, monitor, readKey, failWrite))

    fun fails(block: () -> Unit) {
        val failure = runCatching(block).exceptionOrNull()
        check(failure is SavedAndroidSessionException && failure.cause == null)
        check(!failure.toString().contains(access) && !failure.toString().contains(accountLabel))
    }

    try {
        val first = open()
        check(first.snapshot().revision == 0L && first.snapshot().session == null)
        check(first.replaceIfUnchanged(0L, storedSession(origin = "https://store.invalid")))
        val initial = Files.readAllBytes(record)
        val text = initial.toString(Charsets.UTF_8)
        check(initial.size in 1..maximumSavedSessionBytes && access !in text && refresh !in text && accountLabel !in text)

        val restarted = open()
        val restored = restarted.snapshot()
        check(restored.revision == 1L)
        val session = checkNotNull(restored.session)
        check(session.accountId == accountLabel && session.sessionId == "storage-session" &&
            session.accessToken == access && session.refreshToken == refresh && session.origin == "https://store.invalid")
        val sealedOnce = SessionRecordCodec.seal(restored, key)
        val sealedTwice = SessionRecordCodec.seal(restored, key)
        check(!sealedOnce.contentEquals(sealedTwice) && SessionRecordCodec.open(sealedTwice, key).revision == 1L)

        fails { open(failWrite = true).replaceIfUnchanged(1L, storedSession()) }
        check(Files.readAllBytes(record).contentEquals(initial))
        fails { open(keyGenerator.generateKey()).snapshot() }
        fails { open(null).replaceIfUnchanged(1L, null) }
        check(Files.readAllBytes(record).contentEquals(initial))
        fails { first.replaceIfUnchanged(1L, storedSession(accessToken = "a".repeat(maximumSavedSessionBytes))) }
        fails { first.replaceIfUnchanged(1L, storedSession("a".repeat(32_768), "b".repeat(32_768))) }

        Files.write(record, initial.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() })
        fails { open().snapshot() }
        fails { open().replaceIfUnchanged(0L, storedSession()) }
        check(!Files.readAllBytes(record).contentEquals(initial))
        Files.write(record, initial.copyOf(13))
        fails { open().snapshot() }
        Files.write(record, ByteArray(maximumSavedSessionBytes + 1))
        fails { open().snapshot() }
        Files.write(record, initial)

        check(restarted.replaceIfUnchanged(1L, null))
        val loggedOut = open().snapshot()
        check(loggedOut.revision == 2L && loggedOut.session == null)
        check(!first.replaceIfUnchanged(1L, storedSession()) && !first.replaceIfUnchanged(0L, storedSession()))

        val executor = Executors.newFixedThreadPool(2)
        try {
            val bothReady = CyclicBarrier(2)
            val writes = (1..2).map { index ->
                executor.submit<Boolean> {
                    val contender = open()
                    val revision = contender.snapshot().revision
                    check(revision == 2L)
                    bothReady.await(5, TimeUnit.SECONDS)
                    contender.replaceIfUnchanged(revision, storedSession(accessToken = "fixture-contender-$index"))
                }
            }
            check(writes.count { it.get(5, TimeUnit.SECONDS) } == 1)
        } finally {
            executor.shutdownNow()
        }
        val winner = open().snapshot()
        check(winner.revision == 3L && winner.session?.accessToken?.startsWith("fixture-contender-") == true)
        println("PASS encrypted session persistence, bounds, authentication, tombstone and concurrent CAS")
    } finally {
        Files.deleteIfExists(record)
        directory.deleteExisting()
    }
}
