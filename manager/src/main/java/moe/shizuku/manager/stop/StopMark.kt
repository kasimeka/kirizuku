package moe.shizuku.manager.stop

import rikka.shizuku.server.BootId
import rikka.shizuku.server.LastStop

/** How far the user stopped kirizuku, which decides what may run by itself. Of two stops the later entry holds. */
enum class StopMark(val stored: String) {
    NONE("none"),

    /** Shizuku and what needs it, until the next start, or a restart of the phone with Start on boot on. */
    STOP("stop"),

    /** The same until the next start only: what Harakiri in the kirizuku of another user leaves here. */
    STOP_UNTIL_START("stop_until_start"),

    /** Everything, until the next start. */
    HARAKIRI("harakiri");

    companion object {
        /** [wasStopped] is what versions before the marks stored. */
        internal fun fromStored(value: String?, wasStopped: Boolean): StopMark =
            entries.firstOrNull { it.stored == value } ?: if (wasStopped) STOP else NONE
    }
}

/** A real restart of the phone, not the boot broadcast that Android sends an app opened after a force-stop. */
internal fun StopMark.afterBoot(startsOnBoot: Boolean): StopMark =
    if (this == StopMark.STOP && startsOnBoot) StopMark.NONE else this

/** There is one server for the phone, and every user has a kirizuku of their own with its own mark. */
internal fun StopMark.stoppedElsewhere(isUntilStart: Boolean): StopMark =
    maxOf(this, if (isUntilStart) StopMark.STOP_UNTIL_START else StopMark.STOP)

/** For one that could not be told of [stop], as this user was not running: it holds as if it had been. */
internal fun StopMark.stoppedWhileAway(stop: LastStop, bootId: BootId?, userId: Int, startsOnBoot: Boolean): StopMark {
    if (stop.stoppedBy == userId) return this
    val told = stoppedElsewhere(stop.isUntilStart)
    return if (stop.bootId == bootId) told else told.afterBoot(startsOnBoot)
}

/** For a stop that did not happen after it had [set] its mark: whatever came meanwhile stays. */
internal fun StopMark.takenBack(set: StopMark, before: StopMark): StopMark = if (this == set) before else this

/** What kirizuku keeps running in the background. Each part asks [mayRun] before it starts, whoever starts it. */
enum class BackgroundPart(private val needsServer: Boolean) {
    WATCHDOG(needsServer = true),

    /** Forced rotation and force dark too. */
    HIDING_WATCH(needsServer = true),
    SHORTCUTS(needsServer = true),
    APP_WATCH(needsServer = true),
    SETTINGS_WATCH(needsServer = true),
    ACCESS_LOG(needsServer = true),
    TRIAL(needsServer = true),

    /** Put back on at a boot for the start that follows. */
    DEBUG_SWITCHES(needsServer = true),

    /** A start of Shizuku that nobody asked for. */
    START(needsServer = true),
    ACCESSIBILITY_LOCK(needsServer = false),
    /** Puts the mode back through the server's shell. */
    SOUND_LOCK(needsServer = true),
    /** Its notification is the way out, also when Shizuku is down. */
    LOCKDOWN(needsServer = false),
    UPDATE_CHECK(needsServer = false);

    fun mayRun(mark: StopMark): Boolean =
        when (mark) {
            NONE -> true
            STOP,
            STOP_UNTIL_START -> !needsServer
            HARAKIRI -> false
        }
}
