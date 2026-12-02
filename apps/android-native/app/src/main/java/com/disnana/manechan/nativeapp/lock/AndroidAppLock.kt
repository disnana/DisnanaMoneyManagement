package com.disnana.manechan.nativeapp.lock

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.AtomicFile
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

internal data class LockNotice(val title: String, val detail: String)

internal enum class AndroidAuthMethod { BIOMETRIC_PROMPT, LEGACY_DEVICE_CREDENTIAL }

internal data class ActiveLockPrompt(val request: LockRequest, val method: AndroidAuthMethod)

/** The no-backup file contains one on/off setting. Only a missing file defaults to off. */
private class LockPreference(application: Application) {
    private val directory: File? = application.noBackupFilesDir
    private val value = directory?.let { AtomicFile(File(it, "mane-native-app-lock")) }

    fun enabled(): Boolean = read() != "off"

    private fun read(): String {
        val atomic = value ?: return "unreadable"
        return try {
            when (atomic.readFully().decodeToString()) {
                "on\n" -> "on"
                "off\n" -> "off"
                else -> "unreadable"
            }
        } catch (_: FileNotFoundException) {
            val path = atomic.baseFile
            if (path.exists() || File(path.path + ".bak").exists()) "unreadable" else "off"
        } catch (_: IOException) {
            "unreadable"
        } catch (_: SecurityException) {
            "unreadable"
        }
    }

    fun write(enabled: Boolean): Boolean {
        val atomic = value ?: return false
        val expected = if (enabled) "on" else "off"
        val output = try { atomic.startWrite() } catch (_: IOException) { return false } catch (_: SecurityException) { return false }
        try {
            output.write("$expected\n".encodeToByteArray())
            atomic.finishWrite(output)
        } catch (_: IOException) {
            atomic.failWrite(output)
            return false
        }
        return read() == expected
    }
}

/** Activity recreation can rebind a pending system prompt. A new process starts locked. */
internal class LockSession(application: Application) : AndroidViewModel(application) {
    private val preference = LockPreference(application)

    var state by mutableStateOf(LockState(preference.enabled()))
        private set

    var notice by mutableStateOf<LockNotice?>(null)
        private set

    var activePrompt: ActiveLockPrompt? = null

    val documents = PendingDocumentResults<List<Uri>>()
    var cameraCapture: ReceiptCameraCapture? = null

    override fun onCleared() {
        documents.clear()
        cameraCapture?.close()
        cameraCapture = null
        super.onCleared()
    }

    fun showNotice(title: String, detail: String) {
        notice = LockNotice(title, detail)
    }

    fun clearNotice() {
        notice = null
    }

    fun send(event: LockEvent): LockRequest? {
        val step = transition(state, event)
        state = step.state
        return when (val effect = step.effect) {
            is LockEffect.Authenticate -> effect.request
            is LockEffect.Persist -> {
                viewModelScope.launch {
                    val saved = withContext(Dispatchers.IO) { preference.write(effect.write.enabled) }
                    send(LockEvent.PreferenceWritten(effect.write.id, saved))
                    if (!saved) showNotice("設定を保存できませんでした", "アプリのロック設定を確認して、もう一度お試しください。")
                }
                null
            }
            null -> null
        }
    }
}

