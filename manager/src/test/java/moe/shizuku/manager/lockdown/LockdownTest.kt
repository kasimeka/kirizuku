package moe.shizuku.manager.lockdown

import moe.shizuku.manager.ext.foreground.FrontApp
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LockdownTest {
    private val mail = app("a.mail")
    private val workMail = app("a.mail", user = 10)
    private val game = app("a.game")
    private val store = app("a.store")
    private val phone = app("a.phone")
    private val everything = setOf(mail, workMail, game, store, phone)
    private val others = Unsuspendable(guarded = setOf("a.settings"), harmless = setOf("a.phone", "a.system"))

    private fun app(name: String, user: Int = 0) = UserPackage(UserId(user), name)

    private fun front(app: UserPackage, isHome: Boolean = false) = FrontApp(app, isHome)

    private fun apps(suspended: Set<UserPackage> = emptySet()) =
        PhoneApps(everything, suspended, needed = setOf("a.phone"), otherCopies = emptySet())

    @Test
    fun `the chosen apps are locked, and the stores with them`() {
        assertEquals(setOf(mail, store), LockdownScope.AllBut(setOf(mail)).appsToSuspend(apps(), setOf("a.store")))
    }

    @Test
    fun `the copy in the other profile is an app of its own`() {
        assertEquals(setOf(workMail), LockdownScope.AllBut(setOf(workMail)).appsToSuspend(apps(), emptySet()))
    }

    @Test
    fun `with only one app left, every other is locked but those the phone needs`() {
        assertEquals(setOf(mail, workMail, store), LockdownScope.Only(game).appsToSuspend(apps(), emptySet()))
    }

    @Test
    fun `an app that was locked before is not this lockdown's to bring back`() {
        val scope = LockdownScope.AllBut(setOf(mail, game))
        assertEquals(setOf(game), scope.appsToSuspend(apps(suspended = setOf(mail)), emptySet()))
    }

    @Test
    fun `a chosen app that is gone, or that the phone needs, is left alone`() {
        val scope = LockdownScope.AllBut(setOf(app("a.gone"), phone))
        assertEquals(emptySet<UserPackage>(), scope.appsToSuspend(apps(), emptySet()))
    }

    @Test
    fun `this app's copy in another profile is always locked, and the one here never`() {
        val own = app("a.kirizuku")
        val copy = app("a.kirizuku", user = 10)
        val phoneNow = PhoneApps(everything + own + copy, emptySet(), setOf("a.kirizuku"), otherCopies = setOf(copy))
        assertEquals(setOf(mail, copy), LockdownScope.AllBut(setOf(mail)).appsToSuspend(phoneNow, emptySet()))
        assertTrue(copy in LockdownScope.Only(game).appsToSuspend(phoneNow, emptySet()))
        assertFalse(own in LockdownScope.Only(game).appsToSuspend(phoneNow, emptySet()))
    }

    @Test
    fun `a chosen app that the phone needs is named as still open`() =
        assertEquals(setOf(phone), LockdownScope.AllBut(setOf(phone, mail)).keptOpen(apps()))

    @Test
    fun `Android's settings close while chosen apps are locked, and nothing else does`() {
        val scope = LockdownScope.AllBut(setOf(mail))
        assertEquals(Reaction.GO_HOME, scope.reactionTo(front(app("a.settings")), others))
        assertEquals(Reaction.GO_HOME, scope.reactionTo(front(app("a.settings", user = 10)), others))
        assertEquals(Reaction.LEAVE, scope.reactionTo(front(game), others))
        assertEquals(Reaction.LEAVE, scope.reactionTo(front(app("a.home"), isHome = true), others))
    }

    @Test
    fun `the only app comes back from everything but calls and the system`() {
        val scope = LockdownScope.Only(game)
        assertEquals(Reaction.LEAVE, scope.reactionTo(front(game), others))
        assertEquals(Reaction.LEAVE, scope.reactionTo(front(phone), others))
        assertEquals(Reaction.BRING_BACK, scope.reactionTo(front(app("a.home"), isHome = true), others))
        assertEquals(Reaction.BRING_BACK, scope.reactionTo(front(app("a.settings")), others))
        assertEquals(Reaction.BRING_BACK, scope.reactionTo(front(app("a.game", user = 10)), others))
    }

    @Test
    fun `the lock screen is left alone`() {
        assertEquals(Reaction.LEAVE, LockdownScope.Only(game).reactionTo(null, others))
        assertEquals(Reaction.LEAVE, LockdownScope.AllBut(setOf(mail)).reactionTo(null, others))
    }

    @Test
    fun `a lockdown is read back as it was written`() {
        val owner = checkNotNull(ExtensionId.parse("privacy-manager"))
        for (scope in listOf(LockdownScope.AllBut(setOf(mail, workMail)), LockdownScope.Only(workMail))) {
            val lockdown = Lockdown(owner, scope, setOf(mail, workMail))
            assertEquals(lockdown, parseLockdown(lockdown.stored()))
        }
    }

    @Test
    fun `what is no lockdown is none`() {
        for (stored in listOf("", "{}", "[]", """{"owner":"x y","locked":[],"suspended":[]}""")) {
            assertNull(parseLockdown(stored))
        }
    }

    @Test
    fun `the phone is not left with what it needs anyway, nor with Android's settings`() {
        val settings = app("a.settings")
        val phoneNow =
            PhoneApps(everything + settings, suspended = emptySet(), setOf("a.phone"), otherCopies = emptySet())
        assertTrue(phoneNow.canBeLeftWith(game, others))
        assertFalse(phoneNow.canBeLeftWith(phone, others))
        assertFalse(phoneNow.canBeLeftWith(settings, others))
        assertFalse(phoneNow.canBeLeftWith(app("a.gone"), others))
    }

    @Test
    fun `whoever comes back to the way out is asked again`() {
        val open = UnlockStep.entries.filter { it.canOpenApp }
        assertEquals(listOf(UnlockStep.NOT_STARTED, UnlockStep.STILL_LOCKED), open)
        assertEquals(emptyList<UnlockStep>(), UnlockStep.entries.filter { it.onceOutOfSight().canOpenApp })
        assertEquals(UnlockStep.STARTING, UnlockStep.STARTING.onceOutOfSight())
    }
}
