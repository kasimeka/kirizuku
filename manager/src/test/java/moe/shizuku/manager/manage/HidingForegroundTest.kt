package moe.shizuku.manager.manage

import android.app.usage.UsageEvents
import moe.shizuku.manager.manage.HidingForeground.TopActivity
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the watch thinks is in front decides whether a target app sees the truth, and the way this goes wrong is quiet:
 * a pause read as the app leaving puts every setting back while the app is still on screen.
 */
class HidingForegroundTest {

    private val resumed = UsageEvents.Event.ACTIVITY_RESUMED
    private val paused = UsageEvents.Event.ACTIVITY_PAUSED
    private val owner = UserId(0)
    private val island = UserId(13)

    private fun fold(vararg events: Triple<Int, String, String?>, start: TopActivity? = null) =
        events.fold(start) { top, (type, pkg, cls) ->
            HidingForeground.foldForegroundEvent(top, type, pkg, cls)
        }

    @Test
    fun `an app that comes to the front is in front`() {
        val top =
            fold(
                Triple(paused, "launcher", ".Home"),
                Triple(resumed, "target", ".Splash"),
            )
        assertEquals("target", top?.packageName)
    }

    @Test
    fun `a splash paused after the main screen resumed does not take the app away`() {
        val top =
            fold(
                Triple(resumed, "target", ".Splash"),
                Triple(resumed, "target", ".Main"),
                Triple(paused, "target", ".Splash"),
            )
        assertEquals(TopActivity("target", ".Main"), top)
    }

    @Test
    fun `the activity on top pausing leaves nothing in front`() {
        val top =
            fold(
                Triple(resumed, "target", ".Main"),
                Triple(paused, "target", ".Main"),
            )
        assertNull(top)
    }

    @Test
    fun `another app pausing does not touch what is in front`() {
        val top =
            fold(
                Triple(resumed, "target", ".Main"),
                Triple(paused, "manager", ".MainActivity"),
            )
        assertEquals("target", top?.packageName)
    }

    @Test
    fun `without class names the package is compared, as before`() {
        val top =
            fold(
                Triple(resumed, "target", null),
                Triple(paused, "target", ".Main"),
            )
        assertNull(top)
    }

    @Test
    fun `the activity dump names the user whose copy is in front`() {
        assertEquals(
            UserPackage(island, "com.bank"),
            HidingForeground.foregroundOfDump("topResumedActivity=ActivityRecord{91967062 u13 com.bank/.Main t429}"),
        )
        assertEquals(
            UserPackage(owner, "com.example"),
            HidingForeground.foregroundOfDump(
                "mResumedActivity: ActivityRecord{1a2b u0 com.example/.MainActivity t12}"
            ),
        )
    }

    @Test
    fun `no resumed activity in the dump is nothing in front`() {
        fun isOwnerAsked(top: String) = HidingForeground.isOwnerAsked("topResumedActivity=ActivityRecord{9 u0 $top t4}")
        assertEquals(true, isOwnerAsked("com.android.settings/.password.ConfirmLockPassword"))
        assertEquals(true, isOwnerAsked("com.android.settings/.password.ConfirmDeviceCredentialActivity"))
        assertEquals(false, isOwnerAsked("com.android.settings/.Settings"))
        assertEquals(false, isOwnerAsked("com.bank/.ConfirmLockPassword"))
        assertNull(HidingForeground.foregroundOfDump(null))
        assertNull(HidingForeground.foregroundOfDump("topResumedActivity=null"))
    }

    @Test
    fun `the dump is read only while a list holds another user's copy`() {
        assertFalse(HidingForeground.readsDump(emptySet(), self = owner))
        assertFalse(HidingForeground.readsDump(setOf(UserPackage(owner, "com.bank")), self = owner))
        assertTrue(
            HidingForeground.readsDump(
                setOf(UserPackage(owner, "com.bank"), UserPackage(island, "com.bank")),
                self = owner,
            )
        )
    }

    @Test
    fun `another user's copy named by the dump wins over the usage events, which only see this user`() {
        val usage = UserPackage(owner, "com.launcher")
        val work = UserPackage(island, "com.bank")
        assertEquals(work, HidingForeground.combined(fromUsage = usage, fromDump = work, self = owner))
        assertEquals(work, HidingForeground.combined(fromUsage = null, fromDump = work, self = owner))
    }

    @Test
    fun `for this user's apps the usage events still answer, and a dump that failed changes nothing`() {
        val usage = UserPackage(owner, "com.bank")
        assertEquals(
            usage,
            HidingForeground.combined(fromUsage = usage, fromDump = UserPackage(owner, "com.other"), self = owner),
        )
        assertEquals(usage, HidingForeground.combined(fromUsage = usage, fromDump = null, self = owner))
    }

    @Test
    fun `events other than resume and pause change nothing`() {
        val start = TopActivity("target", ".Main")
        val top =
            HidingForeground.foldForegroundEvent(
                start,
                UsageEvents.Event.ACTIVITY_STOPPED,
                "target",
                ".Splash",
            )
        assertEquals(start, top)
    }
}
