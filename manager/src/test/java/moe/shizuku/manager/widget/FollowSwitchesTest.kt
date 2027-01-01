package moe.shizuku.manager.widget

import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.shizuku.manager.FakePreferences
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.manage.CoreSwitch
import moe.shizuku.manager.manage.HidingLists
import moe.shizuku.manager.manage.LabSwitch
import moe.shizuku.manager.manage.Signal
import moe.shizuku.manager.manage.gate.BlockedGates
import moe.shizuku.manager.manage.gate.FIREWALL_GATE
import moe.shizuku.manager.service.AutoStartExtensionSwitch
import moe.shizuku.manager.service.FirewallSwitch
import moe.shizuku.manager.service.ForceDarkSwitch
import moe.shizuku.manager.start.StartStatus
import moe.shizuku.manager.toolbox.forcedark.ForceDark
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import org.junit.Assert.assertEquals
import org.junit.Test

class FollowSwitchesTest {
    private val stored = FakePreferences().also { ShizukuSettings.initialize(it) }

    private fun drawn(
        start: Flow<StartStatus> = emptyFlow(),
        platform: Flow<Unit> = emptyFlow(),
        isServerThere: Flow<Boolean> = emptyFlow(),
        firewallChain: Flow<Unit> = emptyFlow(),
    ): List<LabSwitch> = runBlocking {
        withTimeout(5_000) {
            switchChanges(start, emptyFlow(), platform, isServerThere, firewallChain, platformSettledMs = 1).toList()
        }
    }

    @Test
    fun `what only the server can read is drawn when one comes and when it is gone`() {
        val read = listOf(CoreSwitch.DEVELOPER_OPTIONS, CoreSwitch.USB_DEBUGGING, CoreSwitch.WIRELESS_DEBUGGING)
        assertEquals(read + FirewallSwitch, drawn(isServerThere = flowOf(false, true, true)))
        assertEquals((read + FirewallSwitch) * 2, drawn(isServerThere = flowOf(true, false)))
        assertEquals("not heard of it yet", emptyList<LabSwitch>(), drawn(isServerThere = flowOf(false)))
    }

    private operator fun <T> List<T>.times(count: Int): List<T> = List(count) { this }.flatten()

    @Test
    fun `the firewall is drawn when its chain is turned on or off`() =
        assertEquals(listOf<LabSwitch>(FirewallSwitch), drawn(firewallChain = flowOf(Unit)))

    @Test
    fun `a start is drawn once when it begins and once when it is over`() =
        assertEquals(
            listOf(CoreSwitch.SERVICE, CoreSwitch.SERVICE),
            drawn(
                start =
                    flowOf(
                        StartStatus.Idle,
                        StartStatus.Starting,
                        StartStatus.WaitingForWirelessDebugging,
                        StartStatus.Starting,
                        StartStatus.Failed("no port"),
                        StartStatus.Idle,
                    )
            ),
        )

    @Test
    fun `many changes of a debugging switch in a row are drawn once`() =
        assertEquals(
            listOf(CoreSwitch.DEVELOPER_OPTIONS, CoreSwitch.USB_DEBUGGING, CoreSwitch.WIRELESS_DEBUGGING),
            drawn(platform = flowOf(Unit, Unit, Unit)),
        )

    /** Each change is followed by one of the watchdog, which shows that nothing else was drawn before it. */
    @Test
    fun `whoever changes the watchdog or hiding, its widget is drawn once`() = runBlocking {
        val drawn = Channel<LabSwitch>(Channel.UNLIMITED)
        val following =
            launch(Dispatchers.Unconfined) {
                switchChanges(emptyFlow(), stored.changedKeys(), emptyFlow(), emptyFlow(), emptyFlow()).collect {
                    drawn.send(it)
                }
            }
        var watchdog = true
        suspend fun check(expected: List<LabSwitch>, change: () -> Unit) {
            change()
            watchdog = !watchdog
            stored.edit { putBoolean(ShizukuSettings.Keys.KEY_WATCHDOG, watchdog) }
            val heard = withTimeout(5_000) { (expected + CoreSwitch.WATCHDOG).map { drawn.receive() } }
            assertEquals(expected + CoreSwitch.WATCHDOG, heard)
        }

        check(emptyList()) {}
        check(listOf(CoreSwitch.HIDING)) { HidingLists.setPaused(true) }
        check(emptyList()) { HidingLists.setPaused(true) }
        check(listOf(CoreSwitch.HIDING)) { HidingLists.setPaused(false) }
        check(listOf(CoreSwitch.HIDING)) {
            val _ = HidingLists.setOnList(Signal.USB_DEBUGGING, UserPackage(UserId(13), "com.bank"), listed = true)
        }
        check(emptyList()) { ShizukuSettings.setTcpMode(true) }
        check(listOf(FirewallSwitch)) { BlockedGates.setEnabled(FIREWALL_GATE, false) }
        check(listOf(ForceDarkSwitch)) { ForceDark.setEnabled(true) }
        check(listOf(AutoStartExtensionSwitch)) { BlockedGates.setEnabled("AUTOSTART", false) }
        following.cancel()
        assertEquals(emptySet<Any>(), stored.listeners)
    }
}
