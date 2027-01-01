package rikka.shizuku.server

import rikka.shizuku.protocol.PermissionFlags

/** An app as a decision about it names it: [signer] is null for one that allows nothing. */
internal data class DecidedApp(val uid: Int, val packages: List<String>, val signer: SignerSha256?)

/** The saved permissions of the running server: those for ADB, and for a root server those for root too. */
internal class SavedPermissions(managerPackage: String?, ownLevel: PowerLevel, apps: InstalledApps) {
    val adb = ShizukuConfigManager(managerPackage, PowerLevel.ADB, apps)
    private val root =
        if (ownLevel == PowerLevel.ROOT) ShizukuConfigManager(managerPackage, PowerLevel.ROOT, apps) else null

    init {
        // Before anybody is served.
        val isWhoLostRootKnown = root?.let(::takeRevoked) ?: true
        root?.decided()?.keys?.forEach { uid ->
            val atStart: RootAtStart = if (isWhoLostRootKnown) decisions(uid).rootAtStart(adb.isKnown) else HELD_BACK
            when (atStart) {
                STANDS -> Unit
                HELD_BACK -> root.holdBack(uid)
                TAKEN_AWAY -> root.update(uid, emptyList(), PermissionFlags.MASK_PERMISSION, 0)
            }
        }
    }

    /** Whether it is known who lost root. */
    private fun takeRevoked(root: ShizukuConfigManager): Boolean {
        val lost = RevokedRoot.read()
        lost.orEmpty().forEach { root.update(it, emptyList(), PermissionFlags.MASK_PERMISSION, 0) }
        root.flush()
        // A file that could not be read or written may still allow them, for the next start.
        if (lost != null && root.isKnown && root.isSaved) RevokedRoot.forget()
        return lost != null
    }

    /** Those that the server goes by. */
    val own: ShizukuConfigManager = root ?: adb

    /**
     * Who may use the server holds for both levels, and is kept with each: a process of the shell's can write ADB's
     * file, and would end a pause for the next server that runs as root. Read on every call, so kept as a value.
     */
    @Volatile
    var accessPolicy: AccessPolicy = root?.accessPolicyWith(adb.accessPolicy) ?: adb.accessPolicy
        private set

    fun setAccessPolicy(policy: AccessPolicy) {
        listOfNotNull(adb, root).forEach { it.setAccessPolicy(policy) }
        accessPolicy = policy
    }

    /** Null for root without root: that server can neither read nor change it. */
    fun at(level: PowerLevel): ShizukuConfigManager? = if (level == PowerLevel.ADB) adb else root

    /** Whether something was decided for [packageName], which has [uid], at either level. */
    fun names(uid: Int, packageName: String): Boolean =
        listOfNotNull(adb, root).any {
            val entry = it.find(uid)
            entry != null && packageName in entry.packages && entry.decision != Decision.Undecided
        }

    /**
     * Saves what was decided at [level], and at the other one what follows from it. The levels whose permission was
     * decided so, [level] always when [mask] is about the permission.
     *
     * One at a time: of a yes to root and a no to ADB at once, root without ADB could be left.
     */
    @Synchronized
    fun decide(level: PowerLevel, app: DecidedApp, mask: Int, value: Int): Set<PowerLevel> {
        val (uid, packages, signer) = app
        val before = decisions(uid)
        val isRootHeldBack = root?.isHeldBack(uid) == true
        val own = checkNotNull(at(level)) { "this server has no permissions for $level" }
        own.update(uid, packages, mask, value, signer)
        if (mask and PermissionFlags.MASK_PERMISSION == 0) return emptySet()
        val after = before.decided(level, own.decisionOf(uid))
        val following = before.following(level, after, isRootHeldBack)
        following?.let {
            at(it)?.update(uid, packages, PermissionFlags.MASK_PERMISSION, after[it]?.flags ?: 0, signer)
        }
        return setOfNotNull(level, following)
    }

    private fun decisions(uid: Int) = LevelDecisions(adb.decisionOf(uid), root?.decisionOf(uid))

    fun flush() {
        adb.flush()
        root?.flush()
    }

    val isSaved: Boolean
        get() = adb.isSaved && root?.isSaved != false
}
