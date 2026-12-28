package moe.shizuku.manager.ext.foreground

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.shizuku.manager.ext.manifest.ManifestLoader
import moe.shizuku.manager.ext.manifest.ManifestResult
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private const val MINUTE_MS = 60_000L

class AppChangesTest {
    private val bank = app("bank")
    private val shop = app("shop")
    private val chat = app("chat")
    private val home = FrontApp(UserPackage(UserId(0), "home"), isHome = true)

    private fun named(vararg packages: String, graceMs: Long? = null, others: Others = Others.NAMED) =
        Listening.Named(packages.toSet(), graceMs, others)

    private fun changed(app: FrontApp?, previous: FrontApp?) = AppChange(Moment.CHANGED, app, previous)

    private fun ended(app: FrontApp?, previous: FrontApp?) = AppChange(Moment.GRACE_ENDED, app, previous)

    private fun skipped(app: FrontApp?, previous: FrontApp?) = AppChange(Moment.GRACE_SKIPPED, app, previous)

    /** Feeds what is seen at each time, and compares the changes with the times they were told at. */
    private fun checkSeen(listening: Listening, seen: List<Pair<Long, Seen>>, vararg told: Pair<Long, AppChange>) {
        var known = Known.NOTHING
        val changes = seen.flatMap { (atMs, now) ->
            val step = known.after(now, atMs, listening)
            known = step.known
            step.changes.map { atMs to it }
        }
        assertEquals(told.toList(), changes)
    }

    private fun check(listening: Listening, fronts: List<Pair<Long, FrontApp?>>, vararg told: Pair<Long, AppChange>) =
        checkSeen(listening, fronts.map { (atMs, app) -> atMs to Seen(Front(app), GraceAsks()) }, *told)

    @Test
    fun `every change is told once with both apps`() =
        check(
            Listening.EveryApp,
            listOf(0L to bank, 1L to bank, 2L to home, 3L to null, 4L to bank),
            0L to changed(bank, null),
            2L to changed(home, bank),
            3L to changed(null, home),
            4L to changed(bank, null),
        )

    @Test
    fun `only opening and leaving a named app is told`() =
        check(
            named("bank"),
            listOf(0L to home, 1L to chat, 2L to bank, 3L to home, 4L to chat),
            2L to changed(bank, chat),
            3L to changed(home, bank),
        )

    @Test
    fun `an app that the manifest does not list is never named`() =
        check(
            named("bank", graceMs = 60, others = Others.UNNAMED),
            listOf(0L to chat, 1L to bank, 2L to chat, 62L to home),
            1L to changed(bank, null),
            2L to changed(null, bank),
            62L to ended(null, bank),
        )

    @Test
    fun `leaving is told at once and again when the grace has passed`() =
        check(
            named("bank", graceMs = 60),
            listOf(0L to bank, 10L to chat, 60L to home, 70L to home, 200L to home),
            0L to changed(bank, null),
            10L to changed(chat, bank),
            70L to ended(home, bank),
        )

    @Test
    fun `coming back within the grace ends it silently`() =
        check(
            named("bank", graceMs = 60),
            listOf(0L to bank, 10L to chat, 69L to bank, 80L to bank),
            0L to changed(bank, null),
            10L to changed(chat, bank),
            69L to changed(bank, chat),
        )

    @Test
    fun `a grace that passed unseen is over before its app is back`() =
        check(
            named("bank", graceMs = 60),
            listOf(0L to bank, 10L to chat, 500L to bank),
            0L to changed(bank, null),
            10L to changed(chat, bank),
            500L to ended(chat, bank),
            500L to changed(bank, chat),
        )

    @Test
    fun `each named app has its own grace`() =
        check(
            named("bank", "shop", graceMs = 60),
            listOf(0L to bank, 10L to shop, 20L to home, 70L to home, 80L to home),
            0L to changed(bank, null),
            10L to changed(shop, bank),
            20L to changed(home, shop),
            70L to ended(home, bank),
            80L to ended(home, shop),
        )

