package moe.shizuku.manager.move

import moe.shizuku.manager.utils.shellQuote

private const val ACCESSIBILITY = "secure enabled_accessibility_services"

internal fun setUpCommands(old: String, new: String, userId: Int, access: OwnAccess): List<String> = buildList {
    access.permissions.forEach { add("pm grant --user $userId $new $it") }
    access.ops.forEach { add("cmd appops set --user $userId $new $it allow") }
    if (access.runsInBackground) add("cmd deviceidle whitelist +$new")
    val services = access.accessibilityServices.split(':').filter(String::isNotBlank)
    // The class names stay under the original package, so only the part before the slash is another one.
    val moved =
        services.filter { it.substringBefore('/') == old }.map { "$new/${it.fullClassName()}" } - services.toSet()
    if (moved.isNotEmpty()) {
        add("settings put --user $userId $ACCESSIBILITY ${shellQuote((services + moved).joinToString(":"))}")
    }
}

private fun String.fullClassName(): String {
    val name = substringAfter('/')
    return if (name.startsWith('.')) substringBefore('/') + name else name
}

/**
 * One command in a session of its own, as the server that runs it ends with [old]. Shizuku's permission goes with the
 * app that declared it, and Android gives it to [new] only when that is installed again; its server then gives every
 * allowed app its grant back.
 */
internal fun removalCommand(old: String, new: String, userId: Int, mainActivity: String): String {
    val steps =
        listOf(
            "apk=\$(pm path --user $userId $new | sed -n \"s/^package://p\" | head -n 1)",
            // The user can uninstall the new app at any time, and would then have neither.
            "[ -n \"\$apk\" ] || exit 1",
            "pm uninstall --user $userId $old",
            "pm install -r -d --user $userId \"\$apk\"",
            "apk=\$(pm path --user $userId $new | sed -n \"s/^package://p\" | head -n 1)",
            "for lib in \"\${apk%/*}\"/lib/*/libshizuku.so; do \"\$lib\"; break; done",
            "am start --user $userId -n $new/$mainActivity",
        )
    return "(setsid sh -c ${shellQuote(steps.joinToString("; "))} >/dev/null 2>&1 </dev/null &)"
}
