package moe.shizuku.manager.control

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.SystemClock
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.stop.StopMark
import moe.shizuku.manager.stop.stopShizuku
import moe.shizuku.manager.utils.ShizukuStateMachine
import rikka.shizuku.server.SignerSha256
import rikka.shizuku.server.computePackageSignerSha256

/**
 * Kernel-verified automation control surface authenticating callers by [Binder.getCallingUid] and their pinned APK
 * signing certificate SHA-256.
 */
class ControlProvider : ContentProvider() {

    private val rateLimiter = ControlRateLimiter()
    private val replayGuard = ReplayGuard()

    override fun onCreate(): Boolean = true

    // Each refusal is a guard clause answering with its own error; detekt counts the one inside the auth match.
    @Suppress("ReturnCount")
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context ?: return errorBundle(AutomationDenyReason.UNAVAILABLE)
        ShizukuApplication.awaitCreated()
        val callingUid = Binder.getCallingUid()
        val packages = ctx.packageManager.getPackagesForUid(callingUid)?.toList().orEmpty()
        val signers = buildMap {
            for (pkg in packages) {
                resolvePackageSigner(ctx, pkg)?.let { put(pkg, it) }
            }
        }
        val callerPackage =
            when (
                val auth =
                    authorizeCaller(
                        enabled = ShizukuSettings.getAutomationEnabled(),
                        packagesForUid = packages,
                        callerSigners = signers,
                        allowlist = ShizukuSettings.getAutomationAllowlist(),
                    )
            ) {
                is AutomationAuthResult.Denied -> return errorBundle(auth.reason)
                is AutomationAuthResult.Allowed -> auth.packageName
            }

        val parsedMethod = ControlMethod.fromWire(method) ?: return errorBundle(AutomationDenyReason.UNKNOWN_METHOD)
        val nowElapsed = SystemClock.elapsedRealtime()
        if (!rateLimiter.tryAcquire(callerPackage, nowElapsed)) return errorBundle(AutomationDenyReason.RATE_LIMITED)
        val replayed = replayGuard.checkAndRecord(callerPackage, extras?.getString(EXTRA_NONCE), nowElapsed)
        if (replayed != null) return errorBundle(replayed)
        return dispatch(ctx, parsedMethod)
    }

    private fun okBundle(): Bundle = Bundle().apply { putBoolean(KEY_OK, true) }

    private fun errorBundle(reason: AutomationDenyReason): Bundle {
        // Collapse unauthenticated denials to a single wire error so callers cannot probe automation state.
        val wireError =
            when (reason) {
                AutomationDenyReason.DISABLED,
                AutomationDenyReason.EMPTY_ALLOWLIST,
                AutomationDenyReason.NO_MATCHING_PACKAGE,
                AutomationDenyReason.SIGNER_MISMATCH -> "denied"
                AutomationDenyReason.UNAVAILABLE,
                AutomationDenyReason.RATE_LIMITED,
                AutomationDenyReason.REPLAYED_NONCE,
                AutomationDenyReason.INVALID_NONCE,
                AutomationDenyReason.UNKNOWN_METHOD,
                AutomationDenyReason.HIDING_NOT_RESTORED -> reason.wire
            }
        return Bundle().apply {
            putBoolean(KEY_OK, false)
            putString(KEY_ERROR, wireError)
        }
    }

    private fun dispatch(ctx: Context, method: ControlMethod): Bundle =
        when (method) {
            ControlMethod.START -> {
                ShizukuReceiverStarter.start(ctx, trigger = MANUAL_START, replaceInFlight = true)
                okBundle()
            }
            ControlMethod.STOP -> {
                when (stopShizuku(ctx, StopMark.STOP, byUser = false)) {
                    Stopping,
                    Overtaken -> okBundle()
                    is HidingStuck -> errorBundle(AutomationDenyReason.HIDING_NOT_RESTORED)
                }
            }
            ControlMethod.WATCHDOG_ENABLE -> {
                ShizukuSettings.setWatchdog(ctx, true)
                okBundle()
            }
            ControlMethod.WATCHDOG_DISABLE -> {
                ShizukuSettings.setWatchdog(ctx, false)
                okBundle()
            }
            ControlMethod.WATCHDOG_TOGGLE -> {
                ShizukuSettings.setWatchdog(ctx, !ShizukuSettings.getWatchdog())
                okBundle()
            }
            ControlMethod.WATCHDOG_STATUS ->
                okBundle().apply {
                    putBoolean(KEY_WATCHDOG_ENABLED, ShizukuSettings.getWatchdog())
                    putBoolean(KEY_RUNNING, ShizukuStateMachine.isRunning())
                }
        }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        const val EXTRA_NONCE = "nonce"
        const val KEY_OK = "ok"
        const val KEY_ERROR = "error"
        const val KEY_WATCHDOG_ENABLED = "watchdog_enabled"
        const val KEY_RUNNING = "running"

        fun resolvePackageSigner(context: Context, packageName: String): SignerSha256? {
            val pi =
                try {
                    context.packageManager.getPackageInfo(
                        packageName,
                        PackageManager.GET_SIGNING_CERTIFICATES,
                    )
                } catch (_: PackageManager.NameNotFoundException) {
                    return null
                }
            val signers = pi.signingInfo?.apkContentsSigners?.map { it.toByteArray() }.orEmpty()
            return computePackageSignerSha256(signers)
        }
    }
}
