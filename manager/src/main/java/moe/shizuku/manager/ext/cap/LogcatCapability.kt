package moe.shizuku.manager.ext.cap

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.log.Log
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.log.Level
import moe.shizuku.manager.utils.collectSpooledRecords
import moe.shizuku.manager.toolbox.log.Logcat
import moe.shizuku.manager.toolbox.log.clockTime
import moe.shizuku.manager.ui.component.appLabel
import moe.shizuku.manager.users.UserApps
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.sharedApps
import moe.shizuku.manager.utils.shareAppLog
import moe.shizuku.manager.utils.shareFile

/** Capability provider for `logcat` app logs, live capture, and saved log sessions. */
class LogcatCapability(private val context: Context) : CapabilityProvider {
    override val capability: Capability = Capability.LOGCAT
    override val sliceName: String = "logcat"

    override fun requiresRuntimeGrant(method: String): Boolean =
        method in setOf("app_pull_spool", "capture_start", "capture_stop")

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val m = args.asMapOrNull().orEmpty()
        return when (method) {
            "app_entries" -> {
                val entries = Log.entries()
                LuaValue.Array(
                    entries.mapIndexed { idx, entry ->
                        LuaValue.map(
                            "id" to LuaValue.of(idx),
                            "time_str" to LuaValue.of(clockTime(entry.timeMs)),
                            "level" to LuaValue.of(if (entry.level == Level.ERROR) "ERROR" else "INFO"),
                            "event" to LuaValue.of(entry.event),
                            "line" to LuaValue.of(entry.line),
                            "pretty_json" to LuaValue.of(entry.prettyJson()),
                        )
                    }
                )
            }
            "app_pull_spool" -> LuaValue.of(collectSpooledRecords())
            "app_export" -> {
                val dir = context.getExternalFilesDir(null) ?: context.filesDir
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                val file = File(dir, "kirizuku-log-$stamp.jsonl")
                val ok = runCatching { Log.export(file) }.getOrDefault(false)
                LuaValue.map("ok" to LuaValue.Bool(ok), "file_name" to LuaValue.of(file.name))
            }
            "app_share" -> LuaValue.Bool(runBlocking { shareAppLog(context) })
            "app_clear" -> {
                Log.clear()
                LuaValue.Bool(true)
            }
            "capture_start" -> {
                val pkg = m["package_name"].asStrOrNull()
                val label = m["label"].asStrOrNull()
                val uid = m["uid"].asIntOrNull()
                val scope =
                    if (!pkg.isNullOrBlank() && uid != null) {
                        Logcat.Scope.App(pkg, label ?: pkg, uid)
                    } else {
                        Logcat.Scope.Device
                    }
                Logcat.start(context, scope)
                LuaValue.Bool(true)
            }
            "capture_stop" -> {
                Logcat.stop()
                LuaValue.Bool(true)
            }
            "capture_state" -> {
                val state = Logcat.state.value
                val sinceId = m["since_id"].asIntOrNull() ?: -1
                val lines =
                    if (sinceId >= 0) {
                        state.lines.filter { it.id > sinceId }
                    } else {
                        state.lines
                    }
                LuaValue.map(
                    "running" to LuaValue.Bool(state.running),
                    "scope_label" to LuaValue.of(state.scopeLabel),
                    "bytes" to LuaValue.of(state.bytes),
                    "file_name" to LuaValue.of(state.file?.name.orEmpty()),
                    "stopped_by" to (state.stoppedBy?.let { LuaValue.of(it.name.lowercase()) } ?: LuaValue.Nil),
                    "total_lines" to LuaValue.of(state.lines.size),
                    "lines" to LuaValue.Array(lines.map(::lineToLua)),
                )
            }
            "clear_stop_reason" -> {
                Logcat.clearStopReason()
                LuaValue.Bool(true)
            }
            "sessions" -> {
                val currentFile = Logcat.state.value.file
                LuaValue.Array(
                    Logcat.sessions(context).map { session ->
                        LuaValue.map(
                            "name" to LuaValue.of(session.name),
                            "package_name" to LuaValue.of(session.packageName.orEmpty()),
                            "started_at" to LuaValue.of(session.startedAt),
                            "bytes" to LuaValue.of(session.bytes),
                            "running" to LuaValue.Bool(Logcat.isRunning() && session.file == currentFile),
                        )
                    }
                )
            }
            "session_read" -> {
                val name = m["name"].asStrOrNull() ?: return LuaValue.Array(emptyList())
                val limit = m["limit"].asIntOrNull() ?: Logcat.MAX_LINES
                val session = Logcat.sessions(context).firstOrNull { it.name == name } ?: return LuaValue.Array(emptyList())
                LuaValue.Array(Logcat.read(session, limit).map(::lineToLua))
            }
            "session_share" -> {
                val name = m["name"].asStrOrNull() ?: return LuaValue.Bool(false)
                val session = Logcat.sessions(context).firstOrNull { it.name == name } ?: return LuaValue.Bool(false)
                LuaValue.Bool(shareFile(context, session.file))
            }
            "session_delete" -> {
                val name = m["name"].asStrOrNull() ?: return LuaValue.Bool(false)
                val session = Logcat.sessions(context).firstOrNull { it.name == name } ?: return LuaValue.Bool(false)
                LuaValue.Bool(Logcat.delete(session))
            }
            "list_capture_apps" -> {
                val pm = context.packageManager
                val apps =
                    sharedApps(UserApps.installed(context, 0), UserId.self())
                        .mapNotNull { shared ->
                            val uid = shared.info.applicationInfo?.uid ?: return@mapNotNull null
                            LuaValue.map(
                                "package_name" to LuaValue.of(shared.info.packageName),
                                "label" to LuaValue.of(appLabel(pm, shared.info)),
                                "uid" to LuaValue.of(uid),
                                "user_id" to LuaValue.of(UserId.self().value),
                            )
                        }
                        .sortedBy { it.asMapOrNull()?.get("label").asStrOrNull().orEmpty().lowercase() }
                        .take(200)
                LuaValue.Array(apps)
            }
            else -> throw IllegalArgumentException("unknown logcat method: $method")
        }
    }

    private fun lineToLua(line: Logcat.Line): LuaValue =
        LuaValue.map(
            "id" to LuaValue.of(line.id),
            "at" to LuaValue.of(line.at),
            "time_str" to LuaValue.of(clockTime(line.at)),
            "level" to LuaValue.of(line.level.toString()),
            "pid" to LuaValue.of(line.pid),
            "tag" to LuaValue.of(line.tag),
            "message" to LuaValue.of(line.message),
            "crash" to LuaValue.Bool(line.crash),
        )
}
