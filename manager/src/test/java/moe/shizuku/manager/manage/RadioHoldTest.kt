package moe.shizuku.manager.manage

import moe.shizuku.manager.utils.PhoneFolder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import rikka.shizuku.server.RadioHold
import rikka.shizuku.server.RadioHold.Phone

/**
 * Runs what a phone runs, in the shell of this machine and with the phone's commands made up. Mobile data changes a
 * moment after its command has answered, as on a phone.
 */
class RadioHoldTest {
    private val phone =
        PhoneFolder(
            """
            settings() { cat "$3" 2>/dev/null || echo null; }
            sync() { :; }
            data() { (sleep 0.4; [ ! -e mobile_data1 ] || echo $1 > mobile_data1) > /dev/null 2>&1 & }
            cmd() { if [ "$1" = wifi ]; then echo 0 > wifi_on; else data 0; fi; }
            svc() { if [ "$1" = wifi ]; then echo 1 > wifi_on; else data 1; fi; }
            """
                .trimIndent()
        )

    @After fun tearDown() = phone.close()

    private fun setting(name: String) = phone.file(name)

    private fun run(command: String): String = phone.run(command).second

    /** Without a SIM card, turning mobile data off changes nothing. */
    private fun start(wifi: String, data: String, hasSim: Boolean = true) {
        setting("data/user_de/0/com.android.shell/x")
        setting("wifi_on").writeText(wifi)
        setting("mobile_data").writeText("1")
        if (hasSim) {
            setting("multi_sim_data_call").writeText("1")
            setting("mobile_data1").writeText(data)
        }
        val _ = run(RadioHold.commandToWant(true))
        val _ = run(RadioHold.commandToHold())
    }

    private fun look() = RadioHold.phoneOf(run(RadioHold.commandToLook()))

    private fun isOverruled() = (look() as Phone.Held).isOverruled

    private fun radios() = listOf("wifi_on", "mobile_data1").map { setting(it).readText().trim() }

    @Test
    fun `a held phone is offline, and gets back the radios that were on`() {
        start(wifi = "1", data = "0")
        assertEquals(listOf("0", "0"), radios())
        val held = look() as Phone.Held
        assertEquals(false, held.isOverruled)
        val _ = run(held.release)
        assertEquals(listOf("1", "0"), radios())
        assertEquals(Phone.Free, look())
    }

    @Test
    fun `a radio that the user turned on ends the hold`() {
        start(wifi = "1", data = "1")
        setting("mobile_data1").writeText("1")
        assertEquals(true, isOverruled())
    }

    @Test
    fun `mobile data that no sim card lets go off says nothing about the user`() {
        start(wifi = "1", data = "1", hasSim = false)
        assertEquals(false, isOverruled())
        setting("wifi_on").writeText("1")
        assertEquals(true, isOverruled())
    }

    @Test
    fun `wi-fi that airplane mode keeps off is not turned on`() {
        start(wifi = "3", data = "1")
        val _ = run((look() as Phone.Held).release)
        assertEquals(listOf("3", "1"), radios())
    }

    @Test
    fun `nothing is held that nobody wants held`() {
        setting("data/user_de/0/com.android.shell/x")
        setting("wifi_on").writeText("1")
        val _ = run(RadioHold.commandToHold())
        assertEquals(Phone.Free, look())
        assertNull(RadioHold.phoneOf(null))
    }
}
