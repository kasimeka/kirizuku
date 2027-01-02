package moe.shizuku.manager.ext.api

import moe.shizuku.manager.authorization.Confirmation
import moe.shizuku.manager.ext.auth.Asked
import org.junit.Assert.assertEquals
import org.junit.Test

class AskedTest {
    @Test
    fun `only an owner who confirmed is a yes`() {
        val yes = Confirmation.entries.filter { runCatching { Asked.Answered(it).lua() }.isSuccess }
        assertEquals(listOf(Confirmation.CONFIRMED), yes)
        assertEquals(false, runCatching { Asked.NotShown.lua() }.isSuccess)
        assertEquals(false, runCatching { Asked.Busy.lua() }.isSuccess)
    }
}
