package moe.shizuku.starter

import android.content.IContentProvider
import android.os.IBinder
import android.os.Looper
import kirizuku.log.Log
import kirizuku.log.ServerEvent
import kotlin.system.exitProcess
import moe.shizuku.starter.util.IContentProviderCompat
import rikka.hidden.compat.ActivityManagerApis
import rikka.shizuku.protocol.UserServiceAttach
import rikka.shizuku.protocol.UserServiceHandover
import rikka.shizuku.protocol.deliveredBinder
import rikka.shizuku.server.UserServiceDebug
import rikka.shizuku.server.UserServiceLaunch
import rikka.shizuku.server.UserServiceProcess
import rikka.shizuku.starter.BuildConfig

/**
 * A user service's own process, run by app_process from the manager's APK: makes the app's service and hands it to the
 * manager, then lives until the server does. Its records go to logcat only, as the server's own process writes them
 * before it has a spool.
 */
object ServiceStarter {

    /** How many times to look for the manager's provider before giving up on the start. */
    private const val PROVIDER_ATTEMPTS = 5
    private const val PROVIDER_RETRY_DELAY_MS = 200L

    /** How long to wait after force stopping the manager before asking for its provider again. */
    private const val MANAGER_RESTART_WAIT_MS = 1000L

    /** The user the manager's provider is asked for in. */
    private const val USER_ID = 0

    private const val MANAGER_ARGUMENT = "--manager="

    private const val DEBUG_ARGS =
        "-Xcompiler-option --debuggable -XjdwpProvider:adbconnection -XjdwpOptions:suspend=n,server=y"

    // A death recipient is unlinked once nothing holds the binder, so the binder is held here.
    @Volatile private var shizukuBinder: IBinder? = null

    /**
     * The shell command that starts a user service's process in the background: this class's main, from the manager's
     * APK, with the launch's arguments. Every part that comes from a client is quoted.
     */
    fun commandForUserService(
        appProcess: String,
        managerApkPath: String,
        managerPackageName: String,
        launch: UserServiceLaunch,
    ): String {
        val debug = if (launch.debug == UserServiceDebug.Debuggable) " $DEBUG_ARGS" else ""
        return "(CLASSPATH=${UserServiceLaunch.shellQuote(managerApkPath)} $appProcess$debug /system/bin" +
            " --nice-name=${UserServiceLaunch.shellQuote(launch.processName)}" +
            " moe.shizuku.starter.ServiceStarter" +
            " $MANAGER_ARGUMENT${UserServiceLaunch.shellQuote(managerPackageName)}" +
            " ${launch.shellArguments()})&"
    }

    // app_process starts no main looper, and prepareMainLooper is the only way to make one.
    @Suppress("DEPRECATION")
    @JvmStatic
    fun main(args: Array<String>) {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper()

        val manager =
            args.lastOrNull { it.startsWith(MANAGER_ARGUMENT) }?.removePrefix(MANAGER_ARGUMENT)
                ?: BuildConfig.MANAGER_APPLICATION_ID
        val launch = UserServiceLaunch.parse(args) ?: exitProcess(1)
        val started = UserServiceProcess.start(launch) ?: exitProcess(1)
        if (!sendBinder(manager, started.service, launch, retry = true)) exitProcess(1)

        Looper.loop()
        exitProcess(0)
    }

    /** Hands [service] to the manager's provider, once more after a restart when it [retry]s; one record per try. */
    private fun sendBinder(manager: String, service: IBinder, launch: UserServiceLaunch, retry: Boolean): Boolean {
        val name = "$manager.shizuku"
        val app = launch.packageName
        var provider: IContentProvider? = null
        val outcome =
            try {
                provider = findProvider(name)
                when {
                    provider == null -> ServerEvent.UserServiceNoProvider(app, PROVIDER_ATTEMPTS)
                    !provider.asBinder().pingBinder() -> ServerEvent.UserServiceProviderDead(app)
                    else -> handOver(provider, name, service, launch)
                }
            } catch (
                // Whatever the hand-over throws, the start failed and says why.
                @Suppress("TooGenericExceptionCaught") tr: Throwable) {
                ServerEvent.UserServiceSendFailed(app, tr)
            } finally {
                if (provider != null) release(manager, name)
            }
        Log.event(outcome)

        return when {
            outcome is ServerEvent.UserServiceSent -> true
            outcome is ServerEvent.UserServiceProviderDead && retry -> {
                // For reasons unknown this sometimes happens, and stopping the manager and trying again works.
                ActivityManagerApis.forceStopPackageNoThrow(manager, USER_ID)
                try {
                    Thread.sleep(MANAGER_RESTART_WAIT_MS)
                    sendBinder(manager, service, launch, retry = false)
                } catch (e: InterruptedException) {
                    Log.event(ServerEvent.UserServiceSendFailed(launch.packageName, e))
                    false
                }
            }
            else -> false
        }
    }

    /**
     * The manager's provider, or null when it is not there after [PROVIDER_ATTEMPTS] tries. A null provider usually
     * means the manager has not published it yet rather than that it is gone: the app is started by the same broadcast
     * that starts this process, so the two race. Give it a few tries instead of failing a start that would have worked
     * a moment later (upstream RikkaApps/Shizuku pull 1220).
     */
    private fun findProvider(name: String): IContentProvider? =
        (1..PROVIDER_ATTEMPTS).firstNotNullOfOrNull {
            val provider = ActivityManagerApis.getContentProviderExternal(name, USER_ID, null, name)
            if (provider == null) Thread.sleep(PROVIDER_RETRY_DELAY_MS)
            provider
        }

    /** Hands [service] over to [provider] and keeps the server it sends back, living until the server does. */
    private fun handOver(
        provider: IContentProvider,
        name: String,
        service: IBinder,
        launch: UserServiceLaunch,
    ): ServerEvent {
        val app = launch.packageName
        val extra = UserServiceHandover(service, UserServiceAttach(launch.token)).toBundle()
        val reply = IContentProviderCompat.call(provider, null, name, "sendUserService", null, extra)
        val server = reply?.deliveredBinder()?.takeIf { it.pingBinder() }
        return when {
            reply == null -> ServerEvent.UserServiceNotTaken(app)
            server == null -> ServerEvent.UserServiceNoServer(app)
            else -> {
                shizukuBinder = server
                server.linkToDeath(
                    {
                        Log.event(ServerEvent.UserServiceServerGone(app))
                        exitProcess(0)
                    },
                    0,
                )
                ServerEvent.UserServiceSent(app)
            }
        }
    }

    private fun release(manager: String, name: String) {
        try {
            ActivityManagerApis.removeContentProviderExternal(name, null)
        } catch (
            // The hand-over is decided; only the provider's release failed.
            @Suppress("TooGenericExceptionCaught") tr: Throwable) {
            Log.event(ServerEvent.ProviderReleaseFailed(manager, USER_ID, tr))
        }
    }
}
