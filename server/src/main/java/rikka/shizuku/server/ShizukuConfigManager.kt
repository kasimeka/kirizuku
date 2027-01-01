package rikka.shizuku.server

import android.content.pm.PackageInfo
import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import kirizuku.log.Log
import kirizuku.log.ServerEvent
import rikka.hidden.compat.PackageManagerApis
import rikka.shizuku.protocol.Grant
import rikka.shizuku.protocol.PermissionFlags
import rikka.shizuku.server.ktx.workerHandler
import rikka.shizuku.server.util.Android17Compat

/**
 * The saved permissions of one level: read and cleaned up once at the start, against the apps installed then, and
 * written a while after each change.
 */
internal class ShizukuConfigManager(managerPackage: String?, val level: PowerLevel, apps: InstalledApps) {

    private val file = ConfigFile(level)
    private val loaded = file.load()
    private val config = loaded ?: ShizukuConfig()

    /** Whether the file said who is allowed; one that could not be read did not. */
    val isKnown: Boolean = loaded != null

    /** By uid. Of two for one uid in the file, the first counts. */
    private val entries: MutableMap<Int, ShizukuConfig.PackageEntry> =
        config.packages.asReversed().associateByTo(LinkedHashMap()) { it.uid }

    /** Uids whose record stands in the file and does not count for this server, until something is decided anew. */
    private val heldBack = mutableSetOf<Int>()

    private val writeRunner = Runnable { flush() }

    /** Changed since the file was written. */
    private var isDirty = false

    val isSaved: Boolean
        @Synchronized get() = !isDirty

    /** Per-boot kernel UUID; changes on every reboot so persisted timed leases fail closed across reboots. */
    val bootId: BootId? = readKernelBootId()

    private val timedLeases = ConcurrentHashMap<Int, TimedLease>()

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

    /** [accessPolicy], where the file names no kinds of users together with those of [other]. */
    fun accessPolicyWith(other: AccessPolicy): AccessPolicy =
        other.and(if (hasChosenUsers) accessPolicy else accessPolicy.copy(served = other.served))

    init {
        var changed = entries.size < config.packages.size

        val installed = apps.byUser

        // A list from before a user's first unlock is not trusted to be whole: an app missing from it would lose its
        // grant. Those users are cleaned up by the next start.
        val believable = LinkedHashMap<Int, Boolean>()
        for (entry in entries.values.toList()) {
            val entryUser = Uids.userId(entry.uid)
            val believed =
                believable.getOrPut(entryUser) {
                    apps.wasUnlocked(entryUser).also {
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
                entries[entry.uid] = entry.copy(decision = decisionAfterGrant(isPlatformGranted(entry.uid)))
                changed = true
            }
        }

        val permissionTrusted =
            level == PowerLevel.ADB &&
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

        // A file that could not be read stays until something is decided: it may still say more than is known here.
        if (changed && isKnown) scheduleWriteLocked()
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
            val saved =
                checkAppGrant(pinned, resolveUidSigner(entry.uid, entry.packages)) { isPlatformGranted(entry.uid) }
        ) {
            SavedGrant.Holds,
            SavedGrant.Unknown -> entry
            is SavedGrant.Adopt -> entry.copy(decision = Decision.Allowed(saved.signer))
            SavedGrant.TakenBack -> entry.copy(decision = Decision.Undecided)
            SavedGrant.Void -> {
                if (level == PowerLevel.ADB)
                    entry.packages.forEach {
                        val _ =
                            Android17Compat.revokeRuntimePermission(
                                it,
                                ServerConstants.PERMISSION,
                                Uids.userId(entry.uid),
                            )
                    }
                entry.copy(decision = decisionAfterGrant(isPlatformGranted(entry.uid)))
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

        return when (isPlatformGranted(uid)) {
            true -> {
                val signer = resolvePackageSigner(pi.packageName, Uids.userId(uid))
                signer != null &&
                    change(uid) {
                        it.copy(
                            packages = (it.packages + pi.packageName).distinct(),
                            decision = adoptedDecision(it.decision, signer) ?: return false,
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

    /**
     * Whether the platform holds the API permission granted to [uid] now; null when it cannot be told. That permission
     * stands for ADB: it says nothing about root.
     */
    fun isPlatformGranted(uid: Int): Boolean? = if (level == PowerLevel.ADB) isApiGranted(uid) else false

    /** Every app that something was decided about for good, and what. */
    @Synchronized
    fun decided(): Map<Int, Grant> =
        entries.keys.mapNotNull { uid -> find(uid)?.grantForGood?.let { uid to it } }.toMap()

    @Synchronized fun uids(): Set<Int> = entries.keys.toSet()

    @Synchronized fun decisionOf(uid: Int): Decision = find(uid)?.decision ?: Decision.Undecided

    @Synchronized fun find(uid: Int): ShizukuConfig.PackageEntry? = entries[uid]?.takeIf { uid !in heldBack }

    @Synchronized
    fun holdBack(uid: Int) {
        val _ = heldBack.add(uid)
    }

    @Synchronized fun isHeldBack(uid: Int): Boolean = uid in heldBack

    fun timedLease(uid: Int): TimedLease? = timedLeases[uid]

    fun activeLeases(): Map<Int, TimedLease> = HashMap(timedLeases)

    fun activeTimedExpiries(nowElapsed: ElapsedMs, nowWall: WallMs): Map<Int, Long> =
        timedLeases
            .filterValues { checkLease(it, nowElapsed, nowWall, bootId) == LeaseCheck.ACTIVE }
            .mapValues { (_, lease) -> lease.displayExpiry.value }

    @Synchronized
    fun setTimedGrant(uid: Int, packages: List<String>, lease: TimedLease, signer: SignerSha256): Boolean {
        if (!timedLeases.containsKey(uid) && timedLeases.size >= MAX_ACTIVE_LEASES) return false
        val _ = heldBack.remove(uid)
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
        entries[uid]?.let { entries[uid] = it.copy(decision = decisionAfterGrant(isPlatformGranted(uid))) }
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
        if (mask and PermissionFlags.MASK_PERMISSION != 0) {
            val _ = heldBack.remove(uid)
        }
        val before = entries[uid]?.decision ?: Decision.Undecided
        if (!change(uid) { it.changed(packages, mask, values, signer) }) return
        if (entries[uid]?.decision != before) writeSoonLocked() else scheduleWriteLocked()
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

    /** Writes what changed. In one piece with the reading of it: an older state would overwrite a newer one. */
    @Synchronized
    fun flush() {
        workerHandler.removeCallbacks(writeRunner)
        if (isDirty) isDirty = !file.write(snapshot())
    }

    private fun scheduleWriteLocked() {
        isDirty = true
        if (workerHandler.hasCallbacks(writeRunner)) return
        val _ = workerHandler.postDelayed(writeRunner, WRITE_DELAY_MS)
    }

    /** What the user decided is not left to a server that may be stopped or killed first. */
    private fun writeSoonLocked() {
        isDirty = true
        workerHandler.removeCallbacks(writeRunner)
        val _ = workerHandler.post(writeRunner)
    }

    private companion object {
        const val WRITE_DELAY_MS = 10 * 1000L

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
