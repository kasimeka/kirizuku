package moe.shizuku.manager.manage

import moe.shizuku.manager.manage.HidingWatchCore.WatchDelay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Passes driven with a fake clock, through [HidingGrace.pass] only. */
class HidingGraceTest {

    private val minute = GraceMinutes.MS_PER_MINUTE
    private val bank = "com.bank"
    private val shop = "com.shop"
    private val upi = "com.upi"

    private fun minutes(n: Int): Grace = Grace.For(requireNotNull(GraceMinutes.of(n)))

    /** One watch, its state carried from pass to pass, its clock moved by hand. */
    private inner class Watch(var listed: Map<String, Grace> = mapOf(bank to Grace.DEFAULT)) {
        var state = GraceState.EMPTY
        var now = 1_000_000L
        lateinit var last: GracePass

        fun pass(
            front: String?,
            closed: Set<String> = emptySet(),
            requests: Set<GraceRequest> = emptySet(),
        ): GracePass =
            HidingGrace.pass(state, GraceObservation(ElapsedMs(now), front, listed, closed, requests)).also {
                state = it.state
                last = it
            }

        fun advance(ms: Long) {
            now += ms
        }

        fun deadline(afterMs: Long) = Deadline(now + afterMs)
    }

    @Test
    fun `with nothing stored every listed app gets one minute`() {
        assertEquals(minutes(1), HidingGrace.graceFor(bank, Grace.DEFAULT, emptyMap()))
        assertEquals(Grace.DEFAULT, Grace.parse(null) ?: Grace.DEFAULT)
    }

    @Test
    fun `only the same holds ending later count as extended`() {
        val one = HoldNotice(listOf(bank), Deadline(minute))
        val later = HoldNotice(listOf(bank), Deadline(2 * minute))
        assertEquals(Deadline(2 * minute), HidingGrace.extendedTo(one, later))
        assertNull(HidingGrace.extendedTo(one, one))
        assertNull(HidingGrace.extendedTo(later, one))
        assertNull(HidingGrace.extendedTo(one, HoldNotice(listOf(bank, shop), Deadline(2 * minute))))
        assertNull(HidingGrace.extendedTo(null, later))
    }

    @Test
    fun `an override wins over the default`() {
        assertEquals(minutes(5), HidingGrace.graceFor(bank, Grace.DEFAULT, mapOf(bank to minutes(5))))
        assertEquals(Grace.Off, HidingGrace.graceFor(bank, minutes(3), mapOf(bank to Grace.Off)))
        assertEquals(minutes(3), HidingGrace.graceFor(shop, minutes(3), mapOf(bank to Grace.Off)))
    }

    @Test
    fun `a default of off holds nothing once the app leaves`() {
        val watch = Watch(listed = mapOf(bank to Grace.Off))
        assertEquals(setOf(bank), watch.pass(bank).hideFor)
        val left = watch.pass(upi)
        assertEquals(emptySet<String>(), left.hideFor)
        assertEquals(emptyMap<String, Deadline>(), left.holds)
        assertEquals(WatchDelay.WaitForEvent, left.next)
    }

    @Test
    fun `grace minutes are only 1 to 30, and stored text parses back`() {
        assertNull(GraceMinutes.of(0))
        assertNull(GraceMinutes.of(31))
        assertEquals(30, GraceMinutes.of(30)?.value)
        assertEquals(30, GraceMinutes.all.size)
        listOf(Grace.Off, minutes(1), minutes(30)).forEach { assertEquals(it, Grace.parse(Grace.render(it))) }
        assertNull(Grace.parse("0"))
        assertNull(Grace.parse("x"))
    }

    @Test
    fun `overrides round trip, and a broken entry is dropped`() {
        val overrides = mapOf(bank to Grace.Off, shop to minutes(7))
        assertEquals(overrides, Grace.parseOverrides(Grace.renderOverrides(overrides)))
        assertEquals(mapOf(bank to minutes(2)), Grace.parseOverrides(setOf("$bank=2", "$shop=99", "=4", "nothing")))
    }

    @Test
    fun `a listed app in front is armed with a full grace and nothing counts down`() {
        val watch = Watch()
        val pass = watch.pass(bank)
        assertEquals(mapOf(bank to watch.deadline(minute)), pass.holds)
        assertEquals(setOf(bank), pass.hideFor)
        assertEquals(WatchDelay.WaitForEvent, pass.next)
        assertEquals(emptyList<HoldChange>(), pass.changes)
    }

