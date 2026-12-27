package moe.shizuku.manager.storage

/** Whether something the app stores leaves this install. */
enum class Keeping {
    /** In every backup. */
    KEPT,

    /** Only handed to an app with the same signature, never in a file. */
    PRIVATE,

    /**
     * Android's record of the device rather than the app's: in a file, for another device, and found where it was by
     * another app on this one.
     */
    OF_THE_DEVICE,

    /** A fact about this install or this moment: untrue anywhere else, so never copied. */
    MOMENTARY,
}

/** Which of the app's storages. */
enum class Area {
    /** Readable from boot. */
    DEVICE,

    /** Readable after the first unlock. */
    CREDENTIAL,

    /** The app's folder on the shared storage, for what is large or read over USB. */
    EXTERNAL,
}

/** One thing the app stores. [name] is the same in the app's storage and in a backup, and unique among its kind. */
sealed interface StoredItem {
    val name: String
}

/** A preferences file. What [rules] do not name is [Keeping.KEPT], so that a new setting is backed up by itself. */
data class StoredPreferences(override val name: String, val area: Area, val rules: List<KeyRule> = emptyList()) :
    StoredItem {
    fun keeping(key: String): Keeping = rules.firstOrNull { it.covers(key) }?.keeping ?: Keeping.KEPT
}

/** How long a key of a preferences file is true for. */
sealed interface KeyRule {
    val keeping: Keeping

    fun covers(key: String): Boolean

    data class Keys(val keys: Set<String>, override val keeping: Keeping) : KeyRule {
        override fun covers(key: String) = key in keys
    }

    data class Prefix(val prefix: String, override val keeping: Keeping) : KeyRule {
        override fun covers(key: String) = key.startsWith(prefix)
    }

    data class Every(override val keeping: Keeping) : KeyRule {
        override fun covers(key: String) = true
    }
}

/** A file or a folder in the app's files, by its path there. What is hidden (`.name`) in it is work in progress. */
data class StoredFiles(override val name: String, val area: Area, val keeping: Keeping) : StoredItem

/** Something with a form of its own, such as a key that only its owner can take out of the Keystore. */
class StoredValue(
    override val name: String,
    val keeping: Keeping,
    /** Null when there is none. */
    val read: () -> ByteArray?,
    /** False when it was not taken. */
    val write: (ByteArray) -> Boolean,
) : StoredItem

/** Where a backup goes, which decides what may be in it. */
enum class Destination(val carries: Set<Keeping>) {
    FILE(setOf(Keeping.KEPT, Keeping.OF_THE_DEVICE)),
    SAME_SIGNER(setOf(Keeping.KEPT, Keeping.PRIVATE)),
}
