package moe.shizuku.manager.manage

import android.content.Context
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.users.Users
import moe.shizuku.manager.utils.Shell
import moe.shizuku.manager.utils.ShizukuShell

/** In each answer of `dumpsys appops`, before which Android 15 writes "Current" and Android 17 does not. */
internal const val APP_OPS_ANSWER = "AppOps Service state:"

/** Through `cmd appops`; every write is read back, as it exits 0 even for an op nobody may change. */
object AppOps {

    /** Curated [APP_OPS] first, then every other op the platform reports (#147). */
    internal fun readOps(context: Context, app: UserPackage, shell: Shell = ShizukuShell): List<AppOp> {
        val target = app.shellArgs()
        val modes = parseOpModes(shell.output("cmd appops get $target") ?: shell.output("appops get $target"))

        // A curated op the platform did not print is shown at its default.
        val described = APP_OPS.map { choice ->
            AppOp(
                choice.name,
                context.getString(choice.label),
                context.getString(choice.note),
                modes[choice.name] ?: DEFAULT,
            )
        }

        val describedNames = described.mapTo(HashSet()) { it.name }
        val rest =
            modes.entries
                .filterNot { it.key in describedNames }
                .sortedBy { it.key }
                .map { (name, mode) -> AppOp(name, prettyOpName(name), null, mode) }

        return described + rest
    }

