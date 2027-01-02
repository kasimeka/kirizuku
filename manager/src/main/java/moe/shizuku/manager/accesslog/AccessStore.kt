package moe.shizuku.manager.accesslog

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.content.contentValuesOf
import androidx.core.database.getLongOrNull
import androidx.core.database.sqlite.transaction
import moe.shizuku.manager.ext.api.PageRequest
import moe.shizuku.manager.storage.Area
import moe.shizuku.manager.storage.Keeping
import moe.shizuku.manager.storage.StoredFiles
import moe.shizuku.manager.storage.file
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage

/** Never in a backup: it says what somebody did with their phone for months. */
internal val STORED_ACCESS_LOG = StoredFiles("access_log.db", Area.CREDENTIAL, Keeping.MOMENTARY)

internal data class LogPage<T>(val rows: List<T>, val offset: Int, val total: Int)

internal data class LoggedApp(val app: UserPackage, val visits: Int, val uses: Int, val lastAtMs: Long)

/** The log on disk. Every call blocks. */
@Suppress("TooManyFunctions") // One for each question that the log answers.
internal class AccessStore(context: Context) :
    SQLiteOpenHelper(context, STORED_ACCESS_LOG.file(context).path, null, VERSION) {

    private companion object {
        const val VERSION = 1
        const val ROWS_MAX = 50_000
        const val KIND = "user = ? AND package = ? AND access = ? AND in_front = ? AND refused = ?"
        const val OF_APP = "user = ? AND package = ?"

        /** From when uses count. */
        const val SINCE = "since"
    }

    override fun onCreate(db: SQLiteDatabase) {
        val kind = "user INTEGER, package TEXT, access TEXT, in_front INTEGER, refused INTEGER"
        db.execSQL("CREATE TABLE uses ($kind, at INTEGER, duration INTEGER, first INTEGER, stamp TEXT)")
        db.execSQL("CREATE INDEX uses_by_app ON uses (user, package, at)")
        db.execSQL("CREATE INDEX uses_by_time ON uses (at)")
        db.execSQL("CREATE TABLE known ($kind)")
        db.execSQL(
            "CREATE TABLE visits (user INTEGER, package TEXT, at INTEGER, until INTEGER, received INTEGER, sent INTEGER)"
        )
        db.execSQL("CREATE INDEX visits_by_app ON visits (user, package, at)")
        db.execSQL("CREATE INDEX visits_by_time ON visits (at)")
        db.execSQL("CREATE TABLE facts (name TEXT PRIMARY KEY, value INTEGER)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    /** When the log begins; null before anything was read. */
    fun since(): Long? =
        readableDatabase.rawQuery("SELECT value FROM facts WHERE name = ?", arrayOf(SINCE)).use {
            if (it.moveToFirst()) it.getLong(0) else null
        }

    /**
     * Takes what is not in the log yet, and answers with that. What Android remembers from before the log began is in
     * it too, and is no news: what an app does next is, even if it had done so before.
     */
    fun add(uses: List<Use>, nowMs: Long): List<LoggedUse> = writableDatabase.transaction {
        val since = since()
        if (since == null) insert("facts", null, contentValuesOf("name" to SINCE, "value" to 0L))
        val isBacklog = since == null
        uses
            .filter { it.atMs > logFrom(since, nowMs) && it.atMs <= nowMs && !updated(it) }
            .map { use ->
                val isFirst = !isBacklog && !isKnown(use.kind)
                if (isFirst) insert("known", null, use.kind.values())
                val row = use.kind.values()
                row.put("at", use.atMs)
                row.put("duration", use.durationMs)
                row.put("first", isFirst)
                row.put("stamp", use.stamp)
                insert("uses", null, row)
                LoggedUse(use, isFirst)
            }
    }

    /** What was seen while it went on has lasted longer since. */
    private fun SQLiteDatabase.updated(use: Use): Boolean {
        val which = use.kind.args() + use.atMs.toString()
        return update("uses", contentValuesOf("duration" to use.durationMs), "$KIND AND at = ?", which) > 0
    }

    private fun SQLiteDatabase.isKnown(kind: UseKind): Boolean =
        rawQuery("SELECT 1 FROM known WHERE $KIND", kind.args()).use { it.moveToFirst() }

    /** Whether it is in the log already, where it is given how long it lasted. */
    fun updated(use: PhoneRecords.CameraUse): Boolean {
        val which = arrayOf(use.packageName, use.isRefused.asNumber(), use.stamp)
        val lasted = contentValuesOf("duration" to use.durationMs)
        return writableDatabase.update("uses", lasted, "package = ? AND refused = ? AND stamp = ?", which) > 0
    }

    /** Whether the camera's own log told of [use], which it forgets sooner than the other records do. */
    fun hasFromCamera(use: Use, slackMs: Long): Boolean =
        readableDatabase
            .rawQuery(
                "SELECT 1 FROM uses WHERE package = ? AND refused = ? AND stamp IS NOT NULL AND at BETWEEN ? AND ?",
                arrayOf(
                    use.kind.app.packageName,
                    use.kind.isRefused.asNumber(),
                    (use.atMs - slackMs).toString(),
                    (use.atMs + slackMs).toString(),
                ),
            )
            .use { it.moveToFirst() }

    /** What happened until [nowMs], while nobody kept the log, is not for it. */
    fun skipTo(nowMs: Long) {
        if (since() != null) writableDatabase.transaction { beginAt(nowMs) }
    }

    private fun SQLiteDatabase.beginAt(nowMs: Long) {
        val fact = contentValuesOf("name" to SINCE, "value" to nowMs)
        val _ = insertWithOnConflict("facts", null, fact, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun add(visit: Visit) {
        val row = contentValuesOf("user" to visit.app.user.value, "package" to visit.app.packageName)
        row.put("at", visit.fromMs)
        row.put("until", visit.toMs)
        row.put("received", visit.traffic?.receivedBytes)
        row.put("sent", visit.traffic?.sentBytes)
        val _ = writableDatabase.insert("visits", null, row)
    }

    /** Whether one of [packageName]'s visits, give or take [slackMs], was going on at [atMs]. */
    fun wasInFront(packageName: String, atMs: Long, slackMs: Long): Boolean =
        readableDatabase
            .rawQuery(
                "SELECT 1 FROM visits WHERE package = ? AND at <= ? AND until >= ?",
                arrayOf(packageName, (atMs + slackMs).toString(), (atMs - slackMs).toString()),
            )
            .use { it.moveToFirst() }

    fun uses(app: UserPackage?, page: PageRequest): LogPage<LoggedUse> = page("uses", app, page) { it.loggedUse() }

    fun visits(app: UserPackage?, page: PageRequest): LogPage<Visit> = page("visits", app, page) { it.visit() }

    /** What was used in front during [visit]. */
    fun usesDuring(visit: Visit): List<LoggedUse> =
        readableDatabase
            .rawQuery(
                "SELECT * FROM uses WHERE $OF_APP AND at BETWEEN ? AND ? AND in_front = 1 ORDER BY at",
                visit.app.args() + (visit.fromMs - AccessLog.SLACK_MS).toString() + visit.toMs.toString(),
            )
            .use { rows -> rows.all { it.loggedUse() } }

    fun apps(page: PageRequest): LogPage<LoggedApp> {
        val both =
            "SELECT user, package, at, 1 AS visit FROM visits UNION ALL SELECT user, package, at, 0 AS visit FROM uses"
        val grouped =
            "SELECT user, package, MAX(at) AS last, SUM(visit) AS visits, COUNT(*) AS rows FROM ($both) GROUP BY user, package"
        return readableDatabase
            .rawQuery("$grouped ORDER BY last DESC", null)
            .use { rows ->
                rows.all {
                    val visits = it.getInt(it.getColumnIndexOrThrow("visits"))
                    LoggedApp(
                        it.app(),
                        visits,
                        uses = it.getInt(it.getColumnIndexOrThrow("rows")) - visits,
                        lastAtMs = it.long("last"),
                    )
                }
            }
            .let { all -> LogPage(all.drop(page.offset).take(page.limit), page.offset, all.size) }
    }

    /** What happened until [nowMs] does not come back from what Android remembers. */
    fun clear(nowMs: Long) = writableDatabase.transaction {
        listOf("uses", "known", "visits").forEach { delete(it, null, null) }
        beginAt(nowMs)
    }

    fun prune(nowMs: Long) = writableDatabase.transaction {
        for (table in listOf("uses", "visits")) {
            delete(table, "at < ?", arrayOf((nowMs - LOG_KEPT_MS).toString()))
            execSQL(
                "DELETE FROM $table WHERE rowid IN (SELECT rowid FROM $table ORDER BY at DESC LIMIT -1 OFFSET $ROWS_MAX)"
            )
        }
    }

    private fun <T> page(table: String, app: UserPackage?, page: PageRequest, read: (Cursor) -> T): LogPage<T> {
        val where = if (app == null) "" else "WHERE $OF_APP"
        val args = app?.args() ?: emptyArray()
        val total =
            readableDatabase.rawQuery("SELECT COUNT(*) FROM $table $where", args).use {
                if (it.moveToFirst()) it.getInt(0) else 0
            }
        val rows =
            readableDatabase
                .rawQuery(
                    "SELECT * FROM $table $where ORDER BY at DESC LIMIT ${page.limit} OFFSET ${page.offset}",
                    args,
                )
                .use { it.all(read) }
        return LogPage(rows, page.offset, total)
    }

    private fun Boolean.asNumber(): String = if (this) "1" else "0"

    private fun UserPackage.args(): Array<String> = arrayOf(user.value.toString(), packageName)

    private fun UseKind.args(): Array<String> = app.args() + access.wire + isInFront.asNumber() + isRefused.asNumber()

    private fun UseKind.values() =
        contentValuesOf(
            "user" to app.user.value,
            "package" to app.packageName,
            "access" to access.wire,
            "in_front" to isInFront,
            "refused" to isRefused,
        )
}

internal fun <T> Cursor.all(read: (Cursor) -> T): List<T> = buildList { while (moveToNext()) add(read(this@all)) }

internal fun Cursor.long(column: String): Long = getLong(getColumnIndexOrThrow(column))

internal fun Cursor.app() = UserPackage(UserId(long("user").toInt()), getString(getColumnIndexOrThrow("package")))

internal fun Cursor.loggedUse(): LoggedUse {
    val kind =
        UseKind(
            app(),
            checkNotNull(Access.ofWire(getString(getColumnIndexOrThrow("access")))) { "an access that nothing wrote" },
            isInFront = long("in_front") != 0L,
            isRefused = long("refused") != 0L,
        )
    return LoggedUse(Use(kind, long("at"), getLongOrNull(getColumnIndexOrThrow("duration"))), long("first") != 0L)
}

internal fun Cursor.visit(): Visit {
    val received = getLongOrNull(getColumnIndexOrThrow("received"))
    val sent = getLongOrNull(getColumnIndexOrThrow("sent"))
    val traffic = if (received == null || sent == null) null else Traffic(received, sent)
    return Visit(app(), long("at"), long("until"), traffic)
}