    @Test
    fun `the countdown starts when the app leaves, however long it was in front`() {
        val watch = Watch()
        watch.pass(bank)
        watch.advance(5 * minute)
        val left = watch.pass(upi)
        assertEquals(mapOf(bank to watch.deadline(minute)), left.holds)
        assertEquals(setOf(bank), left.hideFor)
        assertEquals(WatchDelay.PollAfter(minute), left.next)
        assertEquals(listOf(HoldChange.Started(bank, GraceMinutes.ONE)), left.changes)

        watch.advance(5_000)
        assertEquals(emptyList<HoldChange>(), watch.pass(upi).changes)
    }

    @Test
    fun `returning winds the grace back to full`() {
        val watch = Watch()
        watch.pass(bank)
        watch.pass(upi)
        watch.advance(50_000)
        watch.pass(bank)
        watch.pass(upi)
        assertEquals(mapOf(bank to watch.deadline(minute)), watch.last.holds)
    }

    @Test
    fun `a hold ends at its deadline`() {
        val watch = Watch()
        watch.pass(bank)
        watch.pass(upi)
        watch.advance(minute - 1)
        assertEquals(setOf(bank), watch.pass(upi).hideFor)
        watch.advance(1)
        val expired = watch.pass(upi)
        assertEquals(emptySet<String>(), expired.hideFor)
        assertEquals(listOf(HoldChange.Ended(bank, EXPIRED)), expired.changes)
        assertEquals(WatchDelay.WaitForEvent, expired.next)
    }

    @Test
    fun `nothing in front ends no hold`() {
        val watch = Watch()
        watch.pass(bank)
        watch.pass(null)
        watch.advance(30_000)
        assertEquals(setOf(bank), watch.pass(null).hideFor)
    }

    @Test
    fun `closing the app ends its hold at once`() {
        val watch = Watch()
        watch.pass(bank)
        watch.pass(upi)
        val closed = watch.pass(upi, closed = setOf(bank))
        assertEquals(emptySet<String>(), closed.hideFor)
        assertEquals(listOf(HoldChange.Ended(bank, CLOSED_BY_USER)), closed.changes)
    }

    @Test
    fun `restore now ends every hold`() {
        val watch = Watch(listed = mapOf(bank to Grace.DEFAULT, shop to minutes(5)))
        watch.pass(bank)
        watch.pass(shop)
        watch.pass(upi)
        val restored = watch.pass(upi, requests = setOf(GraceRequest.RESTORE_NOW))
        assertEquals(emptySet<String>(), restored.hideFor)
        assertEquals(
            setOf(HoldChange.Ended(bank, RESTORED_NOW), HoldChange.Ended(shop, RESTORED_NOW)),
            restored.changes.toSet(),
        )
    }

    @Test
    fun `an app dropped from its list loses its hold`() {
        val watch = Watch(listed = mapOf(bank to Grace.DEFAULT, shop to Grace.DEFAULT))
        watch.pass(bank)
        watch.pass(upi)
        watch.listed = mapOf(shop to Grace.DEFAULT)
        val dropped = watch.pass(upi)
        assertEquals(emptySet<String>(), dropped.hideFor)
        assertEquals(listOf(HoldChange.Ended(bank, UNLISTED)), dropped.changes)
    }

    @Test
    fun `plus one minute moves each hold a minute later`() {
        val watch = Watch(listed = mapOf(bank to Grace.DEFAULT, shop to minutes(5)))
        watch.pass(bank)
        val bankUntil = watch.deadline(minute)
        watch.pass(shop)
        val shopUntil = watch.deadline(5 * minute)
        watch.pass(upi)
        val extended = watch.pass(upi, requests = setOf(GraceRequest.ADD_MINUTE))
        val later =
            mapOf(bank to Deadline(bankUntil.elapsedMs + minute), shop to Deadline(shopUntil.elapsedMs + minute))
        assertEquals(later, extended.holds)
        assertEquals(later.map { (app, until) -> HoldChange.Extended(app, until) }.toSet(), extended.changes.toSet())
    }

