package rikka.shizuku.server

import android.content.IContentProvider
import android.os.Binder
import android.os.IBinder
import kirizuku.log.BinderTrigger
import kirizuku.log.Handover
import kirizuku.log.Log
import kirizuku.log.Recipient
import kirizuku.log.ServerBinder
import kirizuku.log.ServerEvent
import moe.shizuku.starter.util.IContentProviderCompat
import rikka.hidden.compat.ActivityManagerApis
import rikka.hidden.compat.DeviceIdleControllerApis
import rikka.shizuku.protocol.deliveryBundle
import rikka.shizuku.server.util.Android17Compat

/**
 * Hands the server's [binder] to the manager and to apps, through their providers; each hand-over is one record. Apps
 * in a user [servesUser] turns away get none.
 */
class BinderHandover(
    private val binder: Binder,
    private val manager: String,
    val servesUser: (userId: Int) -> Boolean,
    private val verifyManager: () -> Boolean = { true },
) {

    fun toManager(userId: Int, trigger: BinderTrigger) {
        if (!verifyManager()) return
        if (toApp(manager, userId, MANAGER, trigger, attempt = 1) == TAKEN) return
        // The retry force stops the manager: pointless, and costly, in a work profile it is not installed in.
        if (!managerMayBeInstalled(userId)) {
            Log.event(ServerEvent.ManagerRetrySkipped(userId))
            return
        }

        // Sometimes fails for unknown reasons; a force stop and retry works.
        ActivityManagerApis.forceStopPackageNoThrow(manager, userId)
        try {
            Thread.sleep(MANAGER_RESTART_WAIT_MS)
        } catch (_: InterruptedException) {
            // Only a shorter wait before the retry.
        }
        val _ = toApp(manager, userId, MANAGER, trigger, attempt = 2)
    }

    private fun managerMayBeInstalled(userId: Int): Boolean =
        try {
            Android17Compat.getApplicationInfo(manager, 0, userId) != null
        } catch (
            // When it cannot be told, the retry is made.
            @Suppress("TooGenericExceptionCaught") ignored: Throwable) {
            true
        }

    /** One hand-over, written as one record. */
    fun toApp(packageName: String, userId: Int, to: Recipient, trigger: BinderTrigger, attempt: Int): Handover {
        try {
            DeviceIdleControllerApis.addPowerSaveTempWhitelistApp(
                packageName,
                POWER_SAVE_WHITELIST_MS,
                userId,
                REASON_SHELL,
                "shell",
            )
        } catch (
            // The app may still take the binder without the exemption.
            @Suppress("TooGenericExceptionCaught") tr: Throwable) {
            Log.event(ServerEvent.IdleExemptionFailed(packageName, userId, tr))
        }

        val name = "$packageName.shizuku"
        var provider: IContentProvider? = null
        // system_server keys external providers by token in a HashMap, and BinderProxy has no hashCode, so removal
        // would never match; a null token makes it use a count instead.
        val token: IBinder? = null

        var failure: Throwable? = null
        val result: Handover =
            try {
                provider = ActivityManagerApis.getContentProviderExternal(name, userId, token, name)
                when {
                    provider == null -> NO_PROVIDER
                    !provider.asBinder().pingBinder() -> PROVIDER_DEAD
                    else -> {
                        val reply =
                            IContentProviderCompat.call(
                                provider,
                                null,
                                name,
                                "sendBinder",
                                null,
                                deliveryBundle(binder),
                            )
                        if (reply == null) NOT_TAKEN else TAKEN
                    }
                }
            } catch (
                // Whatever the app's provider throws, the hand-over failed and says why.
                @Suppress("TooGenericExceptionCaught") tr: Throwable) {
                failure = tr
                FAILED
            } finally {
                if (provider != null) {
                    try {
                        ActivityManagerApis.removeContentProviderExternal(name, token)
                    } catch (
                        // The hand-over is decided; only the provider's release failed.
                        @Suppress("TooGenericExceptionCaught") tr: Throwable) {
                        Log.event(ServerEvent.ProviderReleaseFailed(packageName, userId, tr))
                    }
                }
            }

        val record = ServerBinder.of(packageName, userId, to, trigger, attempt, result)
        Log.event(failure?.let(record::withError) ?: record)
        return result
    }

    private companion object {
        const val MANAGER_RESTART_WAIT_MS = 1000L

        const val POWER_SAVE_WHITELIST_MS = 30 * 1000L

        /** PowerExemptionManager#REASON_SHELL. */
        const val REASON_SHELL = 316
    }
}
