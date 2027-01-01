package rikka.shizuku.server

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.ddm.DdmHandleAppName
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.os.Parcelable
import android.os.Process
import android.os.ServiceManager
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.stream.Collectors
import kirizuku.kish.KishLibrary
import kirizuku.log.AppVersion
import kirizuku.log.BinderTrigger
import kirizuku.log.Environment
import kirizuku.log.Handover
import kirizuku.log.Log
import kirizuku.log.ServerEvent
import kirizuku.log.ServerExit
import kirizuku.log.ServerStart
import kirizuku.log.Spool
import kotlin.system.exitProcess
import moe.shizuku.server.BuildConfig
import rikka.hidden.compat.ActivityManagerApis
import rikka.hidden.compat.PackageManagerApis
import rikka.hidden.compat.UserManagerApis
import rikka.parcelablelist.ParcelableListSlice
import rikka.shizuku.protocol.Grant
import rikka.shizuku.protocol.PermissionFlags
import rikka.shizuku.protocol.Protocol
import rikka.shizuku.server.ServerConstants.PERMISSION
import rikka.shizuku.server.ktx.workerHandler
import rikka.shizuku.server.util.Android17Compat
import rikka.shizuku.server.util.InstalledPackagesCompat
import rikka.shizuku.server.util.UsersCompat

