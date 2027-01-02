package moe.shizuku.manager.profiles

import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage

/** The phone's own user is always there, and always has this number. */
private val PERSONAL_SIDE = NumberedUser(PERSONAL, 0)

/** One side's copy of an app. */
data class SideCopy(val side: NumberedUser, val packageName: String) {
    val app: UserPackage
        get() = UserPackage(side.id, packageName)

    /** Read back by [parse]. */
    override fun toString(): String = "$side:$packageName"

    companion object {
        fun parse(text: String): SideCopy? {
            val packageName = text.substringAfterLast(':', "").ifEmpty { null } ?: return null
            return NumberedUser.parse(text.substringBeforeLast(':'))?.let { SideCopy(it, packageName) }
        }
    }
}

/** An extension that wants the personal copy and this [work] copy of an app to act on each other's side. */
data class AskedConnection(val extension: ExtensionId, val work: SideCopy) {
    val copies: Set<SideCopy>
        get() = setOf(work.copy(side = PERSONAL_SIDE), work)

    /** Read back by [parse]. */
    override fun toString(): String = "${extension.value} $work"

    companion object {
        fun parse(text: String): AskedConnection? {
            val extension = ExtensionId.parse(text.substringBefore(' ')) ?: return null
            return SideCopy.parse(text.substringAfter(' '))?.let { AskedConnection(extension, it) }
        }
    }
}

/** What became of a connection that an extension took back. */
enum class Disconnected {
    ENDED,
    NOT_YET,
    WANTED_BY_ANOTHER,
}

/** The connections that extensions want, and the copies that may act on the other side because of them. */
data class AppConnections(val asked: Set<AskedConnection> = emptySet(), val applied: Set<SideCopy> = emptySet()) {
    private val wanted = asked.flatMapTo(mutableSetOf()) { it.copies }

    /** To be recorded before the phone changes. What something else [allowed] is not the extension's to end. */
    fun with(one: AskedConnection, allowed: Set<UserPackage>): AppConnections =
        copy(asked = asked + one, applied = applied + one.copies.filterNot { it.app in allowed })

    /**
     * Its copies count as applied until they have ended, also when something else had allowed them. Nothing ends while
     * another extension wants it.
     */
    fun without(one: AskedConnection): AppConnections {
        val left = asked - one
        return if (left.any { it.work == one.work }) copy(asked = left)
        else copy(asked = left, applied = applied + one.copies)
    }

    /** After the phone did not take all of what these record beyond [before]: what it took has to end. */
    fun refused(before: AppConnections): AppConnections = copy(asked = before.asked)

    /** Work copies can be removed without kirizuku, and then their apps are not listed any more. */
    fun withoutUninstalled(installed: Map<UserId, Set<String>>): AppConnections = only {
        installed[it.work.side.id]?.contains(it.work.packageName) != false
    }

    fun only(kept: (AskedConnection) -> Boolean): AppConnections = copy(asked = asked.filterTo(mutableSetOf(), kept))

    /** The copies to take back. Those of a deleted profile went with it. */
    fun ending(isThere: (NumberedUser) -> Boolean): Set<SideCopy> =
        (applied - wanted).filterTo(mutableSetOf()) { it.side == PERSONAL_SIDE || isThere(it.side) }

    /** Once all but [left] of what was to end has ended. */
    fun ended(left: Set<SideCopy> = emptySet()): AppConnections = copy(applied = applied intersect (wanted + left))

    fun stateOf(taken: AskedConnection): Disconnected =
        when {
            asked.any { it.work == taken.work } -> Disconnected.WANTED_BY_ANOTHER
            taken.copies.any { it in applied && it !in wanted } -> Disconnected.NOT_YET
            else -> Disconnected.ENDED
        }
}
