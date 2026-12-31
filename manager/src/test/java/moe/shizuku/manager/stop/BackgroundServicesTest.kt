package moe.shizuku.manager.stop

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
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
