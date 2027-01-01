package moe.shizuku.manager.authorization

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import rikka.shizuku.server.SavedGrant
import rikka.shizuku.server.computeCertSha256

class RootGrantsTest {
    private val yes = RootChoice(isAllowed = true, setOf("a.app"), isTold = false)
    private val signer = computeCertSha256("a".toByteArray())
    private val signed = yes.copy(signer = signer)
    private val no = RootChoice(isAllowed = false, emptySet(), isTold = false)

    @Test
    fun `what is stored is read back, and nothing else is read`() {
        val told = RootChoice(isAllowed = true, setOf("a.app", "b.app"), isTold = true)
        for (choice in listOf(yes, no, told, signed)) assertEquals(choice, RootChoice.parse(choice.stored()))
        for (other in
            listOf("", "allowed|told|a", "maybe|told|a|", "allowed|soon|a|", "allowed|told|a|b", "allowed|told|a||")) {
            assertNull(other, RootChoice.parse(other))
        }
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
    fun `root is taken away whatever is left of the app`() {
        assertEquals(setOf(1), mapOf(1 to no).untold(emptyMap()).keys)
        assertEquals(emptySet<Int>(), mapOf(1 to no).allowed(mapOf(1 to setOf("a.app"))))
    }
}
