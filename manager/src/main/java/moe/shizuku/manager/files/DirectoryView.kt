package moe.shizuku.manager.files

/** How a folder is shown: which of its entries, and in which order. */
data class DirectoryView(
    val sort: Sort = NAME,
    val descending: Boolean = false,
    val showHidden: Boolean = false,
) {
    enum class Sort(val wire: String) {
        NAME("name"),
        MODIFIED("modified"),
        SIZE("size"),
        EXTENSION("extension");

        companion object {
            fun fromWire(value: String?): Sort = entries.firstOrNull { it.wire == value } ?: NAME
        }
    }

    /** Folders first whichever way the rest is sorted; the name decides between equals. */
    fun rowsOf(entries: List<PrivilegedFiles.RichEntry>): List<PrivilegedFiles.RichEntry> {
        val byName = compareBy<Row> { it.name }
        val byKey =
            when (sort) {
                NAME -> byName
                MODIFIED -> compareBy<Row> { it.entry.modified }.then(byName)
                SIZE -> compareBy<Row> { it.entry.size }.then(byName)
                EXTENSION -> compareBy<Row> { it.extension }.then(byName)
            }
        val order =
            compareByDescending<Row> { it.entry.opensAsDirectory }.then(if (descending) byKey.reversed() else byKey)
        return entries.filter(::shows).map(::Row).sortedWith(order).map(Row::entry)
    }

    private fun shows(entry: PrivilegedFiles.RichEntry): Boolean = showHidden || !entry.name.display.startsWith('.')

    /** What is compared, worked out once per entry rather than once per comparison. */
    private class Row(val entry: PrivilegedFiles.RichEntry) {
        val name: String = entry.name.display.lowercase()
        val extension: String = FsPath.extensionOf(entry.name.display)
    }
}

/** Rows [offset] until [offset] + [entries].size of the [total] that a folder shows. */
data class DirectoryPage(
    val entries: List<PrivilegedFiles.RichEntry>,
    val offset: Int,
    val total: Int,
    val truncated: Boolean,
)

/**
 * The folders last read, so that a page or a new order costs no second reading of a folder that may hold tens of
 * thousands of files. A page asked for without a reading of its folder reads it.
 *
 * [serverNow] is the server that reads, and only its own readings are shown: one that runs as root sees more.
 */
class DirectoryPages(private val serverNow: () -> Any?, private val read: (String) -> PrivilegedFiles.RichListing) {
    private data class Folder(val server: Any?, val path: String)

    private class Reading(val listing: PrivilegedFiles.RichListing) {
        private var shown: Pair<DirectoryView, List<PrivilegedFiles.RichEntry>>? = null

        @Synchronized
        fun rows(view: DirectoryView): List<PrivilegedFiles.RichEntry> =
            shown?.takeIf { it.first == view }?.second ?: view.rowsOf(listing.entries).also { shown = view to it }
    }

    private val readings = LinkedHashMap<Folder, Reading>()

    fun page(path: String, view: DirectoryView, offset: Int, limit: Int, refresh: Boolean): DirectoryPage {
        val reading = reading(path, refresh)
        val rows = reading.rows(view)
        val from = offset.coerceIn(0, rows.size)
        return DirectoryPage(
            entries = rows.subList(from, (from + limit.coerceAtLeast(0)).coerceAtMost(rows.size)),
            offset = from,
            total = rows.size,
            truncated = reading.listing.truncated,
        )
    }

    private fun reading(path: String, refresh: Boolean): Reading {
        val folder = Folder(serverNow(), path)
        val known = if (refresh) null else synchronized(readings) { readings[folder] }
        if (known != null) return known
        // Outside the lock: a slow folder must not hold up the page of another.
        val fresh = Reading(read(path))
        synchronized(readings) {
            readings.remove(folder)
            readings[folder] = fresh
            while (readings.size > READINGS_MAX) readings.remove(readings.keys.first())
        }
        return fresh
    }

    private companion object {
        const val READINGS_MAX = 2
    }
}
