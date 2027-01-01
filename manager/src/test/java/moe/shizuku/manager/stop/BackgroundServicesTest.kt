package moe.shizuku.manager.stop

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import moe.shizuku.manager.sourceOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** A new service that goes on in the background must ask whether kirizuku was stopped. */
class BackgroundServicesTest {
    private val withoutPart =
        mapOf(
            "AdbPairingService" to "only while the user pairs",
            "LockedBootStartService" to "one start, which asks for the mark itself",
            "SystemForegroundService" to "WorkManager's, whose starts a stop cancels",
        )

    @Test
    fun `each background service asks the stop mark before it starts`() {
        val notAsking =
            (foregroundServices() - withoutPart.keys).filterNot { name ->
                sources().single { it.nameWithoutExtension == name }.readText().contains(".mayRunNow()")
            }
        assertEquals(emptyList<String>(), notAsking)
    }

    @Test
    fun `the boot puts the debugging switches back only where nothing was stopped`() {
        val reapply = sourceOf("AdbWithoutDeveloperOptions", "reapplyAdbWithoutDeveloperOptionsIfEnabled")
        assertTrue(reapply, "BackgroundPart.DEBUG_SWITCHES.mayRunNow()" in reapply)
    }

    @Test
    fun `Cancel in the notification calls the start off whatever becomes of the stop`() {
        val cancel = sourceOf("NotifCancelReceiver", "onReceive")
        assertTrue(cancel, cancel.indexOf("callOffStarts(") in 0..<cancel.indexOf("if ("))
    }

    @Test
    fun `the notification of a start goes with the start that is called off`() {
        val callOff = sourceOf("StartActions", "callOffStarts")
        assertTrue(callOff, "notificationManager.cancel(ShizukuReceiverStarter.NOTIFICATION_ID)" in callOff)
    }

    @Test
    fun `Retry in the notification ends a stop like every start of the user`() {
        val retry = sourceOf("NotifAttemptReceiver", "onReceive")
        assertTrue(retry, retry.indexOf("Background.startWanted(") in 0..<retry.indexOf("AdbStartWorker.enqueue("))
    }

    @Test
    fun `only a start of the user ends a stop`() {
        val decide = sourceOf("ShizukuReceiverStarter", "decide")
        assertTrue(decide, "if (isUsers) Background.startWanted(" in decide)
    }

    private fun sources() = File("src/main/java").walk().filter { it.extension == "kt" }

    private fun foregroundServices(): Set<String> {
        val manifest =
            DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val services = manifest.getElementsByTagName("service")
        return List(services.length) { services.item(it) as Element }
            .filter { it.hasAttribute("android:foregroundServiceType") }
            .map { it.getAttribute("android:name").substringAfterLast('.') }
            .toSet()
    }
}
