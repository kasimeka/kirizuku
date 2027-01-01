package moe.shizuku.manager.toolbox.autostart

import moe.shizuku.manager.manage.AppOps
import moe.shizuku.manager.manage.gate.BlockedGates
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.users.Users
import moe.shizuku.manager.utils.Shell
import moe.shizuku.manager.utils.ShizukuShell

/**
 * The whole autostart list as one switch: on means its apps are denied the op, off means every one of them is allowed
 * again and the list is kept for when it goes back on. The screen, a tile and a widget all work this one switch.
 */
object AutoStartGate {

    /** The key the gate's own record is kept under, which is the feature's name. */
    private const val KEY = "AUTOSTART"

    /** The op behind autostart: the blunter half of RUN_IN_BACKGROUND. */
    const val OP = "RUN_ANY_IN_BACKGROUND"

    fun isOn(): Boolean = BlockedGates.isEnabled(KEY)

    /** Whether [isOn] depends on what is stored under [name]. */
    internal fun isStoredUnder(name: String): Boolean = BlockedGates.isStoredUnder(KEY, name)

    /** [users] are asked for only when the gate goes off, which is when the denied copies are read. */
    fun setOn(
        on: Boolean,
        shell: Shell = ShizukuShell,
        users: () -> Collection<UserId> = { Users.all().map { it.id } },
    ): Boolean =
        BlockedGates.set(KEY, on, { readBlocked(users(), shell) }) { app, block ->
            AppOps.setOpBlocked(app, OP, block, shell)
        }

    /** The user's own choice for one app, on the platform. */
    fun choose(app: UserPackage, block: Boolean): Boolean =
        BlockedGates.settle(KEY, app, block) { AppOps.setOpBlocked(app, OP, block) }

    /** Null without an answer, which an empty list would hide. */
    private fun readBlocked(users: Collection<UserId>, shell: Shell): Set<UserPackage>? =
        if (shell.ok("cmd appops query-op $OP deny")) AppOps.readOpDeniedInstalled(OP, users, shell) else null
}
