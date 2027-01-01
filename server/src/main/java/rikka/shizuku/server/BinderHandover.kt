package rikka.shizuku.server

import android.app.IActivityManager
import android.content.Context
import android.content.IContentProvider
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.ServiceManager
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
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

/** Action after the first binder hand-over to the manager did not return [Handover.TAKEN]. */
enum class ManagerHandoverAction {
    DONE,
    FORCE_STOP_AND_RETRY,
}

/**
 * Only [BinderTrigger.START] may force-stop a wedged manager and retry. Force-stopping on [BinderTrigger.APP_STARTED]
 * kills the app the user just opened and causes an infinite kill/restart loop when the retry's cold start re-triggers
 * the process and uid observers.
 */
fun decideManagerRetry(
    trigger: BinderTrigger,
    firstAttempt: Handover,
    managerAlreadyAttached: Boolean,
): ManagerHandoverAction =
    if (firstAttempt == Handover.TAKEN || managerAlreadyAttached || trigger != BinderTrigger.START) {
        ManagerHandoverAction.DONE
    } else {
        ManagerHandoverAction.FORCE_STOP_AND_RETRY
    }

/** Where an app's provider is taken from for a hand-over, and given back to. */
interface ExternalProviders<P : Any> {
    fun take(name: String, userId: Int): P?

    /** Android frees a provider only in the user it was taken in; one that is held keeps its app from ever sleeping. */
    fun release(name: String, userId: Int)
}

/** What [use] makes of the provider, which is given back whatever happens; [use] gets null when there is none. */
fun <P : Any, R> ExternalProviders<P>.lend(
    name: String,
    userId: Int,
    onReleaseFailed: (Throwable) -> Unit,
    use: (P?) -> R,
): R {
    val provider = take(name, userId)
    return try {
        use(provider)
    } finally {
        if (provider != null) {
            try {
                release(name, userId)
            } catch (
                // The hand-over is decided; only the provider's release failed.
                @Suppress("TooGenericExceptionCaught") tr: Throwable) {
                onReleaseFailed(tr)
            }
        }
    }
}

private object PlatformProviders : ExternalProviders<IContentProvider> {
    // system_server keys external providers by token in a HashMap, and BinderProxy has no hashCode, so removal
    // would never match; a null token makes it use a count instead.
    private val TOKEN: IBinder? = null

    override fun take(name: String, userId: Int): IContentProvider? =
        ActivityManagerApis.getContentProviderExternal(name, userId, TOKEN, name)

    /** By name: the hidden API stubs know only the call without a user, which looks in the caller's own. */
    override fun release(name: String, userId: Int) {
        val activityManager = IActivityManager.Stub.asInterface(ServiceManager.getService(Context.ACTIVITY_SERVICE))
        val _ =
            IActivityManager::class
                .java
                .getMethod(
                    "removeContentProviderExternalAsUser",
                    String::class.java,
                    IBinder::class.java,
                    Int::class.javaPrimitiveType,
                )
                .invoke(activityManager, name, TOKEN, userId)
    }
}

/**
 * Hands the server's [binder] to the manager and to apps, through their providers; each hand-over is one record. Apps
 * in a user [servesUser] turns away get none.
 */
