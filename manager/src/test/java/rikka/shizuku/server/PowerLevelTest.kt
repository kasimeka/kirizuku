package rikka.shizuku.server

import org.junit.Assert.assertEquals
import org.junit.Test

class PowerLevelTest {
    private val undecided = LevelGrants(adb = null, root = null)
    private val both = LevelGrants(adb = Allowed, root = Allowed)

    @Test
    fun allowingRootAllowsAdbToo() {
        assertEquals(both, undecided.decided(PowerLevel.ROOT, Allowed))
        assertEquals(both, LevelGrants(adb = Denied, root = null).decided(PowerLevel.ROOT, Allowed))
    }

    @Test
    fun refusingRootLeavesAdbAsItWas() {
        assertEquals(LevelGrants(adb = Allowed, root = Denied), both.decided(PowerLevel.ROOT, Denied))
        assertEquals(LevelGrants(adb = Allowed, root = null), both.decided(PowerLevel.ROOT, null))
    }

    @Test
    fun takingAdbAwayTakesRootToo() {
        assertEquals(undecided, both.decided(PowerLevel.ADB, null))
        assertEquals(LevelGrants(adb = Denied, root = null), both.decided(PowerLevel.ADB, Denied))
    }

    @Test
    fun adbAloneSaysNothingAboutRoot() {
        assertEquals(LevelGrants(adb = Allowed, root = null), undecided.decided(PowerLevel.ADB, Allowed))
        assertEquals(
            LevelGrants(adb = null, root = Denied),
            LevelGrants(adb = Allowed, root = Denied).decided(PowerLevel.ADB, null),
        )
    }

    @Test
    fun aServerKnowsWhatItHasAndWhoStartedIt() {
        assertEquals(ServerPower.ROOT, ServerPower.of(uid = 0, startedBy = "root"))
        assertEquals(ServerPower.ROOT_DROPPED, ServerPower.of(uid = 2000, startedBy = "root"))
        assertEquals(ServerPower.ADB, ServerPower.of(uid = 2000, startedBy = null))
    }
}
