package moe.shizuku.manager.log

/** One of an event's closed set of happenings: its sentence for the readable line, and whether it is a failure. */
interface Happening {
    val text: String
    val failed: Boolean
}

/** "[text] (name: value, …)" with the absent details left out. */
internal fun describe(what: Happening, vararg details: Pair<String, Any?>): String = describe(what.text, *details)

internal fun describe(text: String, vararg details: Pair<String, Any?>): String {
    val present = details.filter { it.second != null }
    return if (present.isEmpty()) text
    else present.joinToString(", ", "$text (", ")") { (name, value) -> "$name: $value" }
}

/** For a [Flags] field in a readable line: null when empty, so the detail is left out. */
internal fun <E : Enum<E>> Flags<E>.names(entries: List<E>): String? =
    entries.filter { it in this }.takeIf { it.isNotEmpty() }?.joinToString(" ") { it.name.lowercase() }

internal fun <E : Enum<E>> Seq<E>.names(entries: List<E>): String? =
    (0 until size).takeIf { size > 0 }?.joinToString(" ") { entries[ordinalAt(it)].name.lowercase() }
