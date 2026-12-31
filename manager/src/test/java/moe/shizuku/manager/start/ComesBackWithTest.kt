package moe.shizuku.manager.start

import moe.shizuku.manager.ShizukuSettings.StartMethod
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
}
