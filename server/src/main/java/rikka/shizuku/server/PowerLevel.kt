package rikka.shizuku.server

/** What a server can do, and so what a saved permission allows: each server asks only for its own. */
enum class PowerLevel(val wire: String) {
    ADB("adb"),
    ROOT("root");

    companion object {
        fun fromWire(wire: String?): PowerLevel? = entries.firstOrNull { it.wire == wire }
    }
}

/** What a server has and how it came to have it. */
enum class ServerPower(val wire: String, val level: PowerLevel) {
    ADB("adb", PowerLevel.ADB),
    ROOT("root", PowerLevel.ROOT),

    /** Started by root, whose powers it gave up for the shell's. */
    ROOT_DROPPED("root_dropped", PowerLevel.ADB);

    companion object {
        /** Set by the starter on a server that root started. */
        const val STARTED_BY = "kirizuku.started.by"
        private const val ROOT_UID = 0

        fun of(uid: Int, startedBy: String?): ServerPower =
            if (uid == ROOT_UID) ROOT else if (startedBy == "root") ROOT_DROPPED else ADB

        fun fromWire(wire: String?): ServerPower? = entries.firstOrNull { it.wire == wire }
    }
}

enum class RootAtStart {
    STANDS,

    /** Not for this server, and still there for the next one while nothing is decided over ADB. */
    HELD_BACK,
    TAKEN_AWAY,
}

/** What was decided for one app at each level; [root] is null for a server that does not know. */
data class LevelDecisions(val adb: Decision, val root: Decision?) {
    operator fun get(level: PowerLevel): Decision? = if (level == PowerLevel.ADB) adb else root

    /**
     * What a server that runs as root starts with of [root]. What may not use ADB may not use root, which a server over
     * ADB could not write down. Root for a time stands by itself. Without [isAdbKnown] nobody took anything away.
     * Without [isWhoLostRootKnown] it may have been this app: root for a time, which is soon over anyway, then ends.
     */
    fun rootAtStart(isAdbKnown: Boolean, isWhoLostRootKnown: Boolean): RootAtStart =
        when {
            root?.isGrant() != true -> STANDS
            !isWhoLostRootKnown -> if (root is Decision.Timed) TAKEN_AWAY else HELD_BACK
            root is Decision.Timed || adb is Decision.Allowed -> STANDS
            isAdbKnown -> TAKEN_AWAY
            else -> HELD_BACK
        }

    /**
     * With [decision] made for good at [level]. Root can do all that ADB can: allowing root allows ADB, which for a
     * time is not enough, and what may not use ADB may not use root.
     */
    fun decided(level: PowerLevel, decision: Decision): LevelDecisions =
        when {
            level == PowerLevel.ROOT && decision is Decision.Allowed ->
                LevelDecisions(adb = if (adb.isForTheSame(decision)) adb else decision, root = decision)
            level == PowerLevel.ROOT -> copy(root = decision)
            decision is Decision.Allowed -> copy(adb = decision)
            else -> LevelDecisions(adb = decision, root = if (root?.isGrant() == true) Decision.Undecided else root)
        }

    /**
     * The other level than [level], when it is to be saved too now that it is [after]. Root that is held back shows as
     * undecided here while its record still allows it: a decision about ADB ends that, or root would come back unasked.
     */
    fun following(level: PowerLevel, after: LevelDecisions, isRootHeldBack: Boolean): PowerLevel? =
        PowerLevel.entries
            .first { it != level }
            .takeIf { after[it] != this[it] || (it == PowerLevel.ROOT && isRootHeldBack) }
}

/**
 * Whether this allows for good the app that [other] does: one whose signing key changed since is void at the next
 * start.
 */
internal fun Decision.isForTheSame(other: Decision.Allowed): Boolean =
    this is Decision.Allowed && (signer == null || signer == other.signer)

/**
 * Whether what an app runs on a server at [own] ends when its permission is taken away at [level]. Not by what was
 * saved: a permission given only once is not.
 */
fun endsWork(level: PowerLevel, own: PowerLevel): Boolean = level == own || level == PowerLevel.ADB

internal fun Decision.isGrant(): Boolean =
    when (this) {
        Decision.Undecided,
        Decision.Denied -> false
        is Decision.Allowed,
        is Decision.Timed -> true
    }
