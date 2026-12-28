package rikka.shizuku.server

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Process
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kirizuku.log.Listing
import kirizuku.log.Log
import kirizuku.log.ServerEvent
import rikka.hidden.compat.PackageManagerApis
import rikka.shizuku.protocol.PermissionFlags
import rikka.shizuku.server.ktx.workerHandler
import rikka.shizuku.server.util.Android17Compat
import rikka.shizuku.server.util.InstalledPackagesCompat
import rikka.shizuku.server.util.UsersCompat

/**
 * The saved permissions: read and cleaned up once at the start, against the apps installed then, and written a while
 * after each change.
 */
class ShizukuConfigManager(private val managerPackage: String?) {

    private val config = load()

    /** By uid. Of two for one uid in the file, the first counts. */
    private val entries: MutableMap<Int, ShizukuConfig.PackageEntry> =
        config.packages.asReversed().associateByTo(LinkedHashMap()) { it.uid }

    private val writeRunner = Runnable { flush() }

    /** Handed on once ([takeInstalledSnapshot]), so start-up lists packages only once. */
    private var installedSnapshot: Map<Int, List<PackageInfo>>?

    /** Per-boot kernel UUID; changes on every reboot so persisted timed leases fail closed across reboots. */
    val bootId: BootId? = readKernelBootId()

    private val timedLeases = ConcurrentHashMap<Int, TimedLease>()

    /** What was listed at start-up, over every user. */
    val listing: Listing

    /** Read on every call an app makes, so kept as a value and replaced whole. */
    @Volatile
    var accessPolicy: AccessPolicy =
        AccessPolicy(
            paused = config.accessPaused,
            served =
                config.servedUserKinds?.mapNotNull(UserKind::fromWire)?.toSet()?.plus(UserKind.MAIN)
                    ?: UserKind.SERVED_BY_DEFAULT,
        )
        private set

    /** Whether the kinds of users to serve were ever chosen: the file leaves out what was not. */
    private var hasChosenUsers = config.servedUserKinds != null

    init {
        var changed = entries.size < config.packages.size

        // Only a non-empty list counts as read: an unreadable one also comes back empty.
        val installed = LinkedHashMap<Int, List<PackageInfo>>()
        // Sampled just before each listing: an unlock in between would make a partial list look complete.
        val user0Unlocked = UsersCompat.isUserUnlocked(0)
        val unlockedAtListing = linkedMapOf(0 to user0Unlocked)
        UsersCompat.getUserIdsNoThrow().forEach { userId ->
            if (userId != 0) unlockedAtListing[userId] = UsersCompat.isUserUnlocked(userId)
            installed[userId] = InstalledPackagesCompat.getInstalledPackagesNoThrow(PERMISSIONS, userId)
        }
        installedSnapshot = installed
        listing = Listing(installed.size, installed.values.sumOf { it.size }, whileLocked = user0Unlocked == false)

        // Before a user's first unlock only direct-boot aware apps are listed, so removing records (grants) then
        // would revoke every other app. Those users are cleaned up by the next start.
        val believable = LinkedHashMap<Int, Boolean>()
        for (entry in entries.values.toList()) {
            val entryUser = Uids.userId(entry.uid)
            val believed =
                believable.getOrPut(entryUser) {
                    (unlockedAtListing[entryUser] == true).also {
                        if (!it) Log.event(ServerEvent.ConfigCleanupPutOff(entryUser))
                    }
                }
            if (!believed) continue
            val kept = cleanedUp(entry, installed)?.let(::withCheckedSigner)
            if (kept == entry) continue
            if (kept == null) entries.remove(entry.uid) else entries[entry.uid] = kept
            changed = true
        }

        val nowElapsed = ElapsedMs(SystemClock.elapsedRealtime())
        val nowWall = WallMs(System.currentTimeMillis())
        for (entry in entries.values.toList()) {
            val timed = entry.decision as? Decision.Timed ?: continue
            val restored = restoreLease(timed.lease, nowElapsed, nowWall, bootId)
            if (restored != null && timedLeases.size < MAX_ACTIVE_LEASES) {
                timedLeases[entry.uid] = restored
            } else {
                entries[entry.uid] = entry.copy(decision = Decision.Undecided)
                changed = true
            }
        }

        val permissionTrusted =
            managerPackage != null &&
                isTrustedManagerPermission(
                    Android17Compat.getPermissionInfo(ServerConstants.PERMISSION)?.let {
                        PermissionSpec(ownerPackage = it.packageName.orEmpty(), baseProtection = it.protection)
                    },
                    expectedManagerPackage = managerPackage,
                )
        if (permissionTrusted) {
            for (pi in installed.values.flatten()) {
                if (adoptPlatformGrant(pi)) changed = true
            }
        }

        if (changed) scheduleWriteLocked()
    }

