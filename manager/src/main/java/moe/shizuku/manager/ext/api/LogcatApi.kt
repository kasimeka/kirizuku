package moe.shizuku.manager.ext.api

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.log.Level
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.logExport
import moe.shizuku.manager.storage.file
import moe.shizuku.manager.toolbox.log.Logcat
import moe.shizuku.manager.toolbox.log.clockTime
import moe.shizuku.manager.ui.component.appLabel
import moe.shizuku.manager.users.UserApps
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.sharedApps
import moe.shizuku.manager.utils.collectSpooledRecords
import moe.shizuku.manager.utils.shareAppLog
import moe.shizuku.manager.utils.shareFile

/** What this app itself wrote down. */
internal fun appLogApi(app: Context): ApiNamespace =
    apiNamespace("app_log") {
        on("entries") {
            Log.entries().pageOf(args.page(LIST_ROWS_MAX)) { entry ->
                record(
                    "id" to entry.key.lua(),
                    "at" to entry.timeMs.lua(),
                    "time" to clockTime(entry.timeMs).lua(),
                    "level" to (if (entry.level == Level.ERROR) "error" else "info").lua(),
                    "event" to entry.event.lua(),
                    "line" to entry.line.lua(),
                )
            }
        }
        on("json") {
            val id = args.text("id")
            val entry = Log.entries().firstOrNull { it.key == id } ?: refuse(ApiErrorCode.NOT_FOUND, "no record is $id")
            entry.prettyJson().lua()
        }
        on("collect") { collectSpooledRecords().lua() }
        on("export") {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val file = logExport(stamp).file(app)
            if (!Log.export(file)) refuse(ApiErrorCode.FAILED, "the log could not be written")
            record("file_name" to file.name.lua())
        }
        on("share") { changed(runBlocking { shareAppLog(app) }, "there is nothing to share, or no app takes it") }
        on("clear") {
            Log.clear()
            LuaValue.Nil
        }
    }

internal fun logcatApi(app: Context): ApiNamespace =
    apiNamespace("logcat") {
        onFollowed("capture", { if (args.linesMax() == 0) Logcat.followedTurns else Logcat.followed }) {
            val state = Logcat.state.value
            record(
                "running" to state.running.lua(),
                "scope" to state.scopeLabel.takeIf { it.isNotEmpty() }?.lua(),
                "bytes" to state.bytes.lua(),
                "file_name" to state.file?.name?.lua(),
                "stopped_by" to state.stoppedBy?.name?.lowercase()?.lua(),
                "line_count" to Logcat.lineCount.lua(),
                "lines" to Logcat.lines(after = args.longOrNull("after"), limit = args.linesMax()).lua(::lineRecord),
            )
        }
        on("dismiss_stop") {
            Logcat.clearStopReason()
            LuaValue.Nil
        }
        on("start") {
            val scope = if (args.raw("package_name") == null) Logcat.Scope.Device else args.appScope(app)
            requireShizuku()
            if (Logcat.isRunning()) refuse(ApiErrorCode.BUSY, "a capture is running")
            changed(Logcat.start(app, scope), "logcat did not start")
        }
        on("stop") {
            Logcat.stop()
            LuaValue.Nil
        }
        on("apps") {
            paged("logcat.apps", LIST_ROWS_MAX, { labelledApps(app) }) { (packageName, label) ->
                record("package_name" to packageName.lua(), "label" to label.lua())
            }
        }
        on("sessions") {
            val current = Logcat.state.value.takeIf { it.running }?.file
            Logcat.sessions(app).pageOf(args.page(LIST_ROWS_MAX)) { session ->
                record(
                    "name" to session.name.lua(),
                    "package_name" to session.packageName.takeIf { it.isNotEmpty() }?.lua(),
                    "started_at" to session.startedAt.lua(),
                    "bytes" to session.bytes.lua(),
                    "running" to (session.file == current).lua(),
                )
            }
        }
        on("read") {
            val session = args.session(app)
            paged("logcat.read ${session.name}", Logcat.MAX_LINES, { Logcat.read(session) }, ::lineRecord)
        }
        on("share") { changed(shareFile(app, args.session(app).file), "no app takes it") }
        on("delete") { changed(Logcat.delete(args.session(app)), "it is still being written") }
    }

private fun ApiArgs.linesMax(): Int = intOrNull("limit", 0..Logcat.MAX_LINES) ?: Logcat.MAX_LINES

/** By name out of the listing, so that the name cannot lead to another file. */
private fun ApiArgs.session(app: Context): Logcat.Session {
    val name = text("name")
    return Logcat.sessions(app).firstOrNull { it.name == name }
        ?: refuse(ApiErrorCode.NOT_FOUND, "no saved log is named $name")
}

private fun ApiArgs.appScope(app: Context): Logcat.Scope {
    val packageName = packageName("package_name").value
    val info =
        sharedApps(UserApps.installed(app, 0), UserId.self()).firstOrNull { it.info.packageName == packageName }?.info
    val uid = info?.applicationInfo?.uid ?: refuse(ApiErrorCode.NOT_FOUND, "$packageName is not installed")
    return Logcat.Scope.App(packageName, appLabel(app.packageManager, info), uid)
}

private fun lineRecord(line: Logcat.Line): LuaValue =
    record(
        "id" to line.id.lua(),
        "at" to line.at.lua(),
        "time" to clockTime(line.at).lua(),
        "level" to line.level.toString().lua(),
        "pid" to line.pid.lua(),
        "tag" to line.tag.lua(),
        "message" to line.message.lua(),
        "crash" to line.crash.lua(),
    )

private fun labelledApps(app: Context): List<Pair<String, String>> =
    sharedApps(UserApps.installed(app, 0), UserId.self())
        .map { it.info.packageName to appLabel(app.packageManager, it.info) }
        .sortedWith(compareBy({ (_, label) -> label.lowercase() }, { (packageName, _) -> packageName }))
