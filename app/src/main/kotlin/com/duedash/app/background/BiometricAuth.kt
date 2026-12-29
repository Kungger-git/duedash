package com.duedash.app.background

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.provider.Settings
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/** Thin wrapper around BiometricPrompt so the lock UI can be tested without hardware. */
object BiometricAuth {
    private const val AUTHENTICATORS =
        BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK

    fun canAuthenticate(context: Context): Boolean = runCatching {
        BiometricManager.from(context.applicationContext)
            .canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS
    }.getOrDefault(false)

    fun prompt(
        activity: FragmentActivity,
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
        onCancel: () -> Unit,
    ) {
        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    when (errorCode) {
                        BiometricPrompt.ERROR_USER_CANCELED,
                        BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                        BiometricPrompt.ERROR_CANCELED,
                        -> onCancel()
                        else -> onError(errString.toString())
                    }
                }

                override fun onAuthenticationFailed() {
                    // A mismatch keeps the system prompt open for another try.
                }
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock DueDash")
            .setSubtitle("Verify it's you to view your payments")
            .setAllowedAuthenticators(AUTHENTICATORS)
            .setNegativeButtonText("Cancel")
            .setConfirmationRequired(false)
            .build()
        prompt.authenticate(info)
    }
}

fun Context.findFragmentActivity(): FragmentActivity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is FragmentActivity) return current
        val next = current.baseContext
        if (next == null || next === current) return null
        current = next
    }
    return current as? FragmentActivity
}

/** Prompt seam so the lock UI can be driven deterministically in host tests. */
interface BiometricRunner {
    fun isAvailable(context: Context): Boolean

    fun prompt(
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
        onCancel: () -> Unit,
    )
}

/** Default runner used outside tests: shows the system BiometricPrompt on the activity. */
fun defaultBiometricRunner(context: Context): BiometricRunner = object : BiometricRunner {
    override fun isAvailable(context: Context): Boolean = BiometricAuth.canAuthenticate(context)

    override fun prompt(
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
        onCancel: () -> Unit,
    ) {
        val activity = context.findFragmentActivity()
        if (activity == null) {
            onError("Biometric unlock is only available inside the app.")
        } else {
            BiometricAuth.prompt(activity, onSuccess, onError, onCancel)
        }
    }
}

/** Opens the system screen where the user can enroll a fingerprint or face. */
fun openBiometricSettings(context: Context) {
    val intent = Intent(Settings.ACTION_SECURITY_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(intent)
    } catch (_: Throwable) {
        // Some OEM builds hide the security settings activity; nothing harmful to do.
    }
}
