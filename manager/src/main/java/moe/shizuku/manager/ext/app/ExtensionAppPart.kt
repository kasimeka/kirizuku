package moe.shizuku.manager.ext.app

import moe.shizuku.manager.ext.manifest.ExtensionApp

/** What the user decides on, each by itself, about an extension's app. The manifest says which of them it has. */
enum class ExtensionAppPart(val wire: String) {
    ICON("icon"),
    OPEN_WITH("open_with"),
}

val ExtensionApp.parts: Set<ExtensionAppPart>
    get() = buildSet {
        if (launcher) add(ExtensionAppPart.ICON)
        if (opens.isNotEmpty()) add(ExtensionAppPart.OPEN_WITH)
    }

/** The one part to propose: an app that opens files is of use without an icon. */
val ExtensionApp.mainPart: ExtensionAppPart
    get() = if (opens.isNotEmpty()) ExtensionAppPart.OPEN_WITH else ExtensionAppPart.ICON

fun ExtensionApp.only(chosen: Set<ExtensionAppPart>): ExtensionApp =
    copy(
        launcher = launcher && ExtensionAppPart.ICON in chosen,
        opens = if (ExtensionAppPart.OPEN_WITH in chosen) opens else emptyList(),
    )

internal fun Set<ExtensionAppPart>.encoded(): String = sorted().joinToString(" ") { it.wire }

internal fun decodeParts(encoded: String): Set<ExtensionAppPart> =
    encoded.split(' ').mapNotNullTo(mutableSetOf()) { wire -> ExtensionAppPart.entries.firstOrNull { it.wire == wire } }
