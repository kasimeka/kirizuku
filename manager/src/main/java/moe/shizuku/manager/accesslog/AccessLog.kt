package moe.shizuku.manager.accesslog

import android.content.Context
import java.time.ZoneId
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.ext.api.lua
import moe.shizuku.manager.ext.api.record
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.manage.AppFirewall
import moe.shizuku.manager.storage.file
import moe.shizuku.manager.trial.Trials
import moe.shizuku.manager.users.UserApps
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.users.nameOf
import moe.shizuku.manager.users.otherUserOf
import moe.shizuku.manager.utils.Shell
import moe.shizuku.manager.utils.ShizukuShell
import moe.shizuku.manager.utils.guardedScope

/** The app in front since [fromMs], with what its counters said then. */
internal data class OpenVisit(val app: UserPackage, val uid: AppUid?, val fromMs: Long, val before: Traffic?)

/** What apps do and when they are open, for the extensions that the user allowed to keep it. */
internal object AccessLog {
    /** Two clocks write the times, one of them in whole seconds. */
    val SLACK_MS = 3.seconds.inWholeMilliseconds
    private val VISIT_MS_MIN = 1.seconds.inWholeMilliseconds
    private const val NEWS_MAX = 64
    private val WATCH_BEGINS_MAX = 5.seconds

    private val telling = guardedScope()
    private lateinit var opened: AccessStore

    @Synchronized
    fun store(context: Context): AccessStore {
        if (!::opened.isInitialized) opened = AccessStore(context.applicationContext)
        return opened
    }

    /** Since when each app in front was noticed, and the one that is now; null while nothing is watched. */
    internal class Watch(val sinceMs: Long, val open: OpenVisit?, val session: Any)

    private val watching = MutableStateFlow<Watch?>(null)

    val watch: Watch?
        get() = watching.value

    /** True once the log is kept, which a service begins. False when it did not in time. */
    suspend fun awaitWatch(): Boolean = withTimeoutOrNull(WATCH_BEGINS_MAX) { watching.first { it != null } } != null

    /** Answers with the session that [turnTo] and [stopWatching] are for: a later one is not theirs to change. */
    fun startWatching(nowMs: Long): Any = Any().also { watching.value = Watch(nowMs, open = null, session = it) }

    fun stopWatching(session: Any) = watching.update { if (it?.session === session) null else it }

    private fun open(session: Any, visit: OpenVisit?) = watching.update {
        if (it?.session === session) Watch(it.sinceMs, visit, session) else it
    }

    /** Drops what is too old, also from a log that nobody keeps any more. */
    fun pruneLater(context: Context) {
        if (STORED_ACCESS_LOG.file(context).exists()) {
            val _ = telling.launch { store(context).prune(System.currentTimeMillis()) }
        }
    }

    /** Ends the visit that was open and begins that of [app]; null for none that counts. Blocking. */
    fun turnTo(context: Context, session: Any, app: UserPackage?, shell: Shell = ShizukuShell): List<LoggedUse> {
        val nowMs = System.currentTimeMillis()
        val read = look(nowMs, shell)
        watch
            ?.takeIf { it.session === session }
            ?.open
            ?.takeIf { nowMs - it.fromMs >= VISIT_MS_MIN }
            ?.let { open ->
                val traffic = open.before?.let { before -> read?.trafficOf(open.uid)?.minus(before) }
                store(context).add(Visit(open.app, open.fromMs, nowMs, traffic))
            }
        // Before the next visit opens, so that a camera's use is judged by the ones that were.
        val news = read?.let { take(context, it, nowMs, coming = app) }.orEmpty()
        val next = app?.let {
            val uid = AppFirewall.uidOf(context, it)?.let(::AppUid)
            OpenVisit(it, uid, nowMs, read?.trafficOf(uid))
        }
        open(session, next)
        return news
    }

    /** Blocking. */
    fun read(context: Context, shell: Shell = ShizukuShell): List<LoggedUse> {
        val nowMs = System.currentTimeMillis()
        return look(nowMs, shell)?.let { take(context, it, nowMs) }.orEmpty()
    }

