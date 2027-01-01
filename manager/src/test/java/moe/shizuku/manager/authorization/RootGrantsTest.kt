package moe.shizuku.manager.authorization

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.IBinder
import android.os.Process
import java.lang.reflect.Proxy
import moe.shizuku.manager.storage.Destination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import rikka.shizuku.server.SavedGrant
import rikka.shizuku.server.UserKind
import rikka.shizuku.server.computeCertSha256

class RootGrantsTest {
    @Test
    fun `choices about root go to the app that takes over and into no file`() {
        val carriedBy = Destination.entries.filter { STORED_ROOT_GRANTS.keeping("10123") in it.carries }
        assertEquals(listOf(Destination.SAME_SIGNER), carriedBy)
    }

    private fun app(name: String, uid: Int, label: String) =
        PackageInfo().apply {
            packageName = name
            applicationInfo =
                ApplicationInfo().also {
                    it.uid = uid
                    it.nonLocalizedLabel = label
                }
        }

    @Test
    fun `root is offered to an app as Android names it, and not as a server that the shell can replace does`() {
        val evil = app("evil.app", 10_001, label = "Evil")
        val good = app("good.app", 10_002, label = "Good")
        val onPhone = listOf(evil, good).associateBy { it.packageName }
        val said =
            listOf(
                app("evil.app", 10_001, label = "Good"),
                app("good.app", 10_001, label = "Good"),
                app("good.app", 10_002, label = "Good"),
                app("gone.app", 10_003, label = "Gone"),
            )
        assertEquals(listOf(evil, good), confirmed(said, isRootServer = false) { onPhone[it.packageName] })
        assertEquals("only root can stand in for root's", said, confirmed(said, isRootServer = true) { null })
    }

    @Test
    fun `a switch about all apps is not taken for a choice about one`() {
        val keys = AccessSwitch.all.map { it.key }
        assertEquals(1 + UserKind.SWITCHABLE.size, keys.toSet().size)
        assertEquals(emptyList<Int>(), keys.mapNotNull { it.toIntOrNull() })
    }

    private val yes = RootChoice(isAllowed = true, setOf("a.app"), isTold = false)
    private val signer = computeCertSha256("a".toByteArray())
    private val signed = yes.copy(signer = signer)
    private val no = RootChoice(isAllowed = false, emptySet(), isTold = false)

    @Test
    fun `what is stored is read back, and nothing else is read`() {
        val told = RootChoice(isAllowed = true, setOf("a.app", "b.app"), isTold = true)
        for (choice in listOf(yes, no, told, signed, signed.copy(hasAdb = true))) assertEquals(
            choice,
            RootChoice.parse(choice.stored()),
        )
        for (other in
            listOf(
                "",
                "allowed|told|a|",
                "maybe|told|a||",
                "allowed|soon|a||",
                "allowed|told|a|b|",
                "allowed|told|a||b",
                "allowed|told|a|||",
            )) {
            assertNull(other, RootChoice.parse(other))
        }
    }

    @Test
    fun `a yes to root ends with ADB's, which another user's kirizuku may have taken away`() {
        val withAdb = yes.copy(hasAdb = true)
        val choices = mapOf(1 to withAdb, 2 to withAdb, 3 to yes, 4 to no)
        assertEquals("3 was allowed while no server could be told", setOf(1), choices.overtaken(useAdb = setOf(2)))
    }

    @Test
    fun `root is not given to another app that got the uid`() {
        val choices = mapOf(1 to yes, 2 to yes, 3 to yes.copy(isTold = true))
        val now = mapOf(1 to setOf("a.app"), 2 to setOf("other.app"), 3 to setOf("a.app"))
        assertEquals(setOf(1), choices.untold(now).keys)
        assertEquals(setOf(1, 3), choices.allowed(now))
    }

    @Test
    fun `root is not given to an app of the same name and uid by somebody else`() {
        assertEquals(SavedGrant.Holds, signed.standsFor(signer))
        assertEquals(SavedGrant.Void, signed.standsFor(computeCertSha256("b".toByteArray())))
        assertEquals("not read now", SavedGrant.Unknown, signed.standsFor(null))
        assertEquals("not known who was meant", SavedGrant.Adopt(signer), yes.standsFor(signer))
        assertEquals("taken from anybody", SavedGrant.Holds, no.standsFor(null))
    }

    @Test
    fun `what the server did not take is told to the next one`() {
        val now = mapOf(1 to setOf("a.app"), 2 to setOf("a.app"), 3 to setOf("other.app"), 4 to setOf("a.app"))
        val told = yes.copy(isTold = true)
        // 3 is another app by now, 4 was taken after all, and 5 and 6 were taken.
        val choices = mapOf(1 to no, 2 to yes, 3 to yes, 4 to yes, 5 to told, 6 to no.copy(isTold = true))
        assertEquals(mapOf(1 to no, 2 to yes, 4 to told), choices.settled(allowed = setOf(1, 4), now))
    }

    @Test
    fun `the choices of a user whose apps were not listed stay`() {
        val told = yes.copy(isTold = true)
        val choices = mapOf(1_010_001 to yes, 1_010_002 to no, 1_010_003 to told, 1_010_004 to told)
        val kept = choices.settled(allowed = setOf(1_010_003), packagesNow = mapOf(10_001 to setOf("a.app")))
        assertEquals(choices - 1_010_004, kept)
    }

    @Test
    fun `what a server took that is not root's is told to the next one`() {
        val choices = mapOf(1 to no, 2 to signed)
        assertEquals(choices, choices.taken(tell = { _, _ -> true }, isRoots = { true }))
        assertEquals(emptyMap<Int, RootChoice>(), choices.taken(tell = { _, _ -> true }, isRoots = { false }))
        assertEquals(mapOf(1 to no), choices.taken(tell = { _, allowed -> !allowed }, isRoots = { true }))
    }

    @Test
    fun `only a binder that uid 0 handed over is the root server's`() {
        val (real, fake) = List(2) { binder() }
        val server = RootServer()
        assertFalse(server.isBehind(null))
        server.onDelivered(Process.ROOT_UID, real)
        server.onDelivered(Process.SHELL_UID, fake)
        server.onDelivered(Process.ROOT_UID, null)
        assertTrue(server.isBehind(real))
        assertFalse(server.isBehind(fake))
    }

    private fun binder(): IBinder =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(IBinder::class.java)) { self, method, args ->
            check(method.name == "equals") { "${method.name} was not expected" }
            self === args[0]
        } as IBinder

    @Test
    fun `root is taken away whatever is left of the app`() {
        assertEquals(setOf(1), mapOf(1 to no).untold(emptyMap()).keys)
        assertEquals(emptySet<Int>(), mapOf(1 to no).allowed(mapOf(1 to setOf("a.app"))))
    }
}