    @Test
    fun `plus one minute is capped at 30 minutes from now`() {
        val watch = Watch(listed = mapOf(bank to minutes(30)))
        watch.pass(bank)
        watch.pass(upi)
        watch.advance(30_000)
        watch.pass(upi, requests = setOf(GraceRequest.ADD_MINUTE))
        val capped = watch.pass(upi, requests = setOf(GraceRequest.ADD_MINUTE))
        assertEquals(mapOf(bank to watch.deadline(30 * minute)), capped.holds)
    }

    @Test
    fun `plus one minute with no hold does nothing`() {
        val watch = Watch()
        val pass = watch.pass(upi, requests = setOf(GraceRequest.ADD_MINUTE))
        assertEquals(emptyMap<String, Deadline>(), pass.holds)
        assertEquals(emptyList<HoldChange>(), pass.changes)
    }

    @Test
    fun `a non-listed app in front does not end holds`() {
        val watch = Watch()
        watch.pass(bank)
        repeat(5) {
            watch.advance(10_000)
            assertEquals(setOf(bank), watch.pass(upi).hideFor)
        }
    }

    @Test
    fun `two apps keep their own deadlines`() {
        val watch = Watch(listed = mapOf(bank to minutes(10), shop to minutes(1)))
        watch.pass(bank)
        val bankUntil = watch.deadline(10 * minute)
        watch.pass(shop)
        val shopUntil = watch.deadline(minute)
        val both = watch.pass(upi)
        assertEquals(mapOf(bank to bankUntil, shop to shopUntil), both.holds)
        assertEquals(setOf(bank, shop), both.hideFor)
        assertEquals(WatchDelay.PollAfter(minute), both.next)

        watch.advance(minute)
        val shopDone = watch.pass(upi)
        assertEquals(setOf(bank), shopDone.hideFor)
        assertEquals(WatchDelay.PollAfter(9 * minute), shopDone.next)
    }

    @Test
    fun `an app with grace off does not touch other holds`() {
        val watch = Watch(listed = mapOf(bank to Grace.DEFAULT, shop to Grace.Off))
        watch.pass(bank)
        val bankUntil = watch.deadline(minute)
        assertEquals(setOf(bank, shop), watch.pass(shop).hideFor)
        val shopGone = watch.pass(upi)
        assertEquals(mapOf(bank to bankUntil), shopGone.holds)
        assertEquals(setOf(bank), shopGone.hideFor)
    }

    @Test
    fun `next wakes at the earliest deadline of a hold counting down`() {
        val watch = Watch(listed = mapOf(bank to minutes(3), shop to minutes(2)))
        watch.pass(shop)
        watch.advance(10_000)
        val bankInFront = watch.pass(bank)
        // The app in front renews its own deadline, so only the shop's counts.
        assertEquals(WatchDelay.PollAfter(2 * minute), bankInFront.next)
        assertEquals(watch.state.holds.getValue(shop), HidingGrace.wakeAt(watch.state))
    }

    @Test
    fun `no hold, no notification`() {
        assertNull(HidingGrace.notice(GraceState.EMPTY))
    }

    @Test
    fun `the only held app in front shows no notification`() {
        val watch = Watch()
        watch.pass(bank)
        assertNull(HidingGrace.notice(watch.state))
    }

    @Test
    fun `one held app is named and counted down to`() {
        val watch = Watch()
        watch.pass(bank)
        val until = watch.deadline(minute)
        watch.pass(upi)
        assertEquals(HoldNotice(listOf(bank), until), HidingGrace.notice(watch.state))
    }

    @Test
    fun `several held apps are named by deadline and counted down to the last`() {
        val watch = Watch(listed = mapOf(bank to minutes(10), shop to minutes(1), upi to minutes(5)))
        watch.pass(bank)
        val bankUntil = watch.deadline(10 * minute)
        watch.pass(shop)
        watch.pass(upi)
        // The UPI app is in front, so it is held but not named.
        assertEquals(HoldNotice(listOf(shop, bank), bankUntil), HidingGrace.notice(watch.state))
        watch.pass("com.launcher")
        val notice = requireNotNull(HidingGrace.notice(watch.state))
        assertEquals(listOf(shop, upi, bank), notice.apps)
        assertEquals(bankUntil, notice.endsAt)
        assertTrue(notice.apps.size == watch.state.holds.size)
    }
}