    @Test
    fun `a named app in a work profile is another app`() {
        val work = FrontApp(UserPackage(UserId(10), "bank"), isHome = false)
        check(
            named("bank", graceMs = 60),
            listOf(0L to bank, 1L to work, 61L to work),
            0L to changed(bank, null),
            1L to changed(work, bank),
            61L to ended(work, bank),
        )
    }

    @Test
    fun `ending the wait early is told as skipped, once`() =
        checkSeen(
            named("bank", graceMs = 60),
            listOf(
                0L to Seen(Front(bank), GraceAsks()),
                10L to Seen(Front(home), GraceAsks()),
                20L to Seen(Front(home), GraceAsks(skips = 1)),
                90L to Seen(Front(home), GraceAsks(skips = 1)),
            ),
            0L to changed(bank, null),
            10L to changed(home, bank),
            20L to skipped(home, bank),
        )

    @Test
    fun `a minute more moves the end, and never past the longest grace`() {
        val seen = Seen(Front(home), GraceAsks())
        val left = Known(bank, emptyMap(), GraceAsks()).after(seen, 0, named("bank", graceMs = MINUTE_MS)).known
        val added = left.after(Seen(Front(home), GraceAsks(minutes = 1)), 10, named("bank", graceMs = MINUTE_MS))
        assertEquals(2 * MINUTE_MS, added.wakeAtMs)
        val most = left.after(Seen(Front(home), GraceAsks(minutes = 99)), 10, named("bank", graceMs = MINUTE_MS))
        assertEquals(10 + GRACE_MS_MAX, most.wakeAtMs)
    }

    @Test
    fun `a grace ends though nothing else changes`() = runBlocking {
        val seen = MutableStateFlow(Seen(Front(bank), GraceAsks()))
        val told = Channel<AppChange>(Channel.UNLIMITED)
        val telling = launch {
            tell(seen, named("bank", graceMs = 20), { System.nanoTime() / 1_000_000 }) { step ->
                step.changes.forEach { told.trySend(it) }
            }
        }
        try {
            withTimeout(WAIT_MS_MAX) {
                assertEquals(changed(bank, null), told.receive())
                seen.value = Seen(Front(home), GraceAsks())
                assertEquals(changed(home, bank), told.receive())
                assertEquals(ended(home, bank), told.receive())
            }
        } finally {
            telling.cancel()
        }
    }

    private val everyKind =
        listOf(
            Asked.EveryApp,
            Asked.Listed(graceMs = null),
            Asked.Listed(graceMs = MINUTE_MS),
            Asked.Chosen(setOf("bank", "shop"), graceMs = null),
            Asked.Chosen(setOf("bank"), graceMs = MINUTE_MS),
        )

    @Test
    fun `what was asked for reads back as it was stored`() = everyKind.forEach {
        assertEquals(it, askedOf(it.stored()))
    }

    @Test fun `a damaged record asks for nothing`() = listOf("{", "{}").forEach { assertNull(askedOf(it)) }

    private fun manifest(fields: String) =
        (ManifestLoader.load(
                """return { id = "x", name = "X", version = "1", api = 6, hooks = { on_app_changed = true }, $fields }"""
            ) as ManifestResult.Ok)
            .manifest

    @Test
    fun `each permission only listens for what it is for`() {
        val listed = manifest("""capabilities = { "foreground" }, watch_apps = { "bank" }""")
        assertEquals(named("bank", others = Others.UNNAMED), Asked.Listed(graceMs = null).listening(listed))
        assertNull(Asked.EveryApp.listening(listed))
        assertNull(Asked.Chosen(setOf("chat"), graceMs = null).listening(listed))

        val any = manifest("""capabilities = { "foreground.any" }""")
        assertEquals(named("chat"), Asked.Chosen(setOf("chat"), graceMs = null).listening(any))
        assertEquals(Listening.EveryApp, Asked.EveryApp.listening(any))
        assertNull(Asked.Listed(graceMs = null).listening(any))
    }

    private fun app(name: String) = FrontApp(UserPackage(UserId(0), name), isHome = false)

    private companion object {
        const val WAIT_MS_MAX = 5_000L
    }
}
