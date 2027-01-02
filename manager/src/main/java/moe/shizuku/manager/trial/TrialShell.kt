package moe.shizuku.manager.trial

import java.time.ZoneId
import moe.shizuku.manager.accesslog.PhoneRecords
import moe.shizuku.manager.accesslog.Use
import moe.shizuku.manager.accesslog.opLines
import moe.shizuku.manager.accesslog.toUse
import moe.shizuku.manager.manage.APP_OPS_ANSWER
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.utils.Shell

/** What is not set is as Android has it for an app, which for each of these ops is `allow`. */
private const val UNSET = "allow"
private const val BLOCKED = "ignore"

/** The app ops of one app. Every call blocks. */
internal class TrialShell(private val shell: Shell) {
    /** Null when the phone did not say. */
    fun serverRun(): String? =
        shell.output("cat /proc/sys/kernel/random/boot_id; pidof shizuku_server")?.replace('\n', ' ')

    /** Null when the phone did not say. */
    fun modes(app: UserPackage): Set<OpWas>? =
        shell.output("dumpsys appops --package ${app.packageName}")?.let { parseModes(it, app) }

    /**
     * `ignore` and not `deny`: the app is told that there is nothing, which it has to cope with anyway. False when
     * Android left one of them as it was.
     */
    fun block(app: UserPackage): Boolean {
        val _ = shell.ok(BLOCKED_OPS.entries.joinToString("; ") { (op, of) -> command(app, op, of, BLOCKED) })
        return modes(app)?.all { it.mode == BLOCKED } == true
    }

    /** What somebody changed since is theirs. False when something of [before] is still blocked that was not. */
    fun putBack(app: UserPackage, before: Set<OpWas>): Boolean {
        val now = modes(app) ?: return false
        val changed = before.filter { was ->
            was.mode != BLOCKED && now.any { it.op == was.op && it.of == was.of && it.mode == BLOCKED }
        }
        if (changed.isEmpty()) return true
        val _ = shell.ok(changed.joinToString("; ") { command(app, it.op, it.of, it.mode) })
        val after = modes(app) ?: return false
        return changed.none { was -> after.any { it.op == was.op && it.of == was.of && it.mode == BLOCKED } }
    }

    fun uses(app: UserPackage): List<Use> {
        val zone = ZoneId.systemDefault()
        val ops = shell.output("dumpsys appops --package ${app.packageName}").orEmpty()
        val camera = shell.output("dumpsys media.camera | grep ' : REJECT '").orEmpty()
        return PhoneRecords.lastUses(ops, zone) +
            PhoneRecords.cameraUses(camera, zone, System.currentTimeMillis())
                .filter { it.packageName == app.packageName }
                .map { it.toUse(app.user, isInFront = true) }
    }

    private fun command(app: UserPackage, op: String, of: ModeOf, mode: String): String {
        val target = if (of == ModeOf.UID) "--uid ${app.packageName}" else app.packageName
        return "cmd appops set ${app.user.shellArg()} $target $op $mode"
    }
}

private val UID_MODE = Regex("([A-Z_]+): mode=(\\S+)")
private val PACKAGE_MODE = Regex("([A-Z_]+) \\(([a-z]+).*")

/** One for each of [BLOCKED_OPS], where what is not in [dump] is unset; null when that is no answer. */
internal fun parseModes(dump: String, app: UserPackage): Set<OpWas>? {
    if (APP_OPS_ANSWER !in dump) return null
    val found =
        opLines(dump)
            .filter { it.uid?.user == app.user }
            .mapNotNull { line ->
                val of = if (line.packageName == null) ModeOf.UID else ModeOf.PACKAGE
                val isOfApp = of == ModeOf.UID || line.packageName == app.packageName
                val match = (if (of == ModeOf.UID) UID_MODE else PACKAGE_MODE).matchEntire(line.text)
                match
                    ?.destructured
                    ?.takeIf { (op) -> isOfApp && BLOCKED_OPS[op] == of }
                    ?.let { (op, mode) -> op to mode }
            }
            .toMap()
    return BLOCKED_OPS.mapTo(mutableSetOf()) { (op, of) -> OpWas(op, of, found[op] ?: UNSET) }
}
