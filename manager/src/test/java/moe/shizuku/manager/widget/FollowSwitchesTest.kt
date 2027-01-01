package moe.shizuku.manager.widget

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.manage.CoreSwitch
import moe.shizuku.manager.start.StartStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class FollowSwitchesTest {
    @Test
    fun `a start is drawn once when it begins and once when it is over`() {
        val start =
            flowOf(
                StartStatus.Idle,
                StartStatus.Starting,
                StartStatus.WaitingForWirelessDebugging,
                StartStatus.Starting,
                StartStatus.Failed("no port"),
                StartStatus.Idle,
            )
        assertEquals(listOf(CoreSwitch.SERVICE, CoreSwitch.SERVICE), runBlocking { switchChanges(start).toList() })
    }
}
