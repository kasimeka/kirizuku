package moe.shizuku.manager.authorization

import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.widget.Toast
import androidx.activity.ComponentActivity
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings

/** Confirms a permanent Shizuku grant with the device's own authentication via the framework [BiometricPrompt]. */
object GrantAuthenticator {

    suspend fun authenticate(activity: ComponentActivity): Boolean {
        if (!ShizukuSettings.getRequireGrantAuthentication()) return true
        if (activity.isFinishing) return false

        val allowed =
            BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL

        val manager = activity.getSystemService(BiometricManager::class.java)
        if (manager == null || manager.canAuthenticate(allowed) != BiometricManager.BIOMETRIC_SUCCESS) {
            Toast.makeText(activity, R.string.grant_auth_unavailable, Toast.LENGTH_LONG).show()
            return false
        }

        return suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            val prompt =
                BiometricPrompt.Builder(activity)
                    .setTitle(activity.getString(R.string.grant_auth_title))
                    .setSubtitle(activity.getString(R.string.grant_auth_subtitle))
                    .setAllowedAuthenticators(allowed)
                    .build()

            prompt.authenticate(
                signal,
                activity.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (continuation.isActive) continuation.resume(true)
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (continuation.isActive) continuation.resume(false)
                    }

                    override fun onAuthenticationFailed() {
                        // The prompt stays up and lets the user try again.
                    }
                },
            )
            continuation.invokeOnCancellation { signal.cancel() }
        }
    }
}