    /**
     * [entry] with each package once, or null when its app is gone or its apps are others. One whose apps could not be
     * read is kept.
     */
    private fun cleanedUp(
        entry: ShizukuConfig.PackageEntry,
        installed: Map<Int, List<PackageInfo>>,
    ): ShizukuConfig.PackageEntry? {
        val stillThere = packagesStillThere(entry.uid, installed)
        val unique = entry.packages.distinct()
        return when {
            stillThere == null -> {
                Log.event(ServerEvent.ConfigEntryKept(entry.uid))
                entry
            }
            stillThere.isEmpty() -> {
                Log.event(ServerEvent.ConfigEntryRemoved(entry.uid))
                null
            }
            unique.none { it in stillThere } -> {
                Log.event(ServerEvent.ConfigEntryChanged(entry.uid))
                null
            }
            unique.size < entry.packages.size -> {
                Log.event(ServerEvent.ConfigEntryDeduped(entry.uid, entry.packages.size - unique.size))
                entry.copy(packages = unique)
            }
            else -> entry
        }
    }

    /** [entry] tied to its app's signer, or without its grant when the app has another one. */
    private fun withCheckedSigner(entry: ShizukuConfig.PackageEntry): ShizukuConfig.PackageEntry {
        val pinned =
            when (val decision = entry.decision) {
                Decision.Undecided,
                Decision.Denied -> return entry
                is Decision.Allowed -> decision.signer
                is Decision.Timed -> decision.signer
            }
        return when (
            val saved = checkAppGrant(pinned, resolveUidSigner(entry.uid, entry.packages)) { isApiGranted(entry.uid) }
        ) {
            SavedGrant.Holds,
            SavedGrant.Unknown -> entry
            is SavedGrant.Adopt -> entry.copy(decision = Decision.Allowed(saved.signer))
            SavedGrant.TakenBack -> entry.copy(decision = Decision.Undecided)
            SavedGrant.Void -> {
                entry.packages.forEach {
                    val _ =
                        Android17Compat.revokeRuntimePermission(it, ServerConstants.PERMISSION, Uids.userId(entry.uid))
                }
                entry.copy(decision = Decision.Undecided)
            }
        }
    }

    /**
     * Records an app the platform already lets use the API as allowed, and grants the permission again to one a record
     * allows but the platform lost; whether the record changed.
     */
    private fun adoptPlatformGrant(pi: PackageInfo): Boolean {
        val uid = pi.applicationInfo?.uid ?: return false
        if (pi.requestedPermissions?.contains(ServerConstants.PERMISSION) != true) return false
        // A timed grant is the record's own, never the platform's to adopt.
        if (entries[uid]?.decision is Decision.Timed) return false

        return when (isApiGranted(uid)) {
            true -> {
                val signer = resolvePackageSigner(pi.packageName, Uids.userId(uid))
                signer != null &&
                    change(uid) {
                        it.changed(
                            listOf(pi.packageName),
                            PermissionFlags.MASK_PERMISSION,
                            PermissionFlags.ALLOWED,
                            signer,
                        )
                    }
            }
            false -> {
                // A record is a decision and outranks the platform's state, which can lose grants (#145).
                if (entries[uid]?.decision is Decision.Allowed) {
                    val _ =
                        Android17Compat.grantRuntimePermission(
                            pi.packageName,
                            ServerConstants.PERMISSION,
                            Uids.userId(uid),
                        )
                }
                false
            }
            null -> false
        }
    }

    /** Once; null afterwards. An empty list for a user means it could not be read. */
    @Synchronized
    fun takeInstalledSnapshot(): Map<Int, List<PackageInfo>>? = installedSnapshot.also { installedSnapshot = null }

