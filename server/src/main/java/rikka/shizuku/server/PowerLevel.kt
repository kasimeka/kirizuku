package rikka.shizuku.server

import rikka.shizuku.protocol.Grant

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

/** What was decided for one app at each level. */
data class LevelGrants(val adb: Grant?, val root: Grant?) {
    operator fun get(level: PowerLevel): Grant? = if (level == PowerLevel.ADB) adb else root

    /** Root can do all that ADB can: allowing root allows ADB, and what may not use ADB may not use root. */
    fun decided(level: PowerLevel, grant: Grant?): LevelGrants =
        when {
            level == PowerLevel.ROOT && grant == Allowed -> LevelGrants(Allowed, Allowed)
            level == PowerLevel.ROOT -> copy(root = grant)
            grant == Allowed -> copy(adb = grant)
            else -> LevelGrants(adb = grant, root = root.takeUnless { it == Allowed })
        }
}
