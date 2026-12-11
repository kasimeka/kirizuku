package rikka.shizuku.server

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Process
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStreamReader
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

    private val config: ShizukuConfig = load()

    private val entriesWereMissing = config.packages == null

    /** The config's entries, filled in on load. */
    private val entries: MutableList<ShizukuConfig.PackageEntry> =
        config.packages ?: ArrayList<ShizukuConfig.PackageEntry>().also { config.packages = it }

    private val writeRunner = Runnable { write(config) }

    /** Handed on once ([takeInstalledSnapshot]), so start-up lists packages only once. */
    private var installedSnapshot: Map<Int, List<PackageInfo>>?

    /** Per-boot kernel UUID; changes on every reboot so persisted timed leases fail closed across reboots. */
    val bootId: BootId = readKernelBootId()

    private val timedLeases = ConcurrentHashMap<Int, TimedLease>()

    /** What was listed at start-up, over every user. */
    val listing: Listing

    init {
        var changed = entriesWereMissing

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
        for (entry in entries.toList()) {
            val packages = entry.packages ?: ArrayList<String>().also { entry.packages = it }
            val entryUser = Uids.userId(entry.uid)
            val believed =
                believable.getOrPut(entryUser) {
                    (unlockedAtListing[entryUser] == true).also {
                        if (!it) Log.event(ServerEvent.ConfigCleanupPutOff(entryUser))
                    }
                }
            if (believed && cleanUp(entry, packages, installed)) {
                changed = true
            } else if (believed && entry.isAllowed) {
                val pinned = SignerSha256.parseOrNull(entry.signerSha256)
                val actual = resolveUidSigner(entry.uid, packages)
                when (verifyPinnedSigner(pinned, actual)) {
                    SignerCheck.Match -> Unit
                    SignerCheck.MissingPinned,
                    SignerCheck.MissingActual,
                    is SignerCheck.Mismatch -> {
                        val _ = clearTimedLeaseLocked(entry)
                        entry.flags = entry.flags and PermissionFlags.MASK_PERMISSION.inv()
                        entry.signerSha256 = null
                        packages.forEach {
                            val _ = Android17Compat.revokeRuntimePermission(it, ServerConstants.PERMISSION, entryUser)
                        }
                        changed = true
                    }
                }
            }
        }

        val nowElapsed = ElapsedMs(SystemClock.elapsedRealtime())
        val nowWall = WallMs(System.currentTimeMillis())
        for (entry in entries.toList()) {
            if (!entry.isTimed) continue
            val persisted =
                PersistedLease(
                    deadlineElapsedMs = entry.timedDeadlineElapsedMs ?: continue,
                    expiresAtWallMs = entry.timedExpiresAtWallMs ?: continue,
                    bootId = entry.timedBootId ?: continue,
                )
            val restored = restoreLease(persisted, nowElapsed, nowWall, bootId)
            if (restored != null && entry.isAllowed && timedLeases.size < MAX_ACTIVE_LEASES) {
                timedLeases[entry.uid] = restored
            } else {
                val _ = clearTimedLeaseLocked(entry)
                entry.flags = entry.flags and PermissionFlags.MASK_PERMISSION.inv()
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
     * Drops [entry] when its app is gone or its apps changed, and duplicate package names from [packages], its list;
     * whether the entry was dropped. An entry whose apps could not be read is kept.
     */
    private fun cleanUp(
        entry: ShizukuConfig.PackageEntry,
        packages: MutableList<String>,
        installed: Map<Int, List<PackageInfo>>,
    ): Boolean {
        val stillThere = packagesStillThere(entry.uid, installed)
        val dropped =
            when {
                stillThere == null -> {
                    Log.event(ServerEvent.ConfigEntryKept(entry.uid))
                    false
                }
                stillThere.isEmpty() -> {
                    Log.event(ServerEvent.ConfigEntryRemoved(entry.uid))
                    true
                }
                else -> {
                    val packagesChanged = packages.none { it in stillThere }
                    val unique = packages.distinct()
                    if (unique.size < packages.size) {
                        Log.event(ServerEvent.ConfigEntryDeduped(entry.uid, packages.size - unique.size))
                    }
                    packages.clear()
                    val _ = packages.addAll(unique)
                    if (packagesChanged) Log.event(ServerEvent.ConfigEntryChanged(entry.uid))
                    packagesChanged
                }
            }
        if (dropped) {
            val _ = entries.remove(entry)
        }
        return dropped
    }

    /**
     * Records an app the platform already lets use the API as allowed, and grants the permission again to one a record
     * allows but the platform lost; whether the record changed.
     */
    private fun adoptPlatformGrant(pi: PackageInfo): Boolean {
        val uid = pi.applicationInfo?.uid
        if (uid == null || pi.requestedPermissions?.contains(ServerConstants.PERMISSION) != true) return false
        if (findLocked(uid)?.isTimed == true) return false

        val allowed =
            try {
                Android17Compat.checkPermission(ServerConstants.PERMISSION, uid) == PackageManager.PERMISSION_GRANTED
            } catch (
                // Any failure of the platform call: the app is left as it is.
                @Suppress("TooGenericExceptionCaught") tr: Throwable) {
                Log.event(ServerEvent.PermissionCheckFailed(uid, tr))
                null
            }

        when {
            allowed == true -> {
                val signer = resolvePackageSigner(pi.packageName, Uids.userId(uid)) ?: return false
                updateLocked(
                    uid,
                    listOf(pi.packageName),
                    PermissionFlags.MASK_PERMISSION,
                    PermissionFlags.ALLOWED,
                    signer,
                )
            }
            // A record is a decision and outranks the platform's state, which can lose grants (#145).
            allowed == false && find(uid)?.isAllowed == true -> {
                val _ =
                    Android17Compat.grantRuntimePermission(pi.packageName, ServerConstants.PERMISSION, Uids.userId(uid))
            }
        }
        return allowed == true
    }

    /** Once; null afterwards. An empty list for a user means it could not be read. */
    @Synchronized
    fun takeInstalledSnapshot(): Map<Int, List<PackageInfo>>? = installedSnapshot.also { installedSnapshot = null }

    @Synchronized fun find(uid: Int): ShizukuConfig.PackageEntry? = findLocked(uid)

    fun timedLease(uid: Int): TimedLease? = timedLeases[uid]

    fun activeLeases(): Map<Int, TimedLease> = HashMap(timedLeases)

    fun activeTimedExpiries(nowElapsed: ElapsedMs, nowWall: WallMs): Map<Int, Long> =
        timedLeases
            .filterValues { checkLease(it, nowElapsed, nowWall, bootId) == LeaseCheck.ACTIVE }
            .mapValues { (_, lease) -> lease.displayExpiry.value }

    @Synchronized
    fun setTimedGrant(uid: Int, packages: List<String>, lease: TimedLease, signer: SignerSha256): Boolean {
        if (!timedLeases.containsKey(uid) && timedLeases.size >= MAX_ACTIVE_LEASES) return false
        val entry = findLocked(uid) ?: ShizukuConfig.PackageEntry(uid, 0).also { entries += it }
        entry.flags = (entry.flags and PermissionFlags.MASK_PERMISSION.inv()) or PermissionFlags.ALLOWED
        entry.signerSha256 = signer.hex
        entry.timedDeadlineElapsedMs = lease.deadline.value
        entry.timedExpiresAtWallMs = lease.displayExpiry.value
        entry.timedBootId = lease.bootId.value
        val names = entry.packages ?: ArrayList<String>().also { entry.packages = it }
        packages.filterNot { it in names }.forEach { names += it }
        timedLeases[uid] = lease
        scheduleWriteLocked()
        return true
    }

    @Synchronized
    fun removeExpiredTimedGrant(uid: Int, nowElapsed: ElapsedMs, nowWall: WallMs): Boolean {
        val lease = timedLeases[uid] ?: return false
        if (checkLease(lease, nowElapsed, nowWall, bootId) != LeaseCheck.EXPIRED) return false
        val _ = timedLeases.remove(uid)
        findLocked(uid)?.let { entry ->
            val _ = clearTimedLeaseLocked(entry)
            entry.flags = entry.flags and PermissionFlags.MASK_PERMISSION.inv()
            entry.signerSha256 = null
        }
        scheduleWriteLocked()
        return true
    }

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

    @Synchronized
    fun setAccessPolicy(policy: AccessPolicy) {
        accessPolicy = policy
        config.accessPaused = policy.paused
        config.servedUserKinds = policy.served.map { it.wire }
        scheduleWriteLocked()
    }

    @Synchronized
    fun update(uid: Int, packages: List<String>, mask: Int, values: Int, signer: SignerSha256? = null) =
        updateLocked(uid, packages, mask, values, signer)

    private fun findLocked(uid: Int): ShizukuConfig.PackageEntry? = entries.firstOrNull { it.uid == uid }

    private fun updateLocked(uid: Int, packages: List<String>, mask: Int, values: Int, signer: SignerSha256? = null) {
        val touchingPermission = (mask and PermissionFlags.MASK_PERMISSION) != 0
        val granting = touchingPermission && PermissionFlags.grantOf(mask and values) == Allowed
        if (granting && signer == null) return

        val existing = findLocked(uid)
        val entry = existing ?: ShizukuConfig.PackageEntry(uid, mask and values).also { entries += it }
        var changed = existing == null
        val flags = (entry.flags and mask.inv()) or (mask and values)
        if (flags != entry.flags) {
            entry.flags = flags
            changed = true
        }
        if (touchingPermission) {
            val nextSigner = if (granting) signer?.hex else null
            if (entry.signerSha256 != nextSigner) {
                entry.signerSha256 = nextSigner
                changed = true
            }
            if (clearTimedLeaseLocked(entry)) {
                changed = true
            }
        }
        val names = entry.packages ?: ArrayList<String>().also { entry.packages = it }
        packages
            .filterNot { it in names }
            .forEach {
                names += it
                changed = true
            }
        if (changed) scheduleWriteLocked()
    }

    private fun clearTimedLeaseLocked(entry: ShizukuConfig.PackageEntry): Boolean {
        val removed = timedLeases.remove(entry.uid) != null
        val hadFields =
            entry.timedDeadlineElapsedMs != null || entry.timedExpiresAtWallMs != null || entry.timedBootId != null
        entry.timedDeadlineElapsedMs = null
        entry.timedExpiresAtWallMs = null
        entry.timedBootId = null
        return removed || hadFields
    }

    /** Persists any pending changes immediately before the server hands over to an upgraded process. */
    @Synchronized
    fun flush() {
        workerHandler.removeCallbacks(writeRunner)
        write(config)
    }

    private fun scheduleWriteLocked() {
        if (workerHandler.hasCallbacks(writeRunner)) return
        val _ = workerHandler.postDelayed(writeRunner, WRITE_DELAY_MS)
    }

    private companion object {
        val GSON_IN: Gson = GsonBuilder().create()
        val GSON_OUT: Gson = GsonBuilder().setVersion(ShizukuConfig.LATEST_VERSION.toDouble()).create()

        const val WRITE_DELAY_MS = 10 * 1000L

        const val PERMISSIONS = PackageManager.GET_PERMISSIONS.toLong()

        val CONFIG_FILE = File("/data/user_de/0/com.android.shell/shizuku.json")
        val ATOMIC_FILE = AtomicFile(CONFIG_FILE)

        fun load(): ShizukuConfig {
            val st =
                try {
                    Os.lstat(CONFIG_FILE.path)
                } catch (e: ErrnoException) {
                    if (e.errno == OsConstants.ENOENT) {
                        Log.event(ServerEvent.ConfigCreated)
                    } else {
                        Log.event(ServerEvent.ConfigUnreadable(e))
                    }
                    return ShizukuConfig()
                }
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
                ConfigFileCheck.Valid -> Unit
                ConfigFileCheck.NotRegularFile,
                is ConfigFileCheck.WrongOwner,
                is ConfigFileCheck.UnsafePermissions -> {
                    Log.event(ServerEvent.ConfigUnreadable(SecurityException("Rejected config file: $check")))
                    return ShizukuConfig()
                }
            }
            // Read the validated file directly instead of AtomicFile.openRead(), which may silently promote .bak.
            val stream =
                try {
                    FileInputStream(CONFIG_FILE)
                } catch (_: FileNotFoundException) {
                    Log.event(ServerEvent.ConfigCreated)
                    return ShizukuConfig()
                }
            val config =
                try {
                    GSON_IN.fromJson(InputStreamReader(stream), ShizukuConfig::class.java)
                } catch (
                    // Whatever is wrong with the file, the server starts with no saved permissions.
                    @Suppress("TooGenericExceptionCaught") tr: Throwable) {
                    Log.event(ServerEvent.ConfigUnreadable(tr))
                    null
                } finally {
                    // What was read is read; the stream only goes.
                    val _ = runCatching { stream.close() }
                }
            return config ?: ShizukuConfig()
        }

        fun write(config: ShizukuConfig) {
            synchronized(ATOMIC_FILE) {
                val stream =
                    try {
                        ATOMIC_FILE.startWrite()
                    } catch (e: IOException) {
                        Log.event(ServerEvent.ConfigWriteFailed(e))
                        return
                    }
                try {
                    Os.fchmod(stream.fd, CONFIG_FILE_MODE)
                    stream.write(GSON_OUT.toJson(config).toByteArray())
                    ATOMIC_FILE.finishWrite(stream)
                    Os.chmod(CONFIG_FILE.path, CONFIG_FILE_MODE)
                } catch (
                    // Any failure of the write leaves the old file in place.
                    @Suppress("TooGenericExceptionCaught") tr: Throwable) {
                    Log.event(ServerEvent.ConfigWriteFailed(tr))
                    ATOMIC_FILE.failWrite(stream)
                }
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