    @Synchronized fun find(uid: Int): ShizukuConfig.PackageEntry? = entries[uid]

    fun timedLease(uid: Int): TimedLease? = timedLeases[uid]

    fun activeLeases(): Map<Int, TimedLease> = HashMap(timedLeases)

    fun activeTimedExpiries(nowElapsed: ElapsedMs, nowWall: WallMs): Map<Int, Long> =
        timedLeases
            .filterValues { checkLease(it, nowElapsed, nowWall, bootId) == LeaseCheck.ACTIVE }
            .mapValues { (_, lease) -> lease.displayExpiry.value }

    @Synchronized
    fun setTimedGrant(uid: Int, packages: List<String>, lease: TimedLease, signer: SignerSha256): Boolean {
        if (!timedLeases.containsKey(uid) && timedLeases.size >= MAX_ACTIVE_LEASES) return false
        val entry = entries[uid] ?: ShizukuConfig.PackageEntry(uid)
        val saved = PersistedLease(lease.deadline.value, lease.displayExpiry.value, lease.bootId.value)
        entries[uid] =
            entry.copy(
                packages = (entry.packages + packages).distinct(),
                decision = Decision.Timed(signer, saved),
            )
        timedLeases[uid] = lease
        // A permanent grant that came back after a sudden end would outlive the time that replaced it.
        if (entry.decision is Decision.Allowed) writeSoonLocked() else scheduleWriteLocked()
        return true
    }

    @Synchronized
    fun removeExpiredTimedGrant(uid: Int, nowElapsed: ElapsedMs, nowWall: WallMs): Boolean {
        val lease = timedLeases[uid] ?: return false
        if (checkLease(lease, nowElapsed, nowWall, bootId) != LeaseCheck.EXPIRED) return false
        val _ = timedLeases.remove(uid)
        entries[uid]?.let { entries[uid] = it.copy(decision = Decision.Undecided) }
        scheduleWriteLocked()
        return true
    }

    @Synchronized
    fun setAccessPolicy(policy: AccessPolicy) {
        accessPolicy = policy
        hasChosenUsers = true
        writeSoonLocked()
    }

    @Synchronized
    fun update(uid: Int, packages: List<String>, mask: Int, values: Int, signer: SignerSha256? = null) {
        val wasAllowed = PermissionFlags.grantOf(entries[uid]?.flags ?: 0) == Allowed
        if (!change(uid) { it.changed(packages, mask, values, signer) }) return
        val isAllowed = PermissionFlags.grantOf(entries[uid]?.flags ?: 0) == Allowed
        if (wasAllowed && !isAllowed) writeSoonLocked() else scheduleWriteLocked()
    }

    /** Whether [edit] changed the record of [uid]. */
    private inline fun change(uid: Int, edit: (ShizukuConfig.PackageEntry) -> ShizukuConfig.PackageEntry): Boolean {
        val before = entries[uid]
        val after = edit(before ?: ShizukuConfig.PackageEntry(uid))
        if (after.decision !is Decision.Timed) {
            val _ = timedLeases.remove(uid)
        }
        if (after == (before ?: ShizukuConfig.PackageEntry(uid))) return false
        entries[uid] = after
        return true
    }

    /** Ties the grant of [uid] to [signer], which it had none of. */
    @Synchronized
    fun pinSigner(uid: Int, signer: SignerSha256) {
        val entry = entries[uid]?.takeIf { it.decision == Decision.Allowed(signer = null) } ?: return
        entries[uid] = entry.copy(decision = Decision.Allowed(signer))
        scheduleWriteLocked()
    }

    @Synchronized
    private fun snapshot(): ShizukuConfig =
        config.copy(
            packages = entries.values.toList(),
            accessPaused = accessPolicy.paused,
            servedUserKinds = if (hasChosenUsers) accessPolicy.served.map { it.wire } else null,
        )

    /** Writes what is there now. In one piece with the reading of it: an older state would overwrite a newer one. */
    @Synchronized
    fun flush() {
        workerHandler.removeCallbacks(writeRunner)
        write(snapshot())
    }