/** The kirizuku side of [ShizukuServer]: who the manager is, where permissions live, the manager's transactions. */
class ShizukuService
private constructor(
    startedManager: StartedManager,
    private val mainHandler: Handler,
    private val power: ServerPower,
    private val saved: SavedPermissions,
    apps: InstalledApps,
    private val servicesWaitMs: Long,
) : ServerHost {

    private val manager = startedManager.packageName
    private val pinnedManagerSigner = startedManager.signer

    /** The permissions this server goes by. */
    private val configManager = saved.own
    private val listing = apps.listing

    /** Handed on once, so start-up lists packages only once. */
    private val installedAtStart = AtomicReference(apps.byUser)

    private val server =
        ShizukuServer(
            this,
            UserServiceRegistry(ShizukuUserServiceManager(manager, ::isManagerGenuineOrExit), mainHandler),
        )
    private val clients = server.clients
    private val handover = BinderHandover(server, manager, ::servesUser, ::isManagerGenuineOrExit, ::isManagerAttached)

    /** Each user's kind, read once: [accessFor] asks on every call an app makes. A user added later is read then. */
    private val userKinds = ConcurrentHashMap<Int, UserKind>()

    private fun kindOf(userId: Int): UserKind =
        userKinds[userId]
            ?: run {
                readUsers().forEach { userKinds[it.id] = it.kind }
                // A user that cannot be read is treated as another person's: not served by default.
                userKinds[userId] ?: UserKind.SECONDARY
            }

    private fun readUsers(): List<DeviceUser> =
        UsersCompat.getUsersNoThrow().orEmpty().map {
            DeviceUser(it.id, it.name.orEmpty(), UserKind.of(it.id, it.userType, it.flags))
        }

    private fun servesUser(userId: Int): Boolean = saved.accessPolicy.serves(kindOf(userId))

    private fun isManagerAttached(userId: Int): Boolean =
        clients.ofUid(userId * PER_USER_UID_RANGE + managerAppId).isNotEmpty()

    /** Re-read whenever the manager may have been reinstalled under a new uid. */
    @Volatile private var managerAppId = Uids.appId(startedManager.info.uid)

    private val managerRecheckedAt = ConcurrentHashMap<Int, Long>()

    private val apkWatch =
        ManagerApkWatch(
            manager,
            startedManager.info.sourceDir,
            mainHandler,
            power,
            object : ManagerApkWatch.Host {
                override fun savePermissions() = saved.flush()

                override fun onInstalled(manager: ApplicationInfo): Boolean = onManagerInstalled(manager)

                override fun onKept() = UsersCompat.getUserIdsNoThrow().forEach { handover.toManager(it, START) }
            },
        )

    private val expiryRunner = Runnable { sweepExpiredLeases() }

    /** Hands the binder to apps, one pass at a time. */
    private val clientPasses = Executors.newSingleThreadExecutor { task ->
        Thread(task, "BinderToClients").apply { isDaemon = true }
    }

    private fun nowElapsed(): ElapsedMs = ElapsedMs(SystemClock.elapsedRealtime())

    private fun nowWall(): WallMs = WallMs(System.currentTimeMillis())

    /** Fail-closed inline check on every RPC; disables the client immediately and schedules async teardown. */
    private fun expireLeaseIfDue(uid: Int): Boolean {
        val lease = configManager.timedLease(uid) ?: return false
        if (checkLease(lease, nowElapsed(), nowWall(), configManager.bootId) == LeaseCheck.ACTIVE) return false
        clients.ofUid(uid).forEach { clients.setAllowed(it.id, false) }
        val _ = workerHandler.post(expiryRunner)
        return true
    }

    private fun sweepExpiredLeases() {
        val nowElapsed = nowElapsed()
        val nowWall = nowWall()
        val expired = expiredLeaseUids(configManager.activeLeases(), nowElapsed, nowWall, configManager.bootId)
        for (uid in expired) {
            if (!configManager.removeExpiredTimedGrant(uid, nowElapsed, nowWall)) continue
            val userId = Uids.userId(uid)
            clients.ofUid(uid).forEach { client ->
                clients.setAllowed(client.id, false)
                ActivityManagerApis.forceStopPackageNoThrow(client.packageName, userId)
            }
            server.stopWorkOf { it == uid }
        }
        scheduleNextExpiry()
    }

    /** The delay below stands still while the phone sleeps, so what ended meanwhile is found when it is used again. */
    private fun sweepIfDue() {
        val leases = configManager.activeLeases()
        if (leases.isEmpty()) return
        if (expiredLeaseUids(leases, nowElapsed(), nowWall(), configManager.bootId).isEmpty()) return
        val _ = workerHandler.post(expiryRunner)
    }

    private fun scheduleNextExpiry() {
        workerHandler.removeCallbacks(expiryRunner)
        val delay = nextWakeupDelayMs(configManager.activeLeases().values, nowElapsed()) ?: return
        val _ = workerHandler.postDelayed(expiryRunner, delay)
    }

    private fun setTemporaryGrant(uid: Int, durationMs: Long, pid: Int, requestCode: Int): Boolean {
        val duration = LeaseDurationMs.of(durationMs)
        val bootId = configManager.bootId
        if (duration == null || bootId == null) return false
        val lease = issueLease(nowElapsed(), nowWall(), bootId, duration)
        val packages = packagesRequestingPermission(uid)
        val userId = Uids.userId(uid)
        // Timed grants never hold the OS runtime permission: revocation must not rely on PackageManager. Time as root
        // leaves the permission alone, which stands for ADB.
        if (power.level == PowerLevel.ADB) {
            packages.forEach {
                val _ = Android17Compat.revokeRuntimePermission(it, PERMISSION, userId)
            }
        }
        // The wire's pid is 0 or less when no prompt waits for this grant.
        val prompted = if (pid > 0) clients.find(uid, pid) else null
        val recordedPackages = (packages + listOfNotNull(prompted?.packageName)).distinct()
        val signer = resolveUidSigner(uid, recordedPackages)
        val stored = signer != null && configManager.setTimedGrant(uid, recordedPackages, lease, signer)
        if (stored) {
            scheduleNextExpiry()
            clients.ofUid(uid).forEach { clients.setAllowed(it.id, true) }
            prompted?.dispatchPermissionResult(requestCode, Allowed)
        }
        return stored
    }

    private fun serve(managerApp: ApplicationInfo) {
        LastStop.clear()
        apkWatch.watch(managerApp.sourceDir)
        scheduleNextExpiry()

        BinderSender.register(handover, ::sweepIfDue)
        ShutdownWatch.start(ManagerApp.starter(managerApp))

        // Before the hand-over: a hung looper is invisible to the manager's watchdog unless it becomes a binder death.
        ServerWatchdog.start(mainHandler)

        // The manager first: it is waiting on the start screen, and the clients' pass is the slow one.
        val _ = mainHandler.post {
            UsersCompat.getUserIdsNoThrow().forEach { handover.toManager(it, START) }
            clientPasses.execute(::startWithClients)
        }
    }

    private fun startWithClients() {
        // Asked for before the pass, which takes as long as the slowest app; it waits for its turn behind it.
        scheduleBinderSweepAfterUnlock()
        val handed = sendBinderToClients()
        val taken = handed.count { it == TAKEN }
        val _ = Log.started(ServerStart.Running(manager, servicesWaitMs, listing, taken, handed.size - taken))
    }

    /**
     * Before the unlock Android starts only direct-boot aware apps, and [BinderSender] will not resend to a uid it has
     * seen, so apps already running at the unlock get the binder again here. Polled: no context, so no unlock
     * broadcast.
     */
    private fun scheduleBinderSweepAfterUnlock() {
        // Asked of the listing, not of now: the unlock may have come during the passes above.
        if (!listing.whileLocked) return
        Log.event(ServerEvent.UnlockWait)
        val giveUpAt = SystemClock.uptimeMillis() + UNLOCK_SWEEP_GIVE_UP_MS
        val _ = mainHandler.postDelayed({ sweepAfterUnlock(giveUpAt) }, UNLOCK_SWEEP_INTERVAL_MS)
    }

    private fun sweepAfterUnlock(giveUpAt: Long) {
        if (UsersCompat.isUserUnlocked(0) == false) {
            if (SystemClock.uptimeMillis() < giveUpAt) {
                val _ = mainHandler.postDelayed({ sweepAfterUnlock(giveUpAt) }, UNLOCK_SWEEP_INTERVAL_MS)
            } else {
                Log.event(ServerEvent.UnlockWaitGaveUp)
            }
            return
        }
        clientPasses.execute {
            UsersCompat.getUserIdsNoThrow().forEach {
                val _ = sendBinderToClients(it, null, UNLOCKED)
            }
        }
    }

    internal fun onManagerInstalled(installed: ApplicationInfo): Boolean {
        val isGenuine = isManagerGenuineOrExit()
        if (isGenuine) {
            val _ = updateManagerAppId(installed)
        }
        return isGenuine
    }

    private fun updateManagerAppId(ai: ApplicationInfo): Boolean {
        val appId = Uids.appId(ai.uid)
        if (appId == managerAppId) return false
        Log.event(ServerEvent.ManagerReinstalled(ai.uid))
        managerAppId = appId
        managerRecheckedAt.clear()
        return true
    }

    /**
     * A mismatch is rechecked (rate-limited: every client call passes here) in case the APK watch missed a reinstall.
     */
    private fun isManagerAppId(callingUid: Int): Boolean {
        val appId = Uids.appId(callingUid)
        if (appId != managerAppId && mayRecheck(appId)) recheckManager()
        return appId == managerAppId
    }

    /** At most once per [MANAGER_RECHECK_INTERVAL_MS] for each app id; noted as rechecked when it may. */
    private fun mayRecheck(appId: Int): Boolean {
        val now = SystemClock.uptimeMillis()
        val recheckedAt = managerRecheckedAt[appId]
        if (recheckedAt != null && now - recheckedAt < MANAGER_RECHECK_INTERVAL_MS) return false
        managerRecheckedAt[appId] = now
        return true
    }

    /**
     * False when it cannot be told now: another app in the manager's place ends the server, one failed read does not.
     */
    private fun isManagerGenuineOrExit(): Boolean =
        when (checkSavedGrant(pinnedManagerSigner, resolvePackageSigner(manager, 0))) {
            SavedGrant.Holds -> true
            SavedGrant.Unknown -> false
            is SavedGrant.Adopt,
            SavedGrant.TakenBack,
            SavedGrant.Void -> exitManagerSignerMismatch()
        }

    private fun exitManagerSignerMismatch(): Nothing {
        saved.flush()
        Log.ended(ServerExit.managerUninstalled())
        ServerWatchdog.stop()
        exitProcess(0)
    }

    private fun recheckManager() {
        val ai = ManagerApp.applicationInfo(manager) ?: return
        if (isManagerGenuineOrExit() && updateManagerAppId(ai)) apkWatch.watch(ai.sourceDir)
    }

    override val managerPackageName: String
        get() = manager

    override fun isManager(uid: Int): Boolean = isManagerAppId(uid)

    override fun hasRuntimePermission(uid: Int, pid: Int): Boolean =
        try {
            // Android's permission stands for ADB: an app that has it was never asked about root.
            power.level == PowerLevel.ADB &&
                ActivityManagerApis.checkPermission(PERMISSION, pid, uid) == PackageManager.PERMISSION_GRANTED
        } catch (
            // Any failure of the platform call reads as not granted, with a record.
            @Suppress("TooGenericExceptionCaught") tr: Throwable) {
            Log.event(ServerEvent.PermissionCheckFailed(uid, tr))
            false
        }

    override fun storedGrant(uid: Int): Grant? {
        if (expireLeaseIfDue(uid)) return null
        val entry = configManager.find(uid) ?: return null
        val pinned =
            when (val decision = entry.decision) {
                Decision.Undecided -> return null
                Decision.Denied -> return Denied
                is Decision.Allowed -> decision.signer
                is Decision.Timed -> decision.signer
            }
        // Always intersect with live packages for this UID so recycled UIDs cannot inherit an old package's signer.
        val livePackages = PackageManagerApis.getPackagesForUidNoThrow(uid)
        val matchingPackages =
            if (entry.packages.isEmpty()) livePackages else livePackages.filter { it in entry.packages }
        return when (
            val held =
                checkAppGrant(pinned, resolveUidSigner(uid, matchingPackages)) { configManager.isPlatformGranted(uid) }
        ) {
            SavedGrant.Holds -> Allowed
            is SavedGrant.Adopt -> {
                configManager.pinSigner(uid, held.signer)
                Allowed
            }
            SavedGrant.Unknown -> null
            SavedGrant.TakenBack -> {
                configManager.update(uid, emptyList(), PermissionFlags.MASK_PERMISSION, 0)
                null
            }
            SavedGrant.Void -> {
                updateFlagsForUid(uid, PermissionFlags.MASK_PERMISSION, PermissionFlags.DENIED)
                null
            }
        }
    }

    override fun accessFor(uid: Int): Access {
        val _ = expireLeaseIfDue(uid)
        return when {
            saved.accessPolicy.paused -> Access.Paused
            !servesUser(Uids.userId(uid)) -> Access.UserBlocked
            else -> Access.Open
        }
    }

    private fun accessState(): AccessState {
        val users = readUsers()
        users.forEach { userKinds[it.id] = it.kind }
        return AccessState(saved.accessPolicy, users, SERVER_API_VERSION, power)
    }

    private fun changeAccess(policy: AccessPolicy) {
        val before = saved.accessPolicy
        if (policy == before) return
        saved.setAccessPolicy(policy)
        val event =
            if (policy.paused == before.paused) ServerEvent.UserAccessChanged
            else if (policy.paused) ServerEvent.AccessPaused else ServerEvent.AccessResumed
        Log.event(event)
        server.onAccessChanged()
        sendBinderToNewlyServed(policy.served - before.served)
    }

    /** Hand-overs skip unserved users, so their apps already running would otherwise wait for their next start. */
    private fun sendBinderToNewlyServed(kinds: Set<UserKind>) {
        if (kinds.isEmpty()) return
        clientPasses.execute {
            // Refreshes the kinds servesUser reads, so a stale cached kind cannot skip a user this pass picked.
            readUsers()
                .onEach { userKinds[it.id] = it.kind }
                .filter { it.kind in kinds }
                .forEach {
                    val _ = sendBinderToClients(it.id, null, SERVED)
                }
        }
    }

    override fun exit() {
        saved.flush()
        Log.ended(ServerExit.managerAsked())
        ServerWatchdog.stop()
        exitProcess(0)
    }

    override fun onAttached(client: Client) {
        if (client.packageName != manager || !isManagerGenuineOrExit()) return
        val userId = Uids.userId(client.id.uid)
        managerAttachPermissions(Build.VERSION.SDK_INT).forEach { permission ->
            val _ = Android17Compat.grantRuntimePermission(manager, permission, userId)
        }
    }

    override fun showPermissionConfirmation(client: Client, requestCode: Int) {
        val callingUid = client.id.uid
        val callingPid = client.id.pid
        val userId = Uids.userId(callingUid)
        val ai = Android17Compat.getApplicationInfo(client.packageName, 0, userId) ?: return

        val pi = Android17Compat.getPackageInfo(manager, 0, userId)
        val isWorkProfileUser = UserManagerApis.getUserInfo(userId).userType == "android.os.usertype.profile.MANAGED"
        if (pi == null && !isWorkProfileUser) {
            Log.event(ServerEvent.PermissionPromptNoManager(callingUid, userId))
            client.dispatchPermissionResult(requestCode, Denied)
            return
        }

        // A hidden copy renames both the package and the action.
        val intent =
            Intent(ServerConstants.requestPermissionAction(manager))
                .setPackage(manager)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
                .putExtra("uid", callingUid)
                .putExtra("pid", callingPid)
                .putExtra("requestCode", requestCode)
                .putExtra("applicationInfo", ai)
        ActivityManagerApis.startActivityNoThrow(intent, null, if (isWorkProfileUser) 0 else userId)
    }

    override fun onPermanentDecision(uid: Int, packages: List<String>, grant: Grant): Boolean {
        // The app may have died while the question was open, which leaves no client to name its packages.
        val named = (packages + packagesRequestingPermission(uid)).distinct()
        val signer = if (grant == Allowed) resolveUidSigner(uid, named) ?: return false else null
        val app = DecidedApp(uid, named, signer)
        saved.decide(power.level, app, PermissionFlags.MASK_PERMISSION, PermissionFlags.flagsOf(grant))
        scheduleNextExpiry()
        if (grant != Allowed) return true
        val userId = Uids.userId(uid)
        packagesRequestingPermission(uid).forEach {
            val _ = Android17Compat.grantRuntimePermission(it, PERMISSION, userId)
        }
        return true
    }

    override fun getFlagsForUid(uid: Int, mask: Int): Int {
        if (expireLeaseIfDue(uid)) return 0
        val entry = configManager.find(uid)
        return when {
            entry != null -> entry.flags and mask
            (mask and PermissionFlags.MASK_PERMISSION) != 0 &&
                packagesRequestingPermission(uid).isNotEmpty() &&
                configManager.isPlatformGranted(uid) == true -> PermissionFlags.ALLOWED
            else -> 0
        }
    }

    override fun updateFlagsForUid(uid: Int, mask: Int, value: Int) = updateFlags(power.level, uid, mask, value)

    private fun updateFlags(level: PowerLevel, uid: Int, mask: Int, value: Int) {
        if ((mask and PermissionFlags.MASK_PERMISSION) == 0) {
            saved.decide(level, DecidedApp(uid, emptyList(), signer = null), mask, value)
            return
        }
        val allowed = PermissionFlags.grantOf(value) == Allowed
        val packages = packagesRequestingPermission(uid)
        val signer = if (allowed) resolveUidSigner(uid, packages) ?: return else null

        // First, so that an app that attaches meanwhile reads the answer it would otherwise not be told.
        val changed = saved.decide(level, DecidedApp(uid, packages, signer), mask, value)
        val endsWork = !allowed && endsWork(level, power.level)
        if (power.level in changed || endsWork) {
            val userId = Uids.userId(uid)
            clients.ofUid(uid).forEach { client ->
                clients.setAllowed(client.id, allowed)
                if (!allowed) ActivityManagerApis.forceStopPackageNoThrow(client.packageName, userId)
            }
        }
        if (PowerLevel.ADB in changed) updatePlatformGrant(uid, packages, allowed)
        // Not only the work of clients: a daemon outlives the app that started it. Last, when no more can start.
        if (endsWork) server.stopWorkOf { it == uid }
        scheduleNextExpiry()
    }

    private fun updatePlatformGrant(uid: Int, packages: List<String>, allowed: Boolean) {
        val userId = Uids.userId(uid)
        // The app list and start-up clean-up read the record's packages; an empty one hides granted apps.
        packages.forEach {
            val _ =
                if (allowed) Android17Compat.grantRuntimePermission(it, PERMISSION, userId)
                else Android17Compat.revokeRuntimePermission(it, PERMISSION, userId)
        }
        // A permission that Android did not take back would let the app in again, and be read as a grant.
        if (!allowed && isApiGranted(uid) == true) {
            saved.adb.update(uid, packages, PermissionFlags.MASK_PERMISSION, PermissionFlags.DENIED, null)
        }
    }

    private fun getApplications(userId: Int): ParcelableListSlice<PackageInfo> {
        val users =
            if (userId == ALL_USERS) UsersCompat.getUserIdsNoThrow().filter(::servesUser)
            else listOf(userId).filter(::servesUser)
        val flags = (PackageManager.GET_META_DATA or PackageManager.GET_PERMISSIONS).toLong()
        return ParcelableListSlice(
            users
                .flatMap { InstalledPackagesCompat.getInstalledPackagesNoThrow(flags, it) }
                .filter(::isListedApplication)
        )
    }

    /** Records are keyed by uid, so one that does not name [pi] says nothing about it; then being a client decides. */
    private fun isListedApplication(pi: PackageInfo): Boolean {
        val app = pi.applicationInfo
        if (pi.packageName == manager || app == null) return false

        val recorded = saved.names(app.uid, pi.packageName)

        val client = app.metaData?.getBoolean("moe.shizuku.client.V3_SUPPORT", false) == true && requestsPermission(pi)

        return recorded || client
    }

    private fun getClientProcesses(uids: IntArray): ParcelableListSlice<Bundle> =
        ParcelableListSlice(
            uids
                .flatMap { clients.ofUid(it) }
                .map { client ->
                    Bundle().apply {
                        putInt(ServerConstants.KEY_CLIENT_PROCESS_UID, client.id.uid)
                        putInt(ServerConstants.KEY_CLIENT_PROCESS_PID, client.id.pid)
                        putString(ServerConstants.KEY_CLIENT_PROCESS_PACKAGE, client.packageName)
                        putBoolean(ServerConstants.KEY_CLIENT_PROCESS_ALLOWED, client.allowed)
                    }
                }
        )

    private fun readUids(data: Parcel): IntArray {
        val count = data.readInt()
        require(count in 0..MAX_CLIENT_PROCESS_UIDS) { "uid count $count is out of range" }
        return IntArray(count).also(data::readIntArray)
    }

    private fun stopClientProcess(uid: Int, pid: Int): Boolean {
        if (clients.find(uid, pid) == null || pid == Process.myPid()) return false
        return try {
            // Not Process.killProcess, which keeps a refusal to itself: the shell may not end another app's process.
            Os.kill(pid, OsConstants.SIGKILL)
            true
        } catch (
            // Any failure of the kill: the process was not stopped, with a record.
            @Suppress("TooGenericExceptionCaught") tr: Throwable) {
            Log.event(ServerEvent.ClientStopFailed(uid, tr))
            false
        }
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean =
        when (code) {
            ServerConstants.BINDER_TRANSACTION_GET_APPLICATIONS -> {
                data.enforceInterface(Protocol.DESCRIPTOR)
                val userId = data.readInt()
                writeList(reply, if (isManagerAppId(Binder.getCallingUid())) getApplications(userId) else null)
                true
            }
            ServerConstants.BINDER_TRANSACTION_GET_CLIENT_PROCESSES -> {
                data.enforceInterface(Protocol.DESCRIPTOR)
                // The count sizes an allocation and comes from the caller, so only the manager's is read.
                val processes = if (isManagerAppId(Binder.getCallingUid())) getClientProcesses(readUids(data)) else null
                writeList(reply, processes)
                true
            }
            ServerConstants.BINDER_TRANSACTION_STOP_CLIENT_PROCESS -> {
                data.enforceInterface(Protocol.DESCRIPTOR)
                val uid = data.readInt()
                val pid = data.readInt()
                val stopped = isManagerAppId(Binder.getCallingUid()) && stopClientProcess(uid, pid)
                checkNotNull(reply) { "a reply is expected" }
                    .run {
                        writeNoException()
                        writeInt(if (stopped) 1 else 0)
                    }
                true
            }
            ServerConstants.BINDER_TRANSACTION_SET_TEMPORARY_GRANT -> onSetTemporaryGrant(data, reply)
            ServerConstants.BINDER_TRANSACTION_GET_TEMPORARY_GRANTS -> onGetTemporaryGrants(data, reply)
            ServerConstants.BINDER_TRANSACTION_CREATE_LIGHT_LAYER -> onCreateLightLayer(data, reply)
            ServerConstants.BINDER_TRANSACTION_EXIT_AND_END -> onExitAndEnd(data)
            ServerConstants.BINDER_TRANSACTION_GET_LEVEL_GRANTS -> onGetLevelGrants(data, reply)
            ServerConstants.BINDER_TRANSACTION_SET_LEVEL_GRANT -> onSetLevelGrant(data, reply)
            ServerConstants.BINDER_TRANSACTION_SECURE_CAPTURE -> onSecureCapture(data, reply)
            else -> onAccessTransact(code, data, reply)
        }

    /** The manager's alone; anyone else's call fails. */
    private fun onSetTemporaryGrant(data: Parcel, reply: Parcel?): Boolean {
        data.enforceInterface(Protocol.DESCRIPTOR)
        if (!isManagerAppId(Binder.getCallingUid())) return false
        val out = checkNotNull(reply) { "a reply is expected" }
        val uid = data.readInt()
        val durationMs = data.readLong()
        val pid = data.readInt()
        val requestCode = data.readInt()
        val granted = setTemporaryGrant(uid, durationMs, pid, requestCode)
        out.writeNoException()
        out.writeInt(if (granted) 1 else 0)
        return true
    }

    /** The manager's alone; anyone else's call fails. */
    private fun onGetTemporaryGrants(data: Parcel, reply: Parcel?): Boolean {
        data.enforceInterface(Protocol.DESCRIPTOR)
        if (!isManagerAppId(Binder.getCallingUid())) return false
        val out = checkNotNull(reply) { "a reply is expected" }
        val (uids, expiries) = configManager.activeTimedExpiries(nowElapsed(), nowWall()).toList().unzip()
        out.writeNoException()
        out.writeIntArray(uids.toIntArray())
        out.writeLongArray(expiries.toLongArray())
        return true
    }

    /** The manager's alone; anyone else's call fails. */
    private fun onGetLevelGrants(data: Parcel, reply: Parcel?): Boolean {
        data.enforceInterface(Protocol.DESCRIPTOR)
        if (!isManagerAppId(Binder.getCallingUid())) return false
        val out = checkNotNull(reply) { "a reply is expected" }
        val level = requireNotNull(PowerLevel.fromWire(data.readString())) { "no such level" }
        val decided = saved.at(level)?.decided()?.toList()?.unzip()
        out.writeNoException()
        out.writeIntArray(decided?.first?.toIntArray())
        out.writeIntArray(decided?.second?.map(PermissionFlags::flagsOf)?.toIntArray())
        return true
    }

    /** The manager's alone; anyone else's call fails. */
    private fun onSetLevelGrant(data: Parcel, reply: Parcel?): Boolean {
        data.enforceInterface(Protocol.DESCRIPTOR)
        if (!isManagerAppId(Binder.getCallingUid())) return false
        val out = checkNotNull(reply) { "a reply is expected" }
        val level = requireNotNull(PowerLevel.fromWire(data.readString())) { "no such level" }
        val uid = data.readInt()
        val flags = data.readInt()
        val held = saved.at(level)
        if (held != null) {
            updateFlags(level, uid, PermissionFlags.MASK_PERMISSION, flags)
            // Both levels: root stands at the next start only with what ADB's file says.
            saved.flush()
        }
        out.writeNoException()
        // An app that is gone, or that has no signer to tie the grant to, was not allowed. What is not in the file yet
        // would be as it was after the next start.
        val isAllowed = held?.find(uid)?.grantForGood == Allowed
        val isKept = held != null && saved.isSaved && isAllowed == (PermissionFlags.grantOf(flags) == Allowed)
        out.writeInt(if (isKept) 1 else 0)
        return true
    }

    /** The manager's alone; anyone else's call fails. */
    private fun onExitAndEnd(data: Parcel): Boolean {
        data.enforceInterface(Protocol.DESCRIPTOR)
        val caller = Binder.getCallingUid()
        if (!isManagerAppId(caller)) return false
        val endsManager = data.readInt() == 1
        val switches =
            listOf("adb_enabled", "adb_wifi_enabled").filter {
                data.readInt() == 1
            }
        val _ = Binder.clearCallingIdentity()
        handover.leave()
        if (endsManager) ActivityManagerApis.forceStopPackageNoThrow(manager, Uids.userId(caller))
        // Before the switches, as adbd may take this process with it.
        saved.flush()
        val stoppedBy = Uids.userId(caller)
        // First, as whoever is told takes this one for seen.
        LastStop(readKernelBootId(), ElapsedMs(SystemClock.elapsedRealtime()), stoppedBy, endsManager).leave()
        handover.tellOthersOfStop(stoppedBy, isUntilStart = endsManager, UsersCompat.getUserIdsNoThrow())
        switches.forEach { turnOff(it) }
        exit()
        return true
    }

    private fun turnOff(globalSetting: String) {
        val _ = runCatching {
            ProcessBuilder("settings", "put", "global", globalSetting, "0")
                .start()
                .waitFor(SETTING_WRITE_MS_MAX, TimeUnit.MILLISECONDS)
        }
    }

    /** The manager's alone; anyone else's call fails. */
    private fun onCreateLightLayer(data: Parcel, reply: Parcel?): Boolean {
        data.enforceInterface(Protocol.DESCRIPTOR)
        if (!isManagerAppId(Binder.getCallingUid())) return false
        val out = checkNotNull(reply) { "a reply is expected" }
        val layer = LightLayer.create(widthPx = data.readInt(), heightPx = data.readInt(), order = data.readInt())
        out.writeNoException()
        layer.writeTo(out)
        return true
    }

    /** The manager's alone; anyone else's call fails. */
    private fun onSecureCapture(data: Parcel, reply: Parcel?): Boolean {
        data.enforceInterface(Protocol.DESCRIPTOR)
        if (!isManagerAppId(Binder.getCallingUid())) return false
        val out = checkNotNull(reply) { "a reply is expected" }
        check(power.level == PowerLevel.ROOT) { "the server does not run as root" }
        // Android looks at who asks it, which would be the manager.
        val _ = Binder.clearCallingIdentity()
        val capture =
            try {
                SecureCapture.take()
            } catch (e: ReflectiveOperationException) {
                throw IllegalStateException("this Android gives no such picture: ${e.cause ?: e}", e)
            }
        out.writeNoException()
        capture.writeTo(out)
        return true
    }

    /** The manager's reads and changes of who may use the server; anyone else gets no answer and changes nothing. */
    private fun onAccessTransact(code: Int, data: Parcel, reply: Parcel?): Boolean {
        val access =
            setOf(
                ServerConstants.BINDER_TRANSACTION_GET_ACCESS,
                ServerConstants.BINDER_TRANSACTION_SET_ACCESS_PAUSED,
                ServerConstants.BINDER_TRANSACTION_SET_USER_KIND_SERVED,
            )
        if (code !in access) return false
        data.enforceInterface(Protocol.DESCRIPTOR)
        val manager = isManagerAppId(Binder.getCallingUid())
        when (code) {
            ServerConstants.BINDER_TRANSACTION_GET_ACCESS -> {
                val state = if (manager) accessState().toBundle() else null
                checkNotNull(reply) { "a reply is expected" }
                    .run {
                        writeNoException()
                        writeBundle(state)
                    }
            }
            ServerConstants.BINDER_TRANSACTION_SET_ACCESS_PAUSED -> {
                if (manager) changeAccess(saved.accessPolicy.copy(paused = data.readInt() != 0))
                reply?.writeNoException()
            }
            else -> {
                if (manager) {
                    val kind = requireNotNull(UserKind.fromWire(data.readString())) { "no such kind of user" }
                    changeAccess(saved.accessPolicy.withServed(kind, data.readInt() != 0))
                }
                reply?.writeNoException()
            }
        }
        return true
    }

    /** What each app the binder was handed to at the start answered. */
    private fun sendBinderToClients(): List<Handover> {
        // Reuses the config manager's listing from moments ago, the slow part.
        val snapshot = installedAtStart.getAndSet(null)
        val users = snapshot?.keys?.takeIf { it.isNotEmpty() } ?: UsersCompat.getUserIdsNoThrow()
        return users.flatMap { sendBinderToClients(it, snapshot?.get(it), START) }
    }

    /** [listed] null or empty lists again: empty is as likely unreadable as an empty phone. */
    private fun sendBinderToClients(userId: Int, listed: List<PackageInfo>?, trigger: BinderTrigger): List<Handover> =
        if (!servesUser(userId)) {
            emptyList()
        } else {
            sendBinderToServedClients(userId, listed, trigger)
        }

    private fun sendBinderToServedClients(
        userId: Int,
        listed: List<PackageInfo>?,
        trigger: BinderTrigger,
    ): List<Handover> =
        try {
            val all =
                listed?.takeIf { it.isNotEmpty() }
                    ?: InstalledPackagesCompat.getInstalledPackagesNoThrow(
                        PackageManager.GET_PERMISSIONS.toLong(),
                        userId,
                    )
            all.filter(::requestsPermission)
                .parallelStream()
                .map { handover.toClient(it.packageName, userId, trigger) }
                .collect(Collectors.toList())
        } catch (
            // Any failure while handing over: none of this user's apps are counted, with a record.
            @Suppress("TooGenericExceptionCaught") tr: Throwable) {
            Log.event(ServerEvent.ClientsUnlisted(userId, tr))
            emptyList()
        }

    private fun packagesRequestingPermission(uid: Int): List<String> {
        val userId = Uids.userId(uid)
        return PackageManagerApis.getPackagesForUidNoThrow(uid).filter {
            requestsPermission(Android17Compat.getPackageInfo(it, PackageManager.GET_PERMISSIONS.toLong(), userId))
        }
    }

    // Its functions are internal rather than private: the instance calls them, which private ones would need synthetic
    // accessors for.
    companion object {
        private const val SYSTEM_SERVICE_POLL_MS = 1000L
        private const val SETTING_WRITE_MS_MAX = 2000L

        /** More uids than a phone has apps. */
        private const val MAX_CLIENT_PROCESS_UIDS = 4096
        private const val MANAGER_RECHECK_INTERVAL_MS = 2000L
        private const val UNLOCK_SWEEP_INTERVAL_MS = 1000L
        private const val UNLOCK_SWEEP_GIVE_UP_MS = 30 * 60 * 1000L
        private const val SERVER_API_VERSION = "${Protocol.SERVER_VERSION}.${Protocol.SERVER_PATCH_VERSION}+kiri-1.2"

        /** The user id the manager asks for to list every user's apps. */
        private const val ALL_USERS = -1

        private val REQUIRED_SERVICES =
            listOf("package", Context.ACTIVITY_SERVICE, Context.USER_SERVICE, Context.APP_OPS_SERVICE)

        // app_process starts no main looper, and prepareMainLooper is the only way to make one.
        @Suppress("DEPRECATION")
        @JvmStatic
        fun main(@Suppress("UNUSED_PARAMETER", "unused") args: Array<String>) {
            // First, so the manager can tell a server that failed from one that never ran.
            Log.init(
                Environment.current(AppVersion(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)),
                { UsersCompat.isUserUnlocked(0) },
                File(Spool.SERVER_PATH),
            )
            // Null when the server's path names no package: the start then ends as the manager missing.
            val manager = managerPackageOf(System.getenv("CLASSPATH"))
            try {
                DdmHandleAppName.setAppName("shizuku_server", 0)
                KishLibrary.load(System.getProperty("shizuku.library.path"))
                Looper.prepareMainLooper()
                start(manager, Handler(Looper.getMainLooper()))
                Looper.loop()
            } catch (
                // Recorded as the start's failure or as a crash, then thrown on.
                @Suppress("TooGenericExceptionCaught") tr: Throwable) {
                Log.crashed(manager, tr)
                throw tr
            }
        }

        internal fun start(manager: String?, mainHandler: Handler) {
            val power = ServerPower.of(Process.myUid(), System.getProperty(ServerPower.STARTED_BY))
            val apps = InstalledApps.list()
            val saved = SavedPermissions(manager, power.level, apps)
            val waitStarted = SystemClock.uptimeMillis()
            REQUIRED_SERVICES.forEach(::waitSystemService)
            val servicesWaitMs = SystemClock.uptimeMillis() - waitStarted

            val managerApp = manager?.let(ManagerApp::applicationInfo)
            val managerSigner = manager?.let { resolvePackageSigner(it, 0) }
            if (manager == null || managerApp == null || managerSigner == null) {
                val _ = Log.started(ServerStart.ManagerMissing(manager, servicesWaitMs, apps.listing))
                exitProcess(ServerConstants.MANAGER_APP_NOT_FOUND)
            }
            val started = StartedManager(manager, managerApp, managerSigner)
            ShizukuService(started, mainHandler, power, saved, apps, servicesWaitMs).serve(managerApp)
        }

        internal fun waitSystemService(name: String) {
            while (ServiceManager.getService(name) == null) {
                try {
                    Thread.sleep(SYSTEM_SERVICE_POLL_MS)
                } catch (_: InterruptedException) {
                    // Only a shorter wait before asking again.
                }
            }
        }

        internal fun requestsPermission(pi: PackageInfo?): Boolean =
            pi?.requestedPermissions?.contains(PERMISSION) == true

        private const val PER_USER_UID_RANGE = 100_000

        /** Null writes an empty list: only the manager may see these. */
        internal fun writeList(reply: Parcel?, result: ParcelableListSlice<*>?) {
            val out = checkNotNull(reply) { "a reply is expected" }
            out.writeNoException()
            (result ?: ParcelableListSlice(ArrayList<Parcelable>())).writeToParcel(
                out,
                Parcelable.PARCELABLE_WRITE_RETURN_VALUE,
            )
        }
    }
}
