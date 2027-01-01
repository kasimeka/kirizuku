package moe.shizuku.manager.start

import moe.shizuku.manager.ShizukuSettings.StartMethod
import moe.shizuku.manager.log.StartTrigger
import moe.shizuku.manager.start.StartConfigPolicy.ServerKind
import org.junit.Assert.assertEquals
import org.junit.Test

class ComesBackWithTest {
    @Test
    fun `a server that root started comes back with root, and any other with the start method in Settings`() {
        assertEquals(
            mapOf(
                ServerKind.NOT_RUNNING to StartMethod.WIRELESS,
                ServerKind.ADB to StartMethod.WIRELESS,
                ServerKind.ROOT to StartMethod.ROOT,
                ServerKind.ROOT_DROPPED to StartMethod.ROOT,
            ),
            ServerKind.entries.associateWith { it.comesBackWith(StartMethod.WIRELESS) },
        )
    }

    @Test
    fun `whoever brings a server back does it with what the server was, and nobody else asks for root`() {
        assertEquals(
            setOf(
                StartTrigger.BINDER_REQUEST,
                StartTrigger.HIDING_WATCH,
                StartTrigger.PACKAGE_REPLACED,
                StartTrigger.WATCHDOG_DIRECT,
                StartTrigger.WATCHDOG_FALLBACK,
                StartTrigger.WATCHDOG_NOTIFICATION,
                StartTrigger.WATCHDOG_RESTART,
            ),
            StartTrigger.entries.filter { it.method(ServerKind.ROOT, StartMethod.LOOPBACK) == ROOT }.toSet(),
        )
    }
}
