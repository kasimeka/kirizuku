package moe.shizuku.manager.files

/** Pure conflict resolution types and name allocation for copy, move, and archive extract jobs. */
object ConflictPlan {
    const val COPY_BUFFER_BYTES = 64 * 1024
    const val KEEP_BOTH_MAX_ATTEMPTS = 1_000
    private const val TAR_GZ = ".tar.gz"

    enum class Action(val wire: String) {
        SKIP("skip"),
        REPLACE("replace"),
        KEEP_BOTH("keep_both"),
        MERGE("merge");

        companion object {
            fun fromWire(value: String): Action? = entries.firstOrNull { it.wire == value }
        }
    }

    enum class Scope(val wire: String) {
        THIS_ITEM("this_item"),
        APPLY_ALL("apply_all");

        companion object {
            fun fromWire(value: String): Scope = if (value == APPLY_ALL.wire) APPLY_ALL else THIS_ITEM
        }
    }

    enum class ConflictKind(val wire: String) {
        FILE_ON_FILE("file_on_file"),
        DIR_ON_DIR("dir_on_dir"),
        FILE_ON_DIR("file_on_dir"),
        DIR_ON_FILE("dir_on_file");

        val canMerge: Boolean
            get() = this == DIR_ON_DIR
    }

    data class Decision(val action: Action, val scope: Scope)

    /** Where a destination lies relative to its source, both canonical paths. */
    enum class Placement {
        SEPARATE,
        SAME,
        INSIDE_SOURCE,
        HOLDS_SOURCE,
    }

    fun placementOf(source: String, dest: String): Placement =
        when {
            source == dest -> SAME
            dest.startsWith("$source/") -> INSIDE_SOURCE
            source.startsWith("$dest/") -> HOLDS_SOURCE
            else -> SEPARATE
        }

    fun classify(sourceIsDir: Boolean, destIsDir: Boolean): ConflictKind =
        when {
            sourceIsDir && destIsDir -> ConflictKind.DIR_ON_DIR
            sourceIsDir && !destIsDir -> ConflictKind.DIR_ON_FILE
            !sourceIsDir && destIsDir -> ConflictKind.FILE_ON_DIR
            else -> ConflictKind.FILE_ON_FILE
        }

    fun effectiveAction(decision: Decision, kind: ConflictKind): Action =
        if (decision.action == Action.MERGE && !kind.canMerge) Action.KEEP_BOTH else decision.action

    fun keepBothName(name: String, exists: (String) -> Boolean): String {
        val (stem, ext) = splitStemExt(name)
        for (i in 1..KEEP_BOTH_MAX_ATTEMPTS) {
            val candidate = if (ext.isEmpty()) "$stem ($i)" else "$stem ($i).$ext"
            if (!exists(candidate)) return candidate
        }
        return "${stem}_${System.currentTimeMillis()}" + if (ext.isEmpty()) "" else ".$ext"
    }

    private fun splitStemExt(name: String): Pair<String, String> {
        if (name.endsWith(TAR_GZ, ignoreCase = true) && name.length > TAR_GZ.length) {
            return name.dropLast(TAR_GZ.length) to name.takeLast(TAR_GZ.length - 1)
        }
        val dot = name.lastIndexOf('.')
        return if (dot > 0 && dot < name.length - 1) {
            name.substring(0, dot) to name.substring(dot + 1)
        } else {
            name to ""
        }
    }
}
