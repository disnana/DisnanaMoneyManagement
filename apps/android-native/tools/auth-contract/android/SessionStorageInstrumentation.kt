package com.disnana.manechan.nativeapp.auth

import android.app.Activity
import android.app.Instrumentation
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import java.io.File

private const val qaPackage = "com.disnana.mane_chan.native.authqa"
private const val qaAccess = "synthetic-authqa-access"
private const val qaRefresh = "synthetic-authqa-refresh"
private const val qaAccount = "synthetic-authqa-account"

class SessionStorageInstrumentation : Instrumentation() {
    private var stage = ""

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        stage = arguments?.getString("stage").orEmpty()
        start()
    }

    override fun onStart() {
        var checkName = "isolated-api29"
        val completed = try {
            check(targetContext.packageName == qaPackage && context.packageName == qaPackage)
            check(targetContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
            check(targetContext.packageManager.getPackageInfo(qaPackage, 0).longVersionCode == 1L)
            check(Build.VERSION.SDK_INT == 29)
            check(Settings.Global.getInt(targetContext.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1)
            check(stage in setOf("save", "logout", "verify"))
            val store = AndroidSavedSessionStore(targetContext)
            val file = File(targetContext.noBackupFilesDir, "mane-native-account-v1")
            val fixture = AdmissionSession(qaAccount, "test-authqa", null, "synthetic-authqa-session",
                qaAccess, qaRefresh, 1_800_000_000L)
            when (stage) {
                "save" -> {
                    checkName = "empty-generation"
                    val empty = store.snapshot()
                    check(empty.revision == 0L && empty.session == null)
                    checkName = "encrypted-write"
                    check(store.replaceIfUnchanged(0L, fixture))
                    check(file.length() in 1L..maximumSavedSessionBytes.toLong())
                    val ciphertext = file.readBytes().toString(Charsets.UTF_8)
                    check(qaAccess !in ciphertext && qaRefresh !in ciphertext && qaAccount !in ciphertext)
                    checkName = "record-bound"
                    val oversize = AdmissionSession(qaAccount, fixture.issuer, null, fixture.sessionId,
                        "a".repeat(32_768), "b".repeat(32_768), fixture.expiresAtSeconds)
                    check(runCatching { store.replaceIfUnchanged(1L, oversize) }.exceptionOrNull()
                        is SavedAndroidSessionException)
                    check(store.snapshot().revision == 1L)
                }
                "logout" -> {
                    checkName = "restart-decrypt"
                    val saved = store.snapshot()
                    val session = checkNotNull(saved.session)
                    check(saved.revision == 1L && session.accountId == qaAccount &&
                        session.accessToken == qaAccess && session.refreshToken == qaRefresh)
                    checkName = "logout-generation"
                    check(store.replaceIfUnchanged(1L, null))
                    check(file.isFile)
                }
                "verify" -> {
                    checkName = "restart-tombstone"
                    val cleared = store.snapshot()
                    check(cleared.revision == 2L && cleared.session == null)
                    check(!store.replaceIfUnchanged(1L, fixture) && !store.replaceIfUnchanged(0L, fixture))
                    checkName = "ciphertext-integrity"
                    file.writeBytes(file.readBytes().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() })
                    val error = runCatching { store.snapshot() }.exceptionOrNull()
                    check(error is SavedAndroidSessionException && error.cause == null)
                    check(runCatching { store.replaceIfUnchanged(0L, fixture) }.exceptionOrNull()
                        is SavedAndroidSessionException)
                }
            }
            true
        } catch (_: Exception) {
            false
        }
        finish(if (completed) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply {
            putString("mane_auth_qa", if (completed) "pass" else "failed $checkName")
        })
    }
}