internal class AndroidAppLock(
    private val activity: FragmentActivity,
    private val session: LockSession,
) {
    private val biometricManager = BiometricManager.from(activity)
    private val keyguard = activity.getSystemService(KeyguardManager::class.java)
    private val mainExecutor = ContextCompat.getMainExecutor(activity)
    private val hadSecureFlag = (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
    private var lastWindowProtection: Boolean? = null

    private val credentialLauncher = activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val matching = session.activePrompt?.takeIf { it.method == AndroidAuthMethod.LEGACY_DEVICE_CREDENTIAL }
        if (matching != null) finish(matching, result.resultCode == Activity.RESULT_OK)
    }

    init {
        session.activePrompt?.takeIf { it.method == AndroidAuthMethod.BIOMETRIC_PROMPT }?.let(::newBiometricPrompt)
        protectWindow()
    }

    fun paused() = send(LockEvent.Paused)
    fun backgrounded() = send(LockEvent.Backgrounded(SystemClock.elapsedRealtime()))
    fun resumed(): Boolean {
        val request = session.send(LockEvent.Resumed(SystemClock.elapsedRealtime()))
        val lockedAtResume = session.state.locked
        protectWindow()
        if (request != null) authenticate(request)
        return lockedAtResume
    }

    fun unlock() {
        if (session.state.busy || !session.state.locked) return
        session.clearNotice()
        send(LockEvent.UnlockRequested)
    }

    fun setEnabled(enabled: Boolean) {
        if (session.state.busy || session.state.enabled == enabled || session.state.showCover) return
        session.clearNotice()
        if (!enabled) {
            send(LockEvent.DisableRequested)
            return
        }
        val enrolled = biometricManager.canAuthenticate(BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS
        if (!enrolled) {
            session.showNotice("ロックを使えません", "端末の設定で顔認証または指紋認証を登録してください。")
            return
        }
        send(LockEvent.EnableRequested(canAuthenticate = true))
    }

    /** Keeps recents protection synchronized before lifecycle changes and before new frames. */
    fun protectWindow() {
        val protect = session.state.enabled || session.state.pendingWrite?.enabled == true
        if (lastWindowProtection == protect) return
        lastWindowProtection = protect
        if (Build.VERSION.SDK_INT >= 33) {
            activity.setRecentsScreenshotEnabled(!protect)
        } else if (protect) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else if (!hadSecureFlag) {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun send(event: LockEvent) {
        val request = session.send(event)
        protectWindow()
        if (request != null) authenticate(request)
    }

    private fun authenticate(request: LockRequest) {
        val hasCredential = keyguard?.isDeviceSecure == true
        val authenticator = when {
            Build.VERSION.SDK_INT >= 30 -> BIOMETRIC_WEAK or DEVICE_CREDENTIAL
            hasCredential -> BIOMETRIC_WEAK or DEVICE_CREDENTIAL
            else -> BIOMETRIC_WEAK
        }
        val enrolled = biometricManager.canAuthenticate(BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS
        val useLegacy = Build.VERSION.SDK_INT < 30 && hasCredential && !enrolled
        val method = if (useLegacy) AndroidAuthMethod.LEGACY_DEVICE_CREDENTIAL else AndroidAuthMethod.BIOMETRIC_PROMPT
        val prompt = ActiveLockPrompt(request, method)
        session.activePrompt = prompt

        if (activity.isFinishing || activity.isDestroyed ||
            (method == AndroidAuthMethod.BIOMETRIC_PROMPT && activity.supportFragmentManager.isStateSaved)
        ) {
            finish(prompt, false)
            return
        }

        val title = when (request.purpose) {
            LockPurpose.UNLOCK -> "マネーちゃんのロックを解除"
            LockPurpose.ENABLE -> "アプリのロックを有効にする"
        }
        try {
            if (useLegacy) {
                launchLegacyCredential(title, prompt)
            } else if (biometricManager.canAuthenticate(authenticator) == BiometricManager.BIOMETRIC_SUCCESS) {
                val info = BiometricPrompt.PromptInfo.Builder().setTitle(title).setAllowedAuthenticators(authenticator)
                if ((authenticator and DEVICE_CREDENTIAL) == 0) info.setNegativeButtonText("キャンセル")
                newBiometricPrompt(prompt).authenticate(info.build())
            } else {
                unavailable(prompt)
            }
        } catch (_: RuntimeException) {
            unavailable(prompt)
        }
    }

    @Suppress("DEPRECATION")
    private fun launchLegacyCredential(title: String, prompt: ActiveLockPrompt) {
        val intent = keyguard?.createConfirmDeviceCredentialIntent(title, null)
        if (intent == null) unavailable(prompt) else credentialLauncher.launch(intent)
    }

    private fun newBiometricPrompt(prompt: ActiveLockPrompt) = BiometricPrompt(
        activity, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                finish(prompt, true)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                when (errorCode) {
                    BiometricPrompt.ERROR_CANCELED, BiometricPrompt.ERROR_USER_CANCELED, BiometricPrompt.ERROR_NEGATIVE_BUTTON ->
                        finish(prompt, false)
                    else -> unavailable(prompt)
                }
            }
        },
    )

    private fun unavailable(prompt: ActiveLockPrompt) {
        if (session.activePrompt != prompt) return
        session.showNotice("認証できませんでした", "端末の画面ロック設定を確認して、もう一度お試しください。")
        finish(prompt, false)
    }

    private fun finish(prompt: ActiveLockPrompt, authenticated: Boolean) {
        if (session.activePrompt != prompt) return
        session.activePrompt = null
        send(LockEvent.AuthFinished(prompt.request.id, authenticated, SystemClock.elapsedRealtime()))
    }
}
