package moe.shizuku.manager.log

import java.io.File
import moe.shizuku.manager.storage.Area
import moe.shizuku.manager.storage.Keeping
import moe.shizuku.manager.storage.StoredFiles
import moe.shizuku.manager.storage.StoredItem
import moe.shizuku.manager.storage.StoredValue

/** The records, which the store in memory has to take in itself: it writes its file anew from what it holds. */
internal val STORED_LOG =
    StoredValue(
        "log",
        Keeping.KEPT,
        read = {
            val file = File.createTempFile("log", null)
            try {
                file.takeIf(Log::export)?.readBytes()
            } finally {
                file.delete()
            }
        },
        write = { bytes ->
            Log.adopt(bytes.decodeToString())
            true
        },
    )

internal val STORED_LOG_FILE = StoredFiles("log.jsonl", Area.DEVICE, Keeping.MOMENTARY)

/** The text log of earlier versions, which the store takes in and removes. */
internal val STORED_OLD_LOG = StoredFiles("shizuku-log.txt", Area.CREDENTIAL, Keeping.MOMENTARY)

/** What the starter says as it runs, which it writes itself: see `paths.rs`. */
private val STORED_STARTER_OUTPUT = StoredFiles("starter.log", Area.EXTERNAL, Keeping.MOMENTARY)

/** What [STORED_LOG] reads and writes, and how far each spool was read. */
internal val STORED_LOG_FILES: List<StoredItem> =
    listOf(STORED_LOG_FILE, STORED_OLD_LOG, STORED_STARTER_OUTPUT) +
        Spooled.entries.map { StoredFiles(it.cursorFile, Area.DEVICE, Keeping.MOMENTARY) }

/** A copy of the log that an extension made for the user to take away. */
internal fun logExport(stamp: String) = StoredFiles("kirizuku-log-$stamp.jsonl", Area.EXTERNAL, Keeping.MOMENTARY)