    private fun look(nowMs: Long, shell: Shell): PhoneRecords.Read? =
        shell.output(PhoneRecords.COMMAND)?.let { PhoneRecords.parse(it, ZoneId.systemDefault(), nowMs) }

    @Synchronized
    private fun take(
        context: Context,
        read: PhoneRecords.Read,
        nowMs: Long,
        coming: UserPackage? = null,
    ): List<LoggedUse> {
        val store = store(context)
        val sinceMs = logFrom(store.since(), nowMs)
        val camera =
            read.camera
                .filter { it.atMs > sinceMs && !store.updated(it) }
                .map {
                    val isComing = it.packageName == coming?.packageName && it.atMs >= nowMs - SLACK_MS
                    it.toUse(userOf(context, it), isComing || isInFront(store, it))
                }
        // What the user has blocked for a test is in its report, and says nothing about the app's usual days.
        val uses =
            (read.uses.withoutDoubles(read.camera, SLACK_MS).filterNot {
                    it.kind.access == Access.CAMERA && store.hasFromCamera(it, SLACK_MS)
                } + camera)
                .filterNot { Trials.current.value?.explains(it) == true }
        val news = store.add(uses, nowMs)
        store.prune(nowMs)
        return news.filter { it.isFirst }
    }

    /** In the background only when it was surely not on the screen: a false alarm is worse than none. */
    private fun isInFront(store: AccessStore, use: PhoneRecords.CameraUse): Boolean =
        watch.mayHaveShown(use, SLACK_MS) || store.wasInFront(use.packageName, use.atMs, SLACK_MS)

    /** That of this app unless only another user has the app. */
    private fun userOf(context: Context, use: PhoneRecords.CameraUse): UserId {
        val self = UserId.self()
        if (AppFirewall.uidOf(context, UserPackage(self, use.packageName)) != null) return self
        return UserApps.installedCopies(context, 0).firstOrNull { it.app.packageName == use.packageName }?.app?.user
            ?: self
    }

    /** Whoever asked does not wait for the hooks. */
    fun tellLater(context: Context, news: List<LoggedUse>) {
        val _ = telling.launch { tell(context, news) }
    }

    /** What was done for the first time, for each extension that keeps the log. */
    suspend fun tell(context: Context, news: List<LoggedUse>) {
        if (news.isEmpty()) return
        val told = news.chunked(NEWS_MAX) { some -> record("uses" to some.toList().lua { it.lua(context) }) }
        for ((id, hears) in AccessLoggers.active(context)) {
            if (hears) told.forEach { ExtensionHost.tell(id, "on_first_access", it, context) }
        }
    }
}

/** Whether the app was in front at [use], as far as the visit that goes on tells, or whether nobody can say. */
internal fun AccessLog.Watch?.mayHaveShown(use: PhoneRecords.CameraUse, slackMs: Long): Boolean {
    val visit = this?.open?.takeIf { it.app.packageName == use.packageName }
    return this == null || use.atMs < sinceMs + slackMs || (visit != null && use.atMs >= visit.fromMs - slackMs)
}

/** Without those of the camera that its own log, which is more exact, has too. */
internal fun List<Use>.withoutDoubles(camera: List<PhoneRecords.CameraUse>, slackMs: Long): List<Use> =
    filterNot { use ->
        use.kind.access == Access.CAMERA &&
            camera.any {
                it.packageName == use.kind.app.packageName &&
                    it.isRefused == use.kind.isRefused &&
                    it.atMs in use.atMs - slackMs..use.atMs + slackMs
            }
    }

internal fun LoggedUse.lua(context: Context): LuaValue =
    use.kind.app.lua(
        "label" to context.nameOf(use.kind.app).lua(),
        "user_name" to context.otherUserOf(use.kind.app)?.lua(),
        "access" to use.kind.access.wire.lua(),
        "in_front" to use.kind.isInFront.lua(),
        "refused" to use.kind.isRefused.lua(),
        "at" to use.atMs.lua(),
        "duration_ms" to use.durationMs?.lua(),
        "first" to isFirst.lua(),
    )