class BinderHandover(
    private val binder: Binder,
    private val manager: String,
    val servesUser: (userId: Int) -> Boolean,
    private val verifyManager: () -> Boolean,
    private val isManagerAttached: (userId: Int) -> Boolean = { false },
) {

    // Serializes concurrent START / ProcessObserver / UidObserver hand-overs so they do not race on
    // getContentProviderExternal / removeContentProviderExternal with a null token.
    private val managerLock = Any()

    @Volatile private var isLeaving = false

    private val waits = Executors.newCachedThreadPool { Thread(it, "BinderToClient").apply { isDaemon = true } }

    /** From here on nobody is given the binder: whoever starts now would take the server for one that stays. */
    fun leave() {
        isLeaving = true
    }

    fun toManager(userId: Int, trigger: BinderTrigger) {
        synchronized(managerLock) {
            val alreadyThere = trigger == BinderTrigger.APP_STARTED && isManagerAttached(userId)
            if (alreadyThere || !verifyManager()) return
            val first = toApp(manager, userId, MANAGER, trigger, attempt = 1)
            if (isLeaving) return
            when (decideManagerRetry(trigger, first, isManagerAttached(userId))) {
                ManagerHandoverAction.DONE -> Unit
                ManagerHandoverAction.FORCE_STOP_AND_RETRY -> forceStopAndRetry(userId, trigger)
            }
        }
    }

    /** Sometimes the first hand-over fails for unknown reasons; a force stop and retry works. */
    private fun forceStopAndRetry(userId: Int, trigger: BinderTrigger) {
        // The retry force stops the manager: pointless, and costly, in a work profile it is not installed in.
        if (!managerMayBeInstalled(userId)) {
            Log.event(ServerEvent.ManagerRetrySkipped(userId))
            return
        }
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

    /**
     * A hand-over to an app, waited for only so long: its provider may never answer, and the other apps would then
     * never get theirs. The call itself cannot be ended and keeps its thread.
     */
    fun toClient(packageName: String, userId: Int, trigger: BinderTrigger): Handover {
        val answer =
            waits.submit<Handover> {
                if (trigger == START) toRunningApp(packageName, userId)
                else toApp(packageName, userId, APP, trigger, attempt = 1)
            }
        return try {
            answer.get(APP_WAIT_SECONDS_MAX, TimeUnit.SECONDS)
        } catch (e: TimeoutException) {
            Log.event(ServerBinder.of(packageName, userId, APP, trigger, attempt = 1, FAILED).withError(e))
            FAILED
        }
    }

    /**
     * Not waited for: an app whose provider never answers would hold up the platform's news of every other app. At most
     * one is under way for each process, as the call ends with it.
     */
    fun toStartedApp(packageName: String, userId: Int) = waits.execute {
        val _ = toApp(packageName, userId, APP, APP_STARTED, attempt = 1)
    }

    /**
     * The start's hand-over to an app that was running before it. One whose provider is dead is stopped and asked once
     * more, as the official server does: nothing else would reach it until it starts again by itself.
     */
    private fun toRunningApp(packageName: String, userId: Int): Handover {
        val first = toApp(packageName, userId, APP, START, attempt = 1)
        if (first != PROVIDER_DEAD) return first
        ActivityManagerApis.forceStopPackageNoThrow(packageName, userId)
        Thread.sleep(APP_RESTART_WAIT_MS)
        return toApp(packageName, userId, APP, START, attempt = 2)
    }

    /**
     * Tells the manager of every other user that this stop was wanted, or its watchdog starts the server again. Waited
     * for together, and only so long: a manager that never answers must not keep the server from going.
     */
    fun tellOthersOfStop(stoppedBy: Int, isUntilStart: Boolean, userIds: Collection<Int>) {
        val news = Bundle().apply { putBoolean(ServerConstants.EXTRA_IS_UNTIL_START, isUntilStart) }
        val told = userIds.filter { it != stoppedBy }.map { userId -> waits.submit { tellOfStop(userId, news) } }
        val giveUpAtNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(STOP_NEWS_MS_MAX)
        told.forEach {
            val _ = runCatching { it.get(giveUpAtNs - System.nanoTime(), TimeUnit.NANOSECONDS) }
        }
    }

    private fun tellOfStop(userId: Int, news: Bundle) {
        val name = "$manager.shizuku"
        PlatformProviders.lend(
            name,
            userId,
            onReleaseFailed = { Log.event(ServerEvent.ProviderReleaseFailed(manager, userId, it.cause ?: it)) },
        ) { provider ->
            provider?.let {
                IContentProviderCompat.call(
                    it,
                    null,
                    name,
                    ServerConstants.METHOD_STOPPED_ELSEWHERE,
                    null,
                    news,
                )
            }
        }
    }

    /** One hand-over, written as one record. */
    fun toApp(packageName: String, userId: Int, to: Recipient, trigger: BinderTrigger, attempt: Int): Handover {
        if (isLeaving) return NOT_TAKEN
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
        var failure: Throwable? = null
        val result: Handover =
            try {
                PlatformProviders.lend(
                    name,
                    userId,
                    onReleaseFailed = {
                        Log.event(ServerEvent.ProviderReleaseFailed(packageName, userId, it.cause ?: it))
                    },
                ) { provider ->
                    when {
                        provider == null -> NO_PROVIDER
                        !provider.asBinder().pingBinder() -> PROVIDER_DEAD
                        // Again, as an app may take long to start.
                        isLeaving -> NOT_TAKEN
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
                }
            } catch (
                // Whatever the app's provider throws, the hand-over failed and says why.
                @Suppress("TooGenericExceptionCaught") tr: Throwable) {
                failure = tr
                FAILED
            }

        val record = ServerBinder.of(packageName, userId, to, trigger, attempt, result)
        Log.event(failure?.let(record::withError) ?: record)
        return result
    }

    private companion object {
        const val MANAGER_RESTART_WAIT_MS = 1000L

        /** Well within what the manager that asked gives a server to go. */
        const val STOP_NEWS_MS_MAX = 3000L

        const val APP_RESTART_WAIT_MS = 1000L

        /** Longer than the platform waits for an app's provider to start (20 s), twice. */
        const val APP_WAIT_SECONDS_MAX = 45L

        const val POWER_SAVE_WHITELIST_MS = 30 * 1000L

        /** PowerExemptionManager#REASON_SHELL. */
        const val REASON_SHELL = 316
    }
}
