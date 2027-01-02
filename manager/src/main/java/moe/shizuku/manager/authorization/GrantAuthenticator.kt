package moe.shizuku.manager.authorization

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.widget.Toast
import androidx.activity.ComponentActivity
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings

internal enum class Confirmation {
    CONFIRMED,
    REFUSED,

    /** The phone has no screen lock, so nobody can show that they are its owner. */
    UNAVAILABLE,
}

/** Has the user confirm with the device's own authentication, via the framework [BiometricPrompt]. */
object GrantAuthenticator {
    private const val ALLOWED =
        BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL

    /** For a grant that only needs it while the user's setting says so. */
    suspend fun authenticate(activity: ComponentActivity): Boolean =
        !ShizukuSettings.getRequireGrantAuthentication() || authenticateAlways(activity)

    /** For what gives root away, whatever the setting says. */
    suspend fun authenticateAlways(activity: ComponentActivity): Boolean {
        val answer = confirm(activity, activity.getString(R.string.grant_auth_subtitle))
        if (answer == Confirmation.UNAVAILABLE) {
            Toast.makeText(activity, R.string.grant_auth_unavailable, Toast.LENGTH_LONG).show()
        }
        return answer == Confirmation.CONFIRMED
    }

    internal fun isAvailable(context: Context): Boolean =
        context.getSystemService(BiometricManager::class.java)?.canAuthenticate(ALLOWED) ==
            BiometricManager.BIOMETRIC_SUCCESS

    internal suspend fun confirm(
        activity: ComponentActivity,
        subtitle: String,
        reason: String? = null,
    ): Confirmation {
        if (activity.isFinishing) return Confirmation.REFUSED
        if (!isAvailable(activity)) return Confirmation.UNAVAILABLE

        return suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            val prompt =
                BiometricPrompt.Builder(activity)
                    .setTitle(activity.getString(R.string.grant_auth_title))
                    .setSubtitle(subtitle)
                    .apply { reason?.let(::setDescription) }
                    .setAllowedAuthenticators(ALLOWED)
                    .build()

            prompt.authenticate(
                signal,
                activity.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (continuation.isActive) continuation.resume(Confirmation.CONFIRMED)
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (continuation.isActive) continuation.resume(Confirmation.REFUSED)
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
