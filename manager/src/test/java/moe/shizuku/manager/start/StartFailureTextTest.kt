package moe.shizuku.manager.start

import java.util.concurrent.TimeoutException
import moe.shizuku.manager.R
import moe.shizuku.manager.log.HotspotRefusal
import org.junit.Assert.assertEquals
import org.junit.Test

class StartFailureTextTest {
    private val refusal = HotspotRefusal.INCOMPATIBLE_MODE

    @Test
    fun `a refused hotspot is the reason only for the search of its own start`() {
        assertEquals(R.string.start_failed_hotspot_incompatible, timeoutText(NoPortException(), refusal))
        assertEquals("another start", R.string.start_failed_no_port, timeoutText(NoPortException(), refusal = null))
        assertEquals("the server", R.string.start_failed_no_port, timeoutText(TimeoutException(), refusal))
    }
}
