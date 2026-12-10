package moe.shizuku.manager.manage

import android.content.ComponentName
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.util.concurrent.atomic.AtomicReference
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.HidingEvent
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.PackageName
import moe.shizuku.manager.manage.HidingWatchCore.Hook
import rikka.shizuku.UserServices
import rikka.shizuku.protocol.UserServiceId
import rikka.shizuku.protocol.UserServiceOptions

/**
 * Manager-side client for [HidingActivityWatcherService].
 *
 * When a listed package's activity is about to start, [onListedActivityStarting] runs synchronously inside
 * `ActivityTaskManagerService.activityStarting` — hiding the signal(s) via WRITE_SECURE_SETTINGS before the app
 * executes `onCreate`, then waking [HidingWatchService].
 */
object HidingActivityWatcher {

    private const val SERVICE_TAG = "shizuku-next-hiding-watcher"
    private const val PROCESS_SUFFIX = "hiding_watcher"

    private val lock = Any()
    private var service: IHidingActivityWatcher? = null
    private var binder: IBinder? = null
    private var deathRecipient: IBinder.DeathRecipient? = null
    private var binding = false

    /** A second look after a leave, in case the foreground read still names the app when the event lands. */
    private const val LEAVE_RECHECK_MS = 400L

    /** The listed apps' uids, kept with the set they were read for. */
    private data class ListedUids(val packages: Set<String>, val uids: Set<Int>)

    private val hook = AtomicReference(Hook.NONE)
    private val wantedPackages = AtomicReference<Set<String>>(emptySet())
    private val wantedUids = AtomicReference(ListedUids(emptySet(), emptySet()))
    private val wakeHandler = AtomicReference<(() -> Unit)?>(null)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val args by lazy {
        UserServiceOptions(
            id =
                UserServiceId(
                    ComponentName(
                        ShizukuApplication.appContext.packageName,
                        HidingActivityWatcherService::class.java.name,
                    ),
                    SERVICE_TAG,
                ),
            processNameSuffix = PROCESS_SUFFIX,
            versionCode = BuildConfig.VERSION_CODE,
            debuggable = BuildConfig.DEBUG,
            lifetime = WhileBound,
        )
    }

    private val callback =
        object : IHidingActivityCallback.Stub() {
            override fun onListedActivityStarting(packageName: String?) {
                val pkg = packageName ?: return
                if (!HidingWatchCore.shouldFastHide(pkg, wantedPackages.get(), HidingLists.isPaused())) {
                    return
                }
                if (HidingOpening.hideAllFor(pkg)) {
                    Log.event(HidingEvent(PRE_LAUNCH_HIDDEN, app = PackageName(pkg)))
                }
                wakeHandler.get()?.invoke()
            }

            override fun onForegroundActivitiesChanged(uid: Int) {
                if (uid !in wantedUids.get().uids) return
                val wake = wakeHandler.get() ?: return
                wake()
                mainHandler.postDelayed({ wake() }, LEAVE_RECHECK_MS)
            }
        }

    private val connection =
        object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, newBinder: IBinder) {
                val connected = IHidingActivityWatcher.Stub.asInterface(newBinder)
                val recipient = IBinder.DeathRecipient { drop(newBinder) }
                if (runCatching { newBinder.linkToDeath(recipient, 0) }.isFailure) {
                    synchronized(lock) { binding = false }
                    return
                }
                val pkgs = wantedPackages.get()
                val started =
                    if (pkgs.isNotEmpty()) {
                        runCatching { connected.start(pkgs.toTypedArray(), callback) }.getOrDefault(false)
                    } else {
                        false
                    }
                synchronized(lock) {
                    service = connected
                    binder = newBinder
                    deathRecipient = recipient
                    binding = false
                }
                hook.set(hookAfterStart(started, connected))
                if (started) {
                    Log.event(HidingEvent(PRE_LAUNCH_ATTACHED, count = pkgs.size))
                }
                wakeHandler.get()?.invoke()
            }

            override fun onServiceDisconnected(name: ComponentName) {
                drop(null)
            }
        }

    fun hook(): Hook = hook.get()

    fun sync(packages: Set<String>, onWake: () -> Unit) {
        wantedPackages.set(packages)
        wakeHandler.set(onWake)
        if (wantedUids.get().packages != packages) wantedUids.set(ListedUids(packages, uidsOf(packages)))

        val current = synchronized(lock) { service }
        when {
            packages.isEmpty() -> detach()
            current != null && binder?.isBinderAlive == true -> hook.set(update(current, packages))
            Hiding.shellAvailable() -> bind()
        }
    }

    internal fun hookAfterStart(started: Boolean, watcher: IHidingActivityWatcher): Hook =
        when {
            !started -> NONE
            runCatching { watcher.reportsLeaving() }.getOrDefault(false) -> STARTS_AND_LEAVES
            else -> STARTS
        }

    private fun uidsOf(packages: Set<String>): Set<Int> {
        val pm = ShizukuApplication.appContext.packageManager
        return packages.mapNotNullTo(mutableSetOf()) { runCatching { pm.getPackageUid(it, 0) }.getOrNull() }
    }

    private fun update(current: IHidingActivityWatcher, packages: Set<String>): Hook =
        runCatching {
                val now = hook.get()
                if (now != NONE) {
                    current.updatePackages(packages.toTypedArray())
                    now
                } else {
                    hookAfterStart(current.start(packages.toTypedArray(), callback), current)
                }
            }
            .getOrDefault(Hook.NONE)

    private fun bind() {
        val claimed = synchronized(lock) { (!binding).also { binding = true } }
        if (!claimed) return

        runCatching { UserServices.bind(args, connection) }
            .onFailure {
                synchronized(lock) { binding = false }
                Log.event(HidingEvent(PRE_LAUNCH_BIND_FAILED, error = ErrorClass.of(it)))
            }
    }

    fun detach() {
        val current: IHidingActivityWatcher?
        val oldBinder: IBinder?
        val oldRecipient: IBinder.DeathRecipient?
        synchronized(lock) {
            current = service
            oldBinder = binder
            oldRecipient = deathRecipient
            service = null
            binder = null
            deathRecipient = null
            binding = false
        }
        hook.set(Hook.NONE)
        if (oldBinder != null && oldRecipient != null) {
            val _ = runCatching { oldBinder.unlinkToDeath(oldRecipient, 0) }
        }
        if (current != null) {
            val _ = runCatching { current.stop() }
            val _ = runCatching { UserServices.remove(args.id) }
        }
    }

    internal fun drop(deadBinder: IBinder?) {
        synchronized(lock) {
            if (deadBinder != null && binder !== deadBinder) return
            service = null
            binder = null
            deathRecipient = null
            binding = false
        }
        hook.set(Hook.NONE)
        wakeHandler.get()?.invoke()
    }
}
