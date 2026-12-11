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
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.start.stopShizuku
import moe.shizuku.manager.utils.ShizukuStateMachine

/**
 * Kernel-verified automation control surface replacing static-token broadcast receivers.
 * Authenticates callers via [Binder.getCallingUid] and their pinned APK signing certificate SHA-256.
 */
class ControlProvider : ContentProvider() {

    private val rateLimiter = ControlRateLimiter()
    private val replayGuard = ReplayGuard()

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context ?: return errorBundle("unavailable")
        val callingUid = Binder.getCallingUid()
        val packages = ctx.packageManager.getPackagesForUid(callingUid)?.toList().orEmpty()
        val signers = buildMap {
            for (pkg in packages) {
                resolvePackageSignerSha256(ctx, pkg)?.let { put(pkg, it) }
            }
        }
        val auth =
            authorizeCaller(
                enabled = ShizukuSettings.getAutomationEnabled(),
                packagesForUid = packages,
                callerSigners = signers,
                allowlist = ShizukuSettings.getAutomationAllowlist(),
            )
        val callerPackage =
            when (auth) {
                is AutomationAuthResult.Denied -> return errorBundle(auth.reason.name.lowercase())
                is AutomationAuthResult.Allowed -> auth.packageName
            }

        val nowElapsed = SystemClock.elapsedRealtime()
        val replayDeny = replayGuard.checkAndRecord(callerPackage, extras?.getString(EXTRA_NONCE), nowElapsed)
        if (replayDeny != null) return errorBundle(replayDeny.name.lowercase())

        if (!rateLimiter.tryAcquire(callerPackage, nowElapsed)) {
            return errorBundle(AutomationDenyReason.RATE_LIMITED.name.lowercase())
        }

        return dispatch(ctx, method)
    }

    private fun dispatch(ctx: Context, method: String): Bundle =
        when (method) {
            METHOD_START -> {
                ShizukuReceiverStarter.start(ctx, trigger = MANUAL_START, replaceInFlight = true)
                okBundle()
            }
            METHOD_STOP -> {
                stopShizuku(ctx)
                okBundle()
            }
            METHOD_WATCHDOG_ENABLE -> {
                ShizukuSettings.setWatchdog(ctx, true)
                okBundle()
            }
            METHOD_WATCHDOG_DISABLE -> {
                ShizukuSettings.setWatchdog(ctx, false)
                okBundle()
            }
            METHOD_WATCHDOG_TOGGLE -> {
                ShizukuSettings.setWatchdog(ctx, !ShizukuSettings.getWatchdog())
                okBundle()
            }
            METHOD_WATCHDOG_STATUS ->
                okBundle().apply {
                    putBoolean(KEY_WATCHDOG_ENABLED, ShizukuSettings.getWatchdog())
                    putBoolean(KEY_RUNNING, ShizukuStateMachine.isRunning())
                }
            else -> errorBundle("unknown_method")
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
        const val METHOD_START = "start"
        const val METHOD_STOP = "stop"
        const val METHOD_WATCHDOG_ENABLE = "watchdog_enable"
        const val METHOD_WATCHDOG_DISABLE = "watchdog_disable"
        const val METHOD_WATCHDOG_TOGGLE = "watchdog_toggle"
        const val METHOD_WATCHDOG_STATUS = "watchdog_status"

        const val EXTRA_NONCE = "nonce"
        const val KEY_OK = "ok"
        const val KEY_ERROR = "error"
        const val KEY_WATCHDOG_ENABLED = "watchdog_enabled"
        const val KEY_RUNNING = "running"

        fun authority(context: Context): String = "${context.packageName}.control"

        fun resolvePackageSignerSha256(context: Context, packageName: String): String? {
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
            return computeSignerSha256(signers)
        }

        private fun okBundle(): Bundle = Bundle().apply { putBoolean(KEY_OK, true) }

        private fun errorBundle(reason: String): Bundle =
            Bundle().apply {
                putBoolean(KEY_OK, false)
                putString(KEY_ERROR, reason)
            }
    }
}
