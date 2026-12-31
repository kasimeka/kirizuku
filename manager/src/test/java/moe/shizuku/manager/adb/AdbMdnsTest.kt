package moe.shizuku.manager.adb

import android.net.nsd.NsdManager.FAILURE_ALREADY_ACTIVE
import android.net.nsd.NsdManager.FAILURE_INTERNAL_ERROR
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbMdnsTest {
    @Test
    fun `a port that was refused because another one was being resolved is looked at again`() {
        assertTrue(isResolvedAgain(FAILURE_ALREADY_ACTIVE, refusals = 1))
        assertTrue(isResolvedAgain(FAILURE_ALREADY_ACTIVE, refusals = RESOLVE_REFUSALS_MAX))
    }

    @Test
    fun `one that stays refused, or cannot be resolved at all, is given up`() {
        assertFalse(isResolvedAgain(FAILURE_ALREADY_ACTIVE, refusals = RESOLVE_REFUSALS_MAX + 1))
        assertFalse(isResolvedAgain(FAILURE_INTERNAL_ERROR, refusals = 1))
    }
}
