package moe.shizuku.manager.manage

import android.content.ComponentName
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.HidingEvent
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.PackageName
import moe.shizuku.manager.manage.HidingWatchCore.Hook
import moe.shizuku.manager.users.InstalledPackages
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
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

    /** The listed copies' uids, kept with the set they were read for. */
    private data class ListedUids(val apps: Set<UserPackage>, val uids: Set<Int>)

    private val hook = AtomicReference(Hook.NONE)
    private val wantedApps = AtomicReference<Set<UserPackage>>(emptySet())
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
                val app =
                    HidingWatchCore.fastHideFor(packageName, wantedApps.get(), HidingLists.isPaused(), UserId.self())
                        ?: return
                hideWithinTheHook(app)
            }

            override fun onForegroundActivitiesChanged(uid: Int) {
                if (uid !in wantedUids.get().uids) return
                val wake = wakeHandler.get() ?: return
                wake()
                mainHandler.postDelayed({ wake() }, LEAVE_RECHECK_MS)
            }
        }

    /**
     * The platform waits for the hook's answer with its window lock held, which the shell commands of a hide, or of a
     * pass that the hide waits for, may need themselves. So the wait is short; the hide goes on after it.
     */
    internal fun hideWithinTheHook(app: UserPackage) {
        val hide = hides.submit {
            try {
                if (HidingOpening.hideAllFor(app)) {
                    Log.event(HidingEvent(PRE_LAUNCH_HIDDEN, app = PackageName(app.packageName)))
                }
            } finally {
                // Not at the end of the wait below: a pass before the hide is done would find nothing to look after.
                wakeHandler.get()?.invoke()
            }
        }
        try {
            val _ = hide.get(HOOK_WAIT_MS_MAX, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            // It is still under way.
        } catch (e: ExecutionException) {
            Log.event(HidingEvent(PASS_FAILED, error = ErrorClass.of(e.cause ?: e)))
        }
    }

    private const val HOOK_WAIT_MS_MAX = 1_000L

    private val hides = Executors.newSingleThreadExecutor { Thread(it, "HideBeforeLaunch").apply { isDaemon = true } }

    private val connection =
        object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, newBinder: IBinder) {
                val connected = IHidingActivityWatcher.Stub.asInterface(newBinder)
                val recipient = IBinder.DeathRecipient { drop(newBinder) }
                if (runCatching { newBinder.linkToDeath(recipient, 0) }.isFailure) {
                    synchronized(lock) { binding = false }
                    return
                }
                val pkgs = packagesOf(wantedApps.get())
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

    fun sync(apps: Set<UserPackage>, onWake: () -> Unit) {
        wantedApps.set(apps)
        wakeHandler.set(onWake)
        if (wantedUids.get().apps != apps) wantedUids.set(ListedUids(apps, uidsOf(apps)))

        val current = synchronized(lock) { service }
        when {
            apps.isEmpty() -> detach()
            current != null && binder?.isBinderAlive == true -> hook.set(update(current, packagesOf(apps)))
            Hiding.shellAvailable() -> bind()
        }
    }

    /** The hook matches activities by package alone; [fastHideFor][HidingWatchCore.fastHideFor] picks the copy. */
    internal fun packagesOf(apps: Set<UserPackage>): Set<String> = apps.mapTo(mutableSetOf()) { it.packageName }

    internal fun hookAfterStart(started: Boolean, watcher: IHidingActivityWatcher): Hook =
        when {
            !started -> NONE
            runCatching { watcher.reportsLeaving() }.getOrDefault(false) -> STARTS_AND_LEAVES
            else -> STARTS
        }

    /** Another user's copy has its own uid, which only the shell can look up. */
    private fun uidsOf(apps: Set<UserPackage>): Set<Int> =
        apps.mapNotNullTo(mutableSetOf()) {
            InstalledPackages.one(ShizukuApplication.appContext, it, 0)?.applicationInfo?.uid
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