    /** Lines are `OP: mode` or `OP: mode; telemetry=...`, the first of a block possibly after `Uid mode:`. */
    internal fun parseOpModes(output: String?): LinkedHashMap<String, OpMode> {
        val modes = LinkedHashMap<String, OpMode>()
        output?.lineSequence()?.forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return@forEach

            val fields = trimmed.split(':')
            if (fields.size < 2) return@forEach
            val op = fields[fields.size - 2].trim()
            if (!isOpName(op)) return@forEach

            modes[op] = OpMode.from(fields.last().trim().substringBefore(';').trim().substringBefore(' '))
        }
        return modes
    }

    /** READ_HEART_RATE -> "Read heart rate". */
    internal fun prettyOpName(name: String): String {
        if (!isOpName(name)) return name

        val words = name.split('_').filter { it.isNotEmpty() }
        if (words.isEmpty()) return name
        return words.joinToString(" ") { it.lowercase() }.replaceFirstChar { it.titlecase() }
    }

    private fun isOpName(text: String): Boolean =
        text.isNotEmpty() && text.all { it.isUpperCase() || it == '_' || it.isDigit() }

    private fun readOp(app: UserPackage, op: String, shell: Shell): OpMode {
        val output = shell.output("cmd appops get ${app.shellArgs()} $op") ?: return DEFAULT
        val line = output.lineSequence().lastOrNull { it.isNotBlank() } ?: return DEFAULT
        val value = line.substringAfterLast(':').trim().substringBefore(';').trim().substringBefore(' ')
        return OpMode.from(value)
    }

    /** `set [--user <USER_ID>] <PACKAGE> <OP> <MODE>`; without the user it acts in the foreground user. */
    fun setOp(app: UserPackage, op: String, mode: OpMode, shell: Shell = ShizukuShell): Boolean {
        shell.ok("cmd appops set ${app.shellArgs()} $op ${mode.id}")
        return readOp(app, op, shell) == mode
    }

    /** One command for all of [apps], then one that reads them back. An app that is absent has the default mode. */
    fun setOpModes(
        op: String,
        apps: Collection<UserPackage>,
        mode: OpMode,
        shell: Shell = ShizukuShell,
    ): Map<UserPackage, OpMode> {
        val _ = shell.ok(apps.joinToString("; ") { "cmd appops set ${it.shellArgs()} $op ${mode.id}" })
        return readOpModes(op, apps, shell)
    }

    fun setOpBlocked(
        app: UserPackage,
        op: String,
        blocked: Boolean,
        shell: Shell = ShizukuShell,
    ): Boolean = setOp(app, op, if (blocked) DENY else ALLOW, shell)

    /** Every user's at once: `query-op` reads `--user` and then ignores it, and prints bare package names. */
    private fun readOpDenied(op: String, shell: Shell): Set<String> =
        parseOpDenied(shell.output("cmd appops query-op $op deny"))

    /** [sure] needs no more asking; each of [toAsk] shares its package with another user's copy. */
    internal data class DeniedCopies(val sure: Set<UserPackage>, val toAsk: Set<UserPackage>)

    /**
     * Which copies the bare names of [denied] stand for: a name installed in one user only is that user's copy, and a
     * name installed in several has to be asked of each.
     */
    internal fun deniedCopies(denied: Set<String>, installed: Map<UserId, Set<String>>): DeniedCopies {
        val copies = installed.flatMap { (user, packages) -> (packages intersect denied).map { UserPackage(user, it) } }
        val shared = copies.groupingBy { it.packageName }.eachCount().filterValues { it > 1 }.keys
        val (toAsk, sure) = copies.partition { it.packageName in shared }
        return DeniedCopies(sure.toSet(), toAsk.toSet())
    }

    /** An unknown op makes `query-op` print an error, which must not count as a package. */
    internal fun parseOpDenied(output: String?): Set<String> =
        output
            ?.lineSequence()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() && it.none { c -> c.isWhitespace() } && !it.startsWith("-") }
            ?.toSet() ?: emptySet()

    private fun installedPackageNames(user: UserId, shell: Shell): Set<String> =
        shell
            .output("pm list packages ${user.shellArg()}")
            ?.lineSequence()
            ?.map { it.trim().removePrefix("package:") }
            ?.filter { it.isNotEmpty() }
            ?.toSet() ?: emptySet()

    /** Op records outlive uninstalls, so counts are limited to installed copies. */
    fun readOpDeniedInstalled(
        op: String,
        users: Collection<UserId> = Users.all().map { it.id },
        shell: Shell = ShizukuShell,
    ): Set<UserPackage> {
        val denied = readOpDenied(op, shell)
        if (denied.isEmpty()) return emptySet()
        val copies = deniedCopies(denied, users.associateWith { installedPackageNames(it, shell) })
        return copies.sure + copies.toAsk.filter { readOp(it, op, shell) == DENY }
    }

    /**
     * Reads every non-default mode for [op] across [installed] via three `query-op` calls; copies sharing a package
     * name across users are queried individually.
     */
    private val uidHeader = Regex("""^\s*Uid (?:u(\d+)[as]\d+|(\d+)):""")
    private val packageHeader = Regex("""^\s*Package ([^\s:]+):""")
    private const val PER_USER_RANGE = 100_000

    /** Parses `dumpsys appops --op <op>` into per-user non-default modes in one pass. */
    internal fun parseOpDump(
        output: String?,
        op: String,
        installed: Set<UserPackage>,
    ): Map<UserPackage, OpMode> {
        if (output.isNullOrEmpty() || installed.isEmpty()) return emptyMap()
        val modesById = OpMode.entries.filterNot { it == OpMode.DEFAULT }.associateBy { it.id }
        val opPrefix = "$op ("
        val result = HashMap<UserPackage, OpMode>()
        var currentUser: UserId? = null
        var currentPkg: String? = null
        output.lineSequence().forEach { line ->
            val uidMatch = uidHeader.find(line)
            if (uidMatch != null) {
                val userNum =
                    uidMatch.groupValues[1].toIntOrNull() ?: uidMatch.groupValues[2].toIntOrNull()?.div(PER_USER_RANGE)
                currentUser = userNum?.let(::UserId)
                currentPkg = null
                return@forEach
            }
            val pkgMatch = packageHeader.find(line)
            if (pkgMatch != null) {
                currentPkg = pkgMatch.groupValues[1]
                return@forEach
            }
            val trimmed = line.trimStart()
            if (trimmed.startsWith(opPrefix)) {
                val user = currentUser ?: return@forEach
                val pkg = currentPkg ?: return@forEach
                val key = UserPackage(user, pkg)
                if (key !in installed) return@forEach
                val modeId = trimmed.substring(opPrefix.length).substringBefore(')')
                val mode = modesById[modeId] ?: return@forEach
                result[key] = mode
            }
        }
        return result
    }

    fun readOpModes(
        op: String,
        installed: Collection<UserPackage>,
        shell: Shell = ShizukuShell,
    ): Map<UserPackage, OpMode> {
        if (installed.isEmpty()) return emptyMap()
        val installedSet = installed.toSet()
        val dump = shell.output("dumpsys appops --op $op")
        if (dump != null && APP_OPS_ANSWER in dump) {
            return parseOpDump(dump, op, installedSet)
        }
        val byUser = installed.groupBy({ it.user }, { it.packageName }).mapValues { it.value.toSet() }
        val result = HashMap<UserPackage, OpMode>()
        val sharedToAsk = HashSet<UserPackage>()
        val modes = OpMode.entries.filterNot { it == OpMode.DEFAULT }.reversed()
        for (mode in modes) {
            val hits = parseOpDenied(shell.output("cmd appops query-op $op ${mode.id}"))
            if (hits.isEmpty()) continue
            val copies = deniedCopies(hits, byUser)
            copies.sure.forEach { result.putIfAbsent(it, mode) }
            sharedToAsk += copies.toAsk
        }
        sharedToAsk.forEach { copy ->
            val mode = readOp(copy, op, shell)
            if (mode != OpMode.DEFAULT) result[copy] = mode
        }
        return result
    }
}