    private fun scheduleWriteLocked() {
        if (workerHandler.hasCallbacks(writeRunner)) return
        val _ = workerHandler.postDelayed(writeRunner, WRITE_DELAY_MS)
    }

    /** What takes something away is not left to a server that may be stopped or killed first. */
    private fun writeSoonLocked() {
        workerHandler.removeCallbacks(writeRunner)
        val _ = workerHandler.post(writeRunner)
    }

    private companion object {
        const val WRITE_DELAY_MS = 10 * 1000L

        const val PERMISSIONS = PackageManager.GET_PERMISSIONS.toLong()

        val CONFIG_FILE = File("/data/user_de/0/com.android.shell/shizuku.json")
        val ATOMIC_FILE = AtomicFile(CONFIG_FILE)

        fun load(): ShizukuConfig {
            // Open with O_NOFOLLOW and validate via fstat(fd) to prevent symlink-swap TOCTOU between stat and open.
            val fd =
                try {
                    Os.open(CONFIG_FILE.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
                } catch (e: ErrnoException) {
                    if (e.errno == OsConstants.ENOENT) {
                        Log.event(ServerEvent.ConfigCreated)
                    } else {
                        Log.event(ServerEvent.ConfigUnreadable(e))
                    }
                    return ShizukuConfig()
                }
            val stream = FileInputStream(fd)
            return try {
                val st = Os.fstat(fd)
                val check =
                    validateConfigFile(
                        FileSecurityStat(
                            isRegularFile = OsConstants.S_ISREG(st.st_mode),
                            uid = st.st_uid,
                            mode = st.st_mode,
                        ),
                        expectedUid = Process.myUid(),
                    )
                when (check) {
                    ConfigFileCheck.Valid -> {
                        val raw = stream.bufferedReader().use { it.readText() }
                        if (raw.isBlank()) ShizukuConfig() else ShizukuConfig.fromJson(raw)
                    }
                    ConfigFileCheck.NotRegularFile,
                    is ConfigFileCheck.WrongOwner,
                    is ConfigFileCheck.UnsafePermissions -> {
                        Log.event(ServerEvent.ConfigUnreadable(SecurityException("Rejected config file: $check")))
                        ShizukuConfig()
                    }
                }
            } catch (
                // Whatever is wrong with the file, the server starts with no saved permissions.
                @Suppress("TooGenericExceptionCaught") tr: Throwable) {
                Log.event(ServerEvent.ConfigUnreadable(tr))
                ShizukuConfig()
            } finally {
                // Closing FileInputStream closes the underlying FileDescriptor as well.
                val _ = runCatching { stream.close() }
            }
        }

        fun write(config: ShizukuConfig) {
            val stream =
                try {
                    ATOMIC_FILE.startWrite()
                } catch (e: IOException) {
                    Log.event(ServerEvent.ConfigWriteFailed(e))
                    return
                }
            try {
                Os.fchmod(stream.fd, CONFIG_FILE_MODE)
                stream.write(config.toJson().toString().toByteArray())
                ATOMIC_FILE.finishWrite(stream)
                Os.chmod(CONFIG_FILE.path, CONFIG_FILE_MODE)
            } catch (
                // Any failure of the write leaves the old file in place.
                @Suppress("TooGenericExceptionCaught") tr: Throwable) {
                Log.event(ServerEvent.ConfigWriteFailed(tr))
                ATOMIC_FILE.failWrite(stream)
            }
        }

        /** Null when nothing could be read: the no-throw lookup answers a failure with an empty list, which revokes. */
        fun packagesStillThere(uid: Int, installed: Map<Int, List<PackageInfo>>): Set<String>? {
            val lookup =
                try {
                    PackageManagerApis.getPackagesForUid(uid)
                } catch (
                    // Any failure of the platform call: the installed list answers alone.
                    @Suppress("TooGenericExceptionCaught") tr: Throwable) {
                    Log.event(ServerEvent.PackagesForUidFailed(uid, tr))
                    null
                }
            val named =
                installed[Uids.userId(uid)]
                    ?.takeIf { it.isNotEmpty() }
                    ?.filter { it.applicationInfo?.uid == uid }
                    ?.mapNotNull { it.packageName }
            return UidPackages.of(lookup, named)
        }
    }
}
