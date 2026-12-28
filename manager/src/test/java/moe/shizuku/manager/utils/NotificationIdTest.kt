package moe.shizuku.manager.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationIdTest {
    @Test
    fun `no two notifications replace each other`() =
        assertEquals(NotificationId.entries.size, NotificationId.entries.distinctBy { it.value }.size)
}
