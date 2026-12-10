package rikka.shizuku.server

import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.RemoteException
import android.os.ServiceManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kirizuku.log.Log
import kirizuku.log.ServerExit

/**
 * Watches this process from the inside, and ends it when it has stopped being able to work.
 *
 * System service loss is detected via [IBinder.linkToDeath] (zero polling). Main-looper deadlocks are detected by
 * posting an on-demand probe every [PROBE_INTERVAL_MS] and waiting up to [HANG_TIMEOUT_MS] for it to run.
 */
object ServerWatchdog {

    /** How long the main thread may fail to run a posted probe before it is considered deadlocked. */
    private const val HANG_TIMEOUT_MS = 60_000L

    /** Interval between main-looper probes; matches the hang bound to avoid idle wakeup churn. */
    private const val PROBE_INTERVAL_MS = 60_000L

    /** System services this process holds cached proxies to; if any dies, the server must exit. */
    private val REQUIRED_SERVICES = listOf("package", "activity", "user", "appops")

    /** Grace window after startup before probing the main looper. */
    private const val STARTUP_GRACE_MS = 30_000L

    private class Link(val binder: IBinder, val recipient: IBinder.DeathRecipient)

    /** At most one per required service. */
    private val links = ArrayList<Link>(REQUIRED_SERVICES.size)

    @Volatile private var stopped = false
    @Volatile private var handler: Handler? = null
    private var thread: Thread? = null

    @Synchronized
    fun start(mainHandler: Handler) {
        if (thread != null) return

        handler = mainHandler
        stopped = false

        if (!REQUIRED_SERVICES.all(::link)) return

        thread =
            Thread(::watch, "server-watchdog").apply {
                isDaemon = true
                start()
            }
    }

    /** Watches the service [name] for its death; false, having ended the process, when it is already gone. */
    private fun link(name: String): Boolean {
        val binder = ServiceManager.getService(name)?.takeIf { it.isBinderAlive }
        if (binder == null) {
            onServiceGone(name, null)
            return false
        }
        val recipient = IBinder.DeathRecipient { if (!stopped) onServiceGone(name, null) }
        return try {
            binder.linkToDeath(recipient, 0)
            links += Link(binder, recipient)
            true
        } catch (e: RemoteException) {
            onServiceGone(name, e)
            false
        }
    }

    private fun watch() {
        try {
            Thread.sleep(STARTUP_GRACE_MS)
            var watching = true
            while (watching && !stopped) watching = probe()
        } catch (_: InterruptedException) {
            // Stopped.
        }
    }

    /** One probe of the main looper after the interval; false when the watch is over. */
    private fun probe(): Boolean {
        Thread.sleep(PROBE_INTERVAL_MS)
        val current = handler
        if (stopped || current == null) return false
        val pong = CountDownLatch(1)
        val answered = current.post(pong::countDown) && pong.await(HANG_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        if (!answered && !stopped) {
            logHang()
            die()
        }
        return answered
    }

    @Synchronized
    fun stop() {
        stopped = true
        handler = null
        links.forEach {
            try {
                it.binder.unlinkToDeath(it.recipient, 0)
            } catch (
                // Binder already dead or unlinked during shutdown.
                @Suppress("TooGenericExceptionCaught") ignored: RuntimeException) {}
        }
        links.clear()
        thread?.interrupt()
        thread = null
    }

    private fun onServiceGone(name: String, error: Throwable?) {
        Log.ended(ServerExit.serviceGone(name, error))
        die()
    }

    private fun logHang() = Log.ended(ServerExit.hung(Looper.getMainLooper().thread.stackTrace))

    /** So the manager can start a fresh server. */
    private fun die() {
        stopped = true
        Process.killProcess(Process.myPid())
    }
}
