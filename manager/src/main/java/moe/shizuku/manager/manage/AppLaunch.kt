package moe.shizuku.manager.manage

import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.utils.Shell
import moe.shizuku.manager.utils.ShizukuShell

internal object AppLaunch {
    /** Brings [app] to the front as its icon would. */
    fun open(app: UserPackage, shell: Shell = ShizukuShell): Boolean {
        val found =
            shell.output(
                "cmd package resolve-activity --brief ${app.user.shellArg()} " +
                    "-a android.intent.action.MAIN -c android.intent.category.LAUNCHER ${app.packageName}"
            )
        val component = found.orEmpty().lines().lastOrNull { it.trim().startsWith("${app.packageName}/") }?.trim()
        return component != null &&
            shell.ok(
                "am start ${app.user.shellArg()} -a android.intent.action.MAIN " +
                    "-c android.intent.category.LAUNCHER -f $FLAG_NEW_TASK_RESET -n '$component'"
            )
    }

    /** NEW_TASK and RESET_TASK_IF_NEEDED, as a launcher starts an app that may be open. */
    private const val FLAG_NEW_TASK_RESET = "0x10200000"
}
