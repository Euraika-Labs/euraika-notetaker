package net.euraika.notetaker.android.app

import android.os.Build
import android.view.WindowManager
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import net.euraika.notetaker.android.R

/**
 * The screen lock (the iPhone's Face ID lock): with it on, Euraika-Notetaker asks for the fingerprint, face or PIN each time it
 * comes back from the background, and the recent-apps preview never shows the meetings.
 */
class LockController(private val model: AppModel) {
    var locked by mutableStateOf(enabled)
        private set
    var authenticating by mutableStateOf(false)
        private set
    var failure by mutableStateOf<String?>(null)
        private set

    /** The setting is on and this phone can check its owner (a screen lock is set). Without one the lock could never open. */
    val enabled: Boolean get() = model.prefs.getBoolean(AppModel.LOCK, false) && available(model.context)

    val showing: Boolean get() = enabled && locked

    /** Euraika-Notetaker went to the background. */
    fun stopped() {
        if (enabled) { locked = true; failure = null }
    }

    /** Euraika-Notetaker is on screen again: ask, once. */
    fun started(activity: FragmentActivity) {
        applySecure(activity)
        if (!enabled) { locked = false; return }
        // once the window is up, so the prompt never races the activity starting
        if (locked && !authenticating) activity.window.decorView.post { authenticate(activity) }
    }

    /** The setting changed in Settings. */
    fun settingChanged(activity: FragmentActivity) {
        if (!enabled) locked = false
        applySecure(activity)
    }

    fun authenticate(activity: FragmentActivity) {
        if (!enabled || !locked || authenticating) return
        if (!activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return
        authenticating = true
        failure = null
        val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                authenticating = false
                locked = false
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                authenticating = false
                // they chose not to; the Unlock button stays
                val cancelled = errorCode == BiometricPrompt.ERROR_USER_CANCELED || errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                    errorCode == BiometricPrompt.ERROR_CANCELED
                if (!cancelled) failure = activity.getString(R.string.unlock_failed)
            }
        })
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle(activity.getString(R.string.locked))
                .setSubtitle(activity.getString(R.string.unlock_reason))
                .setAllowedAuthenticators(BIOMETRIC_WEAK or DEVICE_CREDENTIAL)
                .build(),
        )
    }

    /** Keeps the meetings out of the recent-apps preview while the lock is on. */
    private fun applySecure(activity: FragmentActivity) {
        val on = enabled
        if (Build.VERSION.SDK_INT >= 33) {
            activity.setRecentsScreenshotEnabled(!on)
        } else if (on) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    companion object {
        fun available(context: android.content.Context): Boolean =
            BiometricManager.from(context).canAuthenticate(BIOMETRIC_WEAK or DEVICE_CREDENTIAL) == BiometricManager.BIOMETRIC_SUCCESS
    }
}
