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
import android.system.ErrnoException
import android.system.Os
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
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
    private val manager: String,
    managerApp: ApplicationInfo,
    private val pinnedManagerSigner: SignerSha256,
    private val mainHandler: Handler,
    private val configManager: ShizukuConfigManager,
    private val servicesWaitMs: Long,
) : ServerHost {

    private val server = ShizukuServer(this, UserServiceRegistry(ShizukuUserServiceManager(manager), mainHandler))
    private val clients = server.clients
    private val handover = BinderHandover(server, manager, ::servesUser, ::verifyManagerSignerOrExit)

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

    private fun servesUser(userId: Int): Boolean = configManager.accessPolicy.serves(kindOf(userId))

    /** Re-read whenever the manager may have been reinstalled under a new uid. */
    @Volatile private var managerAppId = Uids.appId(managerApp.uid)

    private val runningSourceDir = ApkPath(managerApp.sourceDir)
    private var upgradeAttempts = 0

    private val managerRecheckedAt = ConcurrentHashMap<Int, Long>()

    private val managerApkListener =
        object : ApkChangedListener {
            override fun onApkChanged() {
                val _ = mainHandler.post { onManagerApkChanged(settleRetry = 0) }
            }
        }

    private val managerApkRetryPending = AtomicBoolean()

    private val expiryRunner = Runnable { sweepExpiredLeases() }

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
            val _ = server.userServices.removeOwnedBy { it == uid }
        }
        scheduleNextExpiry()
    }

    private fun scheduleNextExpiry() {
        workerHandler.removeCallbacks(expiryRunner)
        val delay = nextWakeupDelayMs(configManager.activeLeases().values, nowElapsed()) ?: return
        val _ = workerHandler.postDelayed(expiryRunner, delay)
    }

    private fun setTemporaryGrant(uid: Int, durationMs: Long, pid: Int, requestCode: Int): Boolean {
        val duration = LeaseDurationMs.of(durationMs) ?: return false
        val bootId = configManager.bootId
        if (bootId.value.isEmpty()) return false
        val lease = issueLease(nowElapsed(), nowWall(), bootId, duration)
        val packages = packagesRequestingPermission(uid)
        val userId = Uids.userId(uid)
        // Timed grants never hold the OS runtime permission: revocation must not rely on PackageManager.
        packages.forEach {
            val _ = Android17Compat.revokeRuntimePermission(it, PERMISSION, userId)
        }
        val clientPackage = if (pid > 0) clients.find(uid, pid)?.packageName else null
        val recordedPackages = if (clientPackage != null) (packages + clientPackage).distinct() else packages
        val signer = resolveUidSigner(uid, recordedPackages) ?: return false
        if (!configManager.setTimedGrant(uid, recordedPackages, lease, signer)) return false
        scheduleNextExpiry()
        clients.ofUid(uid).forEach { clients.setAllowed(it.id, true) }
        if (pid > 0) {
            clients.find(uid, pid)?.dispatchPermissionResult(requestCode, Allowed)
        }
        return true
    }

    private fun serve(managerApk: String) {
        watchManagerApk(managerApk)
        scheduleNextExpiry()

        BinderSender.register(handover)

        // Before the hand-over: a hung looper is invisible to the manager's watchdog unless it becomes a binder death.
        ServerWatchdog.start(mainHandler)

        // The manager first: it is waiting on the start screen, and the clients' pass is the slow one.
        val _ = mainHandler.post {
            UsersCompat.getUserIdsNoThrow().forEach { handover.toManager(it, START) }
            val handed = sendBinderToClients()
            val taken = handed.count { it == TAKEN }
            val _ =
                Log.started(
                    ServerStart.Running(manager, servicesWaitMs, configManager.listing, taken, handed.size - taken)
                )
            scheduleBinderSweepAfterUnlock()
        }
    }

    /**
     * Before the unlock only direct-boot aware apps are listed, and [BinderSender] will not resend to a uid it has
     * seen, so apps already running at the unlock get the binder again here. Polled: no context, so no unlock
     * broadcast.
     */
    private fun scheduleBinderSweepAfterUnlock() {
        // Asked of the listing, not of now: the unlock may have come during the passes above.
        if (!configManager.listing.whileLocked) return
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
        UsersCompat.getUserIdsNoThrow().forEach {
            val _ = sendBinderToClients(it, null, UNLOCKED)
        }
    }

    /**
     * The observer is one-shot and an update moves the APK, so it is re-armed on the current path. Delayed: the old APK
     * goes before the package manager has recorded the new one.
     */
    private fun watchManagerApk(sourceDir: String) {
        linkStarter(manager)
        if (!startManagerApkWatch(sourceDir)) {
            retryManagerApkWatch()
            return
        }
        val _ =
            mainHandler.postDelayed(
                {
                    val installed = managerApplicationInfo(manager) ?: return@postDelayed exitManagerMissing()
                    val _ = verifyManagerSignerOrExit()
        val _ = updateManagerAppId(installed)
                    if (sourceDir != installed.sourceDir || !File(sourceDir).exists()) {
                        onManagerApkChanged()
                    }
                },
                MANAGER_APK_SETTLE_MS,
            )
    }

    private fun startManagerApkWatch(sourceDir: String): Boolean {
        ApkChangedObservers.stop(managerApkListener)
        return ApkChangedObservers.start(sourceDir, managerApkListener)
    }

    private fun retryManagerApkWatch() {
        if (!managerApkRetryPending.compareAndSet(false, true)) return
        Log.event(ServerEvent.ManagerApkWatchRetry)
        val _ =
            mainHandler.postDelayed(
                {
                    managerApkRetryPending.set(false)
                    onManagerApkChanged()
                },
                MANAGER_APK_SETTLE_MS,
            )
    }

    private fun onManagerApkChanged(settleRetry: Int = 0) {
        val installed = managerApplicationInfo(manager)
        if (installed == null) {
            val delay = nextUpgradeSettleDelayMs(settleRetry)
            if (delay != null) {
                val _ = mainHandler.postDelayed({ onManagerApkChanged(settleRetry + 1) }, delay)
                return
            }
            exitManagerMissing()
        }
        val _ = verifyManagerSignerOrExit()
        val _ = updateManagerAppId(installed)
        linkStarter(manager)
        val starterFile = File(installed.nativeLibraryDir, "libshizuku.so")
        val decision =
            decideServerUpgrade(
                UpgradeCheck(
                    runningApk = runningSourceDir,
                    installedApk = ApkPath(installed.sourceDir),
                    starter = StarterPath(starterFile.path),
                    starterExecutable = starterFile.isFile && starterFile.canExecute(),
                    attempts = upgradeAttempts,
                )
            )
        when (decision) {
            UpgradeDecision.AlreadyCurrent -> {
                val delay = nextUpgradeSettleDelayMs(settleRetry)
                if (delay != null && !File(runningSourceDir.value).exists()) {
                    val _ = mainHandler.postDelayed({ onManagerApkChanged(settleRetry + 1) }, delay)
                } else {
                    watchManagerApk(installed.sourceDir)
                }
            }
            UpgradeDecision.MissingStarter -> {
                val delay = nextUpgradeSettleDelayMs(settleRetry)
                if (delay != null) {
                    val _ = mainHandler.postDelayed({ onManagerApkChanged(settleRetry + 1) }, delay)
                } else {
                    handleUpgradeFallback(ApkPath(installed.sourceDir))
                }
            }
            UpgradeDecision.BudgetExhausted -> handleUpgradeFallback(ApkPath(installed.sourceDir))
            is UpgradeDecision.Relaunch -> relaunchForUpgrade(decision)
        }
    }

    private fun relaunchForUpgrade(plan: UpgradeDecision.Relaunch) {
        upgradeAttempts++
        configManager.flush()
        ApkChangedObservers.stop(managerApkListener)
        val launched =
            try {
                val devNull = File("/dev/null")
                val _ =
                    ProcessBuilder(upgradeCommand(plan))
                        .redirectInput(devNull)
                        .redirectOutput(devNull)
                        .redirectError(devNull)
                        .start()
                true
            } catch (
                // Fall back to hash-gated exit/keep decision if spawning the replacement starter fails.
                @Suppress("TooGenericExceptionCaught") _: Throwable) {
                false
            }
        if (!launched) {
            handleUpgradeFallback(plan.apk)
            return
        }
        // Fail closed if the replacement starter crashes before killing this process.
        val _ = mainHandler.postDelayed({ handleUpgradeFallback(plan.apk) }, UPGRADE_SELF_EXIT_MS)
    }

    private fun handleUpgradeFallback(installedApk: ApkPath) {
        val action = decideUpgradeFallback(ServerHash(BuildConfig.SERVER_HASH), readServerHashFromApk(installedApk))
        when (action) {
            FallbackAction.EXIT_OUTDATED -> exitOutdatedServer()
            FallbackAction.KEEP_RUNNING -> {
                watchManagerApk(installedApk.value)
                UsersCompat.getUserIdsNoThrow().forEach { handover.toManager(it, START) }
            }
        }
    }

    private fun exitOutdatedServer(): Nothing {
        configManager.flush()
        Log.ended(ServerExit.managerAsked())
        ServerWatchdog.stop()
        exitProcess(0)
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

    private fun verifyManagerSignerOrExit(): Boolean =
        when (verifyPinnedSigner(pinnedManagerSigner, resolvePackageSigner(manager, 0))) {
            SignerCheck.Match -> true
            SignerCheck.MissingPinned,
            SignerCheck.MissingActual,
            is SignerCheck.Mismatch -> exitManagerSignerMismatch()
        }

    private fun exitManagerSignerMismatch(): Nothing {
        configManager.flush()
        Log.ended(ServerExit.managerUninstalled())
        ServerWatchdog.stop()
        exitProcess(0)
    }

    private fun recheckManager() {
        val ai = managerApplicationInfo(manager) ?: return
        val _ = verifyManagerSignerOrExit()
        if (updateManagerAppId(ai)) watchManagerApk(ai.sourceDir)
    }

    override val managerPackageName: String
        get() = manager

    override fun isManager(uid: Int): Boolean = isManagerAppId(uid)

    override fun hasRuntimePermission(uid: Int, pid: Int): Boolean =
        try {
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
        val grant = PermissionFlags.grantOf(entry.flags)
        if (grant != Allowed) return grant
        // Always intersect with live packages for this UID so recycled UIDs cannot inherit an old package's signer.
        val livePackages = PackageManagerApis.getPackagesForUidNoThrow(uid)
        val recordedPackages = entry.packages.orEmpty()
        val matchingPackages =
            if (recordedPackages.isEmpty()) livePackages
            else livePackages.filter { it in recordedPackages }
        return when (
            verifyPinnedSigner(SignerSha256.parseOrNull(entry.signerSha256), resolveUidSigner(uid, matchingPackages))
        ) {
            SignerCheck.Match -> Allowed
            SignerCheck.MissingPinned,
            SignerCheck.MissingActual,
            is SignerCheck.Mismatch -> {
                updateFlagsForUid(uid, PermissionFlags.MASK_PERMISSION, PermissionFlags.DENIED)
                null
            }
        }
    }

    override fun accessFor(uid: Int): Access {
        val _ = expireLeaseIfDue(uid)
        return when {
            configManager.accessPolicy.paused -> Access.Paused
            !servesUser(Uids.userId(uid)) -> Access.UserBlocked
            else -> Access.Open
        }
    }

    private fun accessState(): AccessState {
        val users = readUsers()
        users.forEach { userKinds[it.id] = it.kind }
        return AccessState(configManager.accessPolicy, users, SERVER_API_VERSION)
    }

    private fun changeAccess(policy: AccessPolicy) {
        val before = configManager.accessPolicy
        if (policy == before) return
        configManager.setAccessPolicy(policy)
        val event =
            if (policy.paused == before.paused) ServerEvent.UserAccessChanged
            else if (policy.paused) ServerEvent.AccessPaused else ServerEvent.AccessResumed
        Log.event(event)
        server.onAccessChanged()
    }

    override fun exit() {
        Log.ended(ServerExit.managerAsked())
        ServerWatchdog.stop()
        exitProcess(0)
    }

    override fun onAttached(client: Client) {
        if (client.packageName != manager) return
        val _ = verifyManagerSignerOrExit()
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

    override fun onPermanentDecision(uid: Int, packages: List<String>, grant: Grant) {
        val signer = if (grant == Allowed) resolveUidSigner(uid, packages) ?: return else null
        configManager.update(uid, packages, PermissionFlags.MASK_PERMISSION, PermissionFlags.flagsOf(grant), signer)
        scheduleNextExpiry()
        if (grant != Allowed) return
        val userId = Uids.userId(uid)
        packagesRequestingPermission(uid).forEach {
            val _ = Android17Compat.grantRuntimePermission(it, PERMISSION, userId)
        }
    }

    override fun getFlagsForUid(uid: Int, mask: Int): Int {
        if (expireLeaseIfDue(uid)) return 0
        val entry = configManager.find(uid)
        return when {
            entry != null -> entry.flags and mask
            (mask and PermissionFlags.MASK_PERMISSION) != 0 &&
                packagesRequestingPermission(uid).isNotEmpty() &&
                grantedNow(uid) -> PermissionFlags.ALLOWED
            else -> 0
        }
    }

    /** Whether the platform holds the API permission granted to [uid] now; a failure reads as not, with a record. */
    private fun grantedNow(uid: Int): Boolean =
        try {
            Android17Compat.checkPermission(PERMISSION, uid) == PackageManager.PERMISSION_GRANTED
        } catch (
            // Any failure of the platform call reads as not granted, with a record.
            @Suppress("TooGenericExceptionCaught") tr: Throwable) {
            Log.event(ServerEvent.PermissionCheckFailed(uid, tr))
            false
        }

    override fun updateFlagsForUid(uid: Int, mask: Int, value: Int) {
        val touchingPermission = (mask and PermissionFlags.MASK_PERMISSION) != 0
        val allowed = touchingPermission && PermissionFlags.grantOf(value) == Allowed
        val packages = if (touchingPermission) packagesRequestingPermission(uid) else emptyList()
        val signer = if (allowed) resolveUidSigner(uid, packages) ?: return else null

        if (touchingPermission) {
            val userId = Uids.userId(uid)
            clients.ofUid(uid).forEach { client ->
                clients.setAllowed(client.id, allowed)
                if (!allowed) {
                    ActivityManagerApis.forceStopPackageNoThrow(client.packageName, userId)
                    server.userServices.removeForPackage(client.packageName)
                }
            }

            // The app list and start-up clean-up read the record's packages; an empty one hides granted apps.
            packages.forEach {
                val _ =
                    if (allowed) Android17Compat.grantRuntimePermission(it, PERMISSION, userId)
                    else Android17Compat.revokeRuntimePermission(it, PERMISSION, userId)
            }
        }
        configManager.update(uid, packages, mask, value, signer)
        scheduleNextExpiry()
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

        val entry = configManager.find(app.uid)
        val recorded =
            entry != null &&
                entry.packages?.contains(pi.packageName) != false &&
                (entry.flags and PermissionFlags.MASK_PERMISSION) != 0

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
            Process.killProcess(pid)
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
            ServerConstants.BINDER_TRANSACTION_SET_TEMPORARY_GRANT -> {
                data.enforceInterface(Protocol.DESCRIPTOR)
                if (!isManagerAppId(Binder.getCallingUid())) return false
                val uid = data.readInt()
                val durationMs = data.readLong()
                val pid = data.readInt()
                val requestCode = data.readInt()
                val granted = setTemporaryGrant(uid, durationMs, pid, requestCode)
                checkNotNull(reply) { "a reply is expected" }
                    .run {
                        writeNoException()
                        writeInt(if (granted) 1 else 0)
                    }
                true
            }
            ServerConstants.BINDER_TRANSACTION_GET_TEMPORARY_GRANTS -> {
                data.enforceInterface(Protocol.DESCRIPTOR)
                if (!isManagerAppId(Binder.getCallingUid())) return false
                val active = configManager.activeTimedExpiries(nowElapsed(), nowWall())
                val uids = IntArray(active.size)
                val expiries = LongArray(active.size)
                active.entries.forEachIndexed { index, (uid, expiry) ->
                    uids[index] = uid
                    expiries[index] = expiry
                }
                checkNotNull(reply) { "a reply is expected" }
                    .run {
                        writeNoException()
                        writeIntArray(uids)
                        writeLongArray(expiries)
                    }
                true
            }
            else -> onAccessTransact(code, data, reply)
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
                if (manager) changeAccess(configManager.accessPolicy.copy(paused = data.readInt() != 0))
                reply?.writeNoException()
            }
            else -> {
                if (manager) {
                    val kind = requireNotNull(UserKind.fromWire(data.readString())) { "no such kind of user" }
                    changeAccess(configManager.accessPolicy.withServed(kind, data.readInt() != 0))
                }
                reply?.writeNoException()
            }
        }
        return true
    }

    /** What each app the binder was handed to at the start answered. */
    private fun sendBinderToClients(): List<Handover> {
        // Reuses the config manager's listing from moments ago, the slow part.
        val snapshot = configManager.takeInstalledSnapshot()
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
                .map { handover.toApp(it.packageName, userId, APP, trigger, attempt = 1) }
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

        /** More uids than a phone has apps. */
        private const val MAX_CLIENT_PROCESS_UIDS = 4096
        private const val MANAGER_RECHECK_INTERVAL_MS = 2000L
        private const val UNLOCK_SWEEP_INTERVAL_MS = 1000L
        private const val UNLOCK_SWEEP_GIVE_UP_MS = 30 * 60 * 1000L
        private const val MANAGER_APK_SETTLE_MS = 1500L
        private const val UPGRADE_SELF_EXIT_MS = 5000L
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
            val configManager = ShizukuConfigManager(manager)
            val waitStarted = SystemClock.uptimeMillis()
            REQUIRED_SERVICES.forEach(::waitSystemService)
            val servicesWaitMs = SystemClock.uptimeMillis() - waitStarted

            val managerApp = manager?.let(::managerApplicationInfo)
            val managerSigner = manager?.let { resolvePackageSigner(it, 0) }
            if (manager == null || managerApp == null || managerSigner == null) {
                val _ = Log.started(ServerStart.ManagerMissing(manager, servicesWaitMs, configManager.listing))
                exitProcess(ServerConstants.MANAGER_APP_NOT_FOUND)
            }
            ShizukuService(manager, managerApp, managerSigner, mainHandler, configManager, servicesWaitMs)
                .serve(managerApp.sourceDir)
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

        internal fun managerApplicationInfo(manager: String): ApplicationInfo? =
            Android17Compat.getApplicationInfo(manager, 0, 0)

        internal fun exitManagerMissing(): Nothing {
            Log.ended(ServerExit.managerUninstalled())
            exitProcess(ServerConstants.MANAGER_APP_NOT_FOUND)
        }

        internal fun requestsPermission(pi: PackageInfo?): Boolean =
            pi?.requestedPermissions?.contains(PERMISSION) == true

        /** A short path for the USB start command instead of the APK's randomised folder; one rename, never missing. */
        @Synchronized
        internal fun linkStarter(manager: String) {
            val ai = managerApplicationInfo(manager) ?: return
            val starter = File(ai.nativeLibraryDir, "libshizuku.so")
            val link = File(ServerConstants.STARTER_LINK)
            val staged = File(link.path + ".new")
            try {
                val _ = staged.delete()
                Os.symlink(starter.path, staged.path)
                Os.rename(staged.path, link.path)
            } catch (e: ErrnoException) {
                Log.event(ServerEvent.StarterLinkFailed(e))
            }
        }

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
