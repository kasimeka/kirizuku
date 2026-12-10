package moe.shizuku.stub

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import kirizuku.log.AppVersion
import kirizuku.log.Environment
import kirizuku.log.Log
import kirizuku.log.ProcessKind
import kirizuku.log.StubForward
import kirizuku.log.StubVia

/**
 * Passes requests for the original package on to the hidden copy. The caller's binder travels in the request, so the
 * copy answers it directly.
 */
object StubForwarding {

    const val TARGET_META_DATA = "moe.shizuku.stub.target"

    /** The copy a request is passed on to, as this stub's manifest names it. */
    sealed interface Target {
        data class Found(val packageName: String) : Target

        data object None : Target

        data class Unreadable(val error: Throwable) : Target
    }

    fun target(context: Context): Target =
        try {
            val declared =
                context.packageManager
                    .getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
                    .metaData
                    ?.getString(TARGET_META_DATA)
            // Forwarding to itself would loop.
            if (declared == null || declared == context.packageName) None else Target.Found(declared)
        } catch (
            // Whatever reading its own manifest throws, there is nothing to forward to.
            @Suppress("TooGenericExceptionCaught") tr: Throwable) {
            Target.Unreadable(tr)
        }

    /** The component is cleared: the platform fills it in for a cold receiver, and it outranks the package. */
    fun forwarded(intent: Intent, target: String): Intent =
        Intent(intent).setComponent(null).setPackage(target).addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)

    /** The leading package name translated to the copy's, which it compares actions against. */
    fun translatedAction(action: String?, ownPackage: String, target: String): String? =
        action?.takeIf { it.startsWith("$ownPackage.") }?.let { target + it.substring(ownPackage.length) }

    /**
     * Passes a request that came [via] one way on with [forward] when there is a copy to pass it to, and writes how it
     * went as one record.
     */
    inline fun forward(context: Context, via: StubVia, action: String?, forward: (target: String) -> StubForward) {
        val record =
            when (val target = target(context)) {
                is Found -> forward(target.packageName)
                None -> StubForward.NoTarget(via, action)
                is Unreadable -> StubForward.TargetUnreadable(via, action, target.error)
            }
        StubLog.write(record)
    }
}

/** The stub's records: to logcat only, as the stub's, since the stub has no store of its own. */
object StubLog {
    init {
        Log.initMirrorOnly(
            Environment.current(
                AppVersion(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong()),
                ProcessKind.STUB,
            )
        )
    }

    fun write(record: StubForward) = Log.event(record)
}
