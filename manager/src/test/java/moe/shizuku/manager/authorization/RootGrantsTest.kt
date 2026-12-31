package moe.shizuku.manager.authorization

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RootGrantsTest {
    private val yes = RootChoice(isAllowed = true, setOf("a.app"), isTold = false)
    private val no = RootChoice(isAllowed = false, emptySet(), isTold = false)

    @Test
    fun `what is stored is read back, and nothing else is read`() {
        val told = RootChoice(isAllowed = true, setOf("a.app", "b.app"), isTold = true)
        for (choice in listOf(yes, no, told)) assertEquals(choice, RootChoice.parse(choice.stored()))
        for (other in listOf("", "allowed", "allowed|told", "maybe|told|a", "allowed|soon|a", "allowed|told|a|b")) {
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
    fun `root is taken away whatever is left of the app`() {
        assertEquals(setOf(1), mapOf(1 to no).untold(emptyMap()).keys)
        assertEquals(emptySet<Int>(), mapOf(1 to no).allowed(mapOf(1 to setOf("a.app"))))
    }
}
