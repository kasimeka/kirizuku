package moe.shizuku.manager.toolbox.shell

import android.content.Context
import android.content.pm.PackageManager
import moe.shizuku.manager.users.UserApps
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.sharedApps

enum class SuggestionKind {
    /** A command name: `du` offers `dumpsys`, `dumpstate`. */
    COMMAND,

    /** A package name: `com.fo` offers the apps that start with it. */
    PACKAGE,

    /** A permission: `android.permission.C` offers CAMERA and the rest. */
    PERMISSION,
}

data class ShellSuggestion(
    val label: String,
    val detail: String,
    val insert: String,
    val kind: SuggestionKind,
)

data class SuggestionSource(
    val packages: List<Pair<String, String>>,
    val permissions: List<String>,
)

/**
 * The token's shape decides its kind (dotted `android...` a permission, other dotted a package, else a command), not a
 * table of what each command takes, which would go stale.
 */
object ShellSuggestions {

    private const val ANDROID_NAMESPACE = "android"
    private const val SUBCOMMANDS = "shell exec-out"
    private const val LIMIT = 12

    /** `adb shell ls` typed out of habit. */
    fun withoutAdbPrefix(input: String): String? {
        val trimmed = input.trim()
        return when {
            trimmed == "shell" || trimmed.startsWith("shell ") -> trimmed.removePrefix("shell").trimStart()
            trimmed.startsWith("adb ") -> withoutAdbSubcommand(trimmed.removePrefix("adb ").trimStart())
            else -> null
        }
    }

    private fun withoutAdbSubcommand(rest: String): String {
        val sub = rest.substringBefore(' ')
        // `adb reboot` is `reboot` here; host-only ones are answered earlier by ShellHostCommands.
        return if (sub in SUBCOMMANDS) rest.removePrefix(sub).trimStart() else rest
    }

    fun kindOfToken(token: String): SuggestionKind =
        when {
            token.startsWith("$ANDROID_NAMESPACE.") -> PERMISSION
            token.contains('.') -> PACKAGE
            else -> COMMAND
        }

    /** Empty after a space. */
    fun tokenAt(input: String): String {
        if (input.isEmpty() || input.endsWith(' ')) return ""
        return input.substringAfterLast(' ')
    }

    fun forInput(input: String, source: SuggestionSource, limit: Int = LIMIT): List<ShellSuggestion> {
        val token = tokenAt(input)
        if (token.isEmpty()) {
            return COMMANDS.take(limit).map {
                ShellSuggestion(it.first, it.second, it.first, COMMAND)
            }
        }

        return when (kindOfToken(token)) {
            // An undotted token may also start an app's label (`green` for Greenify), so those follow the commands.
            COMMAND ->
                COMMANDS.filter { it.first.startsWith(token, ignoreCase = true) }
                    .sortedWith(compareBy({ it.first.length }, { it.first }))
                    .map { ShellSuggestion(it.first, it.second, it.first, COMMAND) } +
                    source.packages
                        .filter { (label, _) -> label.startsWith(token, ignoreCase = true) }
                        .map { (label, packageName) ->
                            ShellSuggestion(label, packageName, packageName, PACKAGE)
                        }

            PACKAGE ->
                source.packages
                    .filter { (label, packageName) ->
                        packageName.startsWith(token, ignoreCase = true) || label.contains(token, ignoreCase = true)
                    }
                    .sortedWith(
                        compareBy(
                            { (_, packageName) -> if (packageName.startsWith(token, true)) 0 else 1 },
                            { (_, packageName) -> packageName },
                        )
                    )
                    .map { (label, packageName) ->
                        ShellSuggestion(label, packageName, packageName, PACKAGE)
                    }

            PERMISSION ->
                source.permissions
                    .filter { it.contains(token, ignoreCase = true) }
                    .map {
                        ShellSuggestion(it.substringAfterLast('.'), it, it, PERMISSION)
                    }
        }.take(limit)
    }

    fun insertInto(input: String, insert: String): String {
        val token = tokenAt(input)
        val head = if (token.isEmpty()) input else input.dropLast(token.length)
        return head + insert + " "
    }

    @Volatile private var installedOnce: SuggestionSource? = null

    /** The apps as they were when it was first asked for: reading them takes seconds. */
    fun installed(context: Context): SuggestionSource =
        installedOnce
            ?: from(
                    context.packageManager,
                    sharedApps(UserApps.installed(context, PackageManager.GET_PERMISSIONS), UserId.self()).map {
                        it.info
                    },
                )
                .also { installedOnce = it }

    fun from(pm: PackageManager, installed: List<android.content.pm.PackageInfo>): SuggestionSource {
        val packages =
            installed
                .mapNotNull { info ->
                    val label =
                        runCatching { info.applicationInfo?.loadLabel(pm)?.toString() }
                            .getOrNull()
                            ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    label to info.packageName
                }
                .sortedBy { it.first.lowercase() }

        val permissions =
            installed
                .flatMap { it.requestedPermissions?.asList() ?: emptyList() }
                .filter { it.startsWith("$ANDROID_NAMESPACE.") }
                .distinct()
                .sorted()

        return SuggestionSource(packages, permissions)
    }

    private val COMMANDS: List<Pair<String, String>> =
        listOf(
            "pm" to "packages: list, grant, revoke, suspend",
            "am" to "activities: start, force-stop, kill",
            "cmd" to "the platform's own services",
            "appops" to "app op switches",
            "settings" to "global and secure settings",
            "dumpsys" to "everything the system knows",
            "logcat" to "the log",
            "getprop" to "read a system property",
            "setprop" to "write a system property",
            "svc" to "power, wifi, data",
            "wm" to "screen size and density",
            "input" to "send taps, text and keys",
            "content" to "query and change providers",
            "screencap" to "screenshot to a file",
            "screenrecord" to "record the screen",
            "monkey" to "throw events at an app",
            "ip" to "interfaces and addresses",
            "ping" to "reach another host",
            "netstat" to "open sockets",
            "iptables" to "firewall rules",
            "df" to "free space",
            "du" to "what is using it",
            "mount" to "what is mounted",
            "ls" to "list a directory",
            "cd" to "change directory",
            "pwd" to "where you are",
            "cat" to "read a file",
            "cp" to "copy",
            "mv" to "move or rename",
            "rm" to "delete",
            "mkdir" to "make a directory",
            "chmod" to "change permissions",
            "chown" to "change owner",
            "ln" to "link",
            "find" to "find files",
            "grep" to "search text",
            "sed" to "edit text",
            "awk" to "process columns",
            "sort" to "sort lines",
            "uniq" to "collapse repeats",
            "wc" to "count lines and words",
            "head" to "first lines",
            "tail" to "last lines",
            "cut" to "pick columns",
            "tr" to "translate characters",
            "ps" to "running processes",
            "top" to "what is using the cpu",
            "kill" to "stop a process",
            "pidof" to "a process's id",
            "id" to "who you are",
            "date" to "the clock",
            "uptime" to "how long it has been up",
            "env" to "the environment",
            "which" to "where a command is",
            "tar" to "archives",
            "unzip" to "extract a zip",
            "base64" to "encode or decode",
            "md5sum" to "a checksum",
            "seq" to "a range of numbers",
            "xargs" to "run something per line",
            "sync" to "flush writes",
            "reboot" to "restart the device",
            "sh" to "another shell",
        )
}
