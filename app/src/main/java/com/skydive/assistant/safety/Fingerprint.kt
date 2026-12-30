package com.skydive.assistant.safety

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** The phone owner's fingerprint (or screen lock) before something is sent or called. */
object Fingerprint {
    private val SENDS = Regex("""^\s*(?:send|call|reply|forward|voice call|video call|start (?:voice |video )?call)\b""", RegexOption.IGNORE_CASE)

    fun isSendOrCall(label: String) = SENDS.containsMatchIn(label)

    internal var gate: CompletableDeferred<Boolean>? = null

    fun hasLock(context: Context) = context.getSystemService(KeyguardManager::class.java).isDeviceSecure

    /** False when refused, ignored for a minute, or there is no screen lock to check against. */
    suspend fun ask(context: Context, what: String): Boolean {
        if (!hasLock(context)) return false
        val answer = CompletableDeferred<Boolean>()
        gate = answer
        context.startActivity(Intent(context, UnlockActivity::class.java).putExtra("what", what).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return try {
            withTimeoutOrNull(60_000L) { answer.await() } == true
        } finally {
            gate = null
        }
    }
}

class UnlockActivity : Activity() {
    private val cancel = CancellationSignal()

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        if (Fingerprint.gate == null) return finish()
        val title = "Confirm it's you"
        val what = "Skynomad wants to ${intent.getStringExtra("what").orEmpty()}"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricPrompt.Builder(this).setTitle(title).setDescription(what)
                .setAllowedAuthenticators(Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL)
                .build()
                .authenticate(cancel, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = done(true)
                    override fun onAuthenticationError(code: Int, message: CharSequence) = done(false)
                })
        } else {
            @Suppress("DEPRECATION")
            val screen = getSystemService(KeyguardManager::class.java).createConfirmDeviceCredentialIntent(title, what) ?: return done(false)
            @Suppress("DEPRECATION")
            startActivityForResult(screen, 1)
        }
    }

    @Deprecated("Only used below Android 11")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) = done(result == RESULT_OK)

    private fun done(ok: Boolean) {
        Fingerprint.gate?.complete(ok)
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
            cancel.cancel()
            Fingerprint.gate?.complete(false)
        }
    }
}
