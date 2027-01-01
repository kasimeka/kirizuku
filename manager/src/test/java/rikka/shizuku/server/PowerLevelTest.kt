package rikka.shizuku.server

import org.junit.Assert.assertEquals
import org.junit.Test

class PowerLevelTest {
    private val allowed = Decision.Allowed(SignerSha256.parseOrNull("ab".repeat(32)))
    private val timed = Decision.Timed(checkNotNull(allowed.signer), PersistedLease(1, 1, "boot"))
    private val undecided = LevelDecisions(adb = Undecided, root = Undecided)
    private val both = LevelDecisions(adb = allowed, root = allowed)

    @Test
    fun allowingRootAllowsAdbToo() {
        assertEquals(both, undecided.decided(ROOT, allowed))
        assertEquals(both, LevelDecisions(adb = Denied, root = Undecided).decided(ROOT, allowed))
    }

    @Test
    fun allowingRootForGoodOutlastsATimeThatAdbHad() =
        assertEquals(both, LevelDecisions(adb = timed, root = Undecided).decided(ROOT, allowed))

    @Test
    fun allowingRootLeavesAnAdbPermissionWithTheSignerItHas() {
        val older = Decision.Allowed(signer = null)
        assertEquals(LevelDecisions(older, allowed), LevelDecisions(older, Undecided).decided(ROOT, allowed))
    }

    @Test
    fun allowingRootAfterAChangeOfSignerAllowsAdbToTheNewOne() {
        val before = Decision.Allowed(SignerSha256.parseOrNull("cd".repeat(32)))
        assertEquals(both, LevelDecisions(adb = before, root = Denied).decided(ROOT, allowed))
    }

    @Test
    fun refusingRootLeavesAdbAsItWas() {
        assertEquals(LevelDecisions(adb = allowed, root = Denied), both.decided(ROOT, Denied))
        assertEquals(LevelDecisions(adb = allowed, root = Undecided), both.decided(ROOT, Undecided))
    }

    @Test
    fun takingAdbAwayTakesRootToo() {
        assertEquals(undecided, both.decided(ADB, Undecided))
        assertEquals(LevelDecisions(adb = Denied, root = Undecided), both.decided(ADB, Denied))
        assertEquals(undecided, LevelDecisions(adb = allowed, root = timed).decided(ADB, Undecided))
    }

    @Test
    fun aRootServerStartsWithoutTheRootOfAnAppThatLostAdbMeanwhile() {
        for (adb in listOf(Undecided, Denied, timed)) {
            assertEquals(
                RootAtStart.TAKEN_AWAY,
                LevelDecisions(adb, root = allowed).rootAtStart(isAdbKnown = true, isWhoLostRootKnown = true),
            )
        }
        val kept = listOf(both, LevelDecisions(Undecided, timed), LevelDecisions(Undecided, Denied))
        for (decisions in kept + LevelDecisions(Undecided, root = null)) {
            for (isAdbKnown in listOf(true, false)) assertEquals(
                RootAtStart.STANDS,
                decisions.rootAtStart(isAdbKnown, isWhoLostRootKnown = true),
            )
        }
    }

    @Test
    fun rootIsHeldBackAndNotForgottenWhenNobodyKnowsWhoMayUseAdb() =
        assertEquals(
            RootAtStart.HELD_BACK,
            LevelDecisions(Undecided, allowed).rootAtStart(isAdbKnown = false, isWhoLostRootKnown = true),
        )

    @Test
    fun nobodyHasRootWhenItIsNotKnownWhoLostIt() {
        fun atStart(root: Decision) =
            LevelDecisions(allowed, root).rootAtStart(isAdbKnown = true, isWhoLostRootKnown = false)
        assertEquals(RootAtStart.HELD_BACK, atStart(allowed))
        assertEquals("it is soon over anyway", RootAtStart.TAKEN_AWAY, atStart(timed))
        assertEquals("a no goes on holding", RootAtStart.STANDS, atStart(Denied))
    }

    /** Or a later start would find it in the file, and the app would have root that nobody gave it since. */
    @Test
    fun rootThatIsHeldBackEndsWithAnyDecisionAboutAdb() {
        for (decision in listOf(allowed, Denied, Undecided)) {
            val after = undecided.decided(ADB, decision)
            assertEquals(Decision.Undecided, after.root)
            assertEquals(PowerLevel.ROOT, undecided.following(ADB, after, isRootHeldBack = true))
            assertEquals(null, undecided.following(ADB, after, isRootHeldBack = false))
        }
    }

    @Test
    fun adbAloneSaysNothingAboutRoot() {
        assertEquals(LevelDecisions(adb = allowed, root = Undecided), undecided.decided(ADB, allowed))
        assertEquals(LevelDecisions(adb = allowed, root = null), LevelDecisions(Undecided, null).decided(ADB, allowed))
        assertEquals(
            LevelDecisions(adb = Undecided, root = Denied),
            LevelDecisions(adb = allowed, root = Denied).decided(ADB, Undecided),
        )
    }

    /** Also of an app that was allowed as root only once, which is saved nowhere. */
    @Test
    fun takingAdbAwayEndsWhatRunsAsRootAndNotTheOtherWayRound() {
        assertEquals(true, endsWork(ADB, own = ROOT))
        assertEquals(true, endsWork(ROOT, own = ROOT))
        assertEquals(true, endsWork(ADB, own = ADB))
        assertEquals(false, endsWork(ROOT, own = ADB))
    }

    @Test
    fun aServerKnowsWhatItHasAndWhoStartedIt() {
        assertEquals(ServerPower.ROOT, ServerPower.of(uid = 0, startedBy = "root"))
        assertEquals(ServerPower.ROOT_DROPPED, ServerPower.of(uid = 2000, startedBy = "root"))
        assertEquals(ServerPower.ADB, ServerPower.of(uid = 2000, startedBy = null))
    }
}
