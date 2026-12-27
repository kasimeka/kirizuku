package moe.shizuku.manager.ext.shortcuts

import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Runs the real command in a real shell. Only `getevent` is a double: it prints its device, and then nothing. */
class ListenersTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `other devices are listened to while the last ones are silent`() = runBlocking {
        writeGetevent(silentS = 20)
        val devices = listOf("power", "volume")
        val heard = devices.associateWith { CompletableDeferred<Unit>() }
        val wanted = MutableStateFlow(devices.first())

        val started = ConcurrentLinkedQueue<Process>()
        val listening =
            launch(Dispatchers.IO) {
                wanted.collectLatest { device ->
                    readLines(listen(device).also(started::add)) { heard.getValue(it).complete(Unit) }
                }
            }
        try {
            withTimeout(WAIT_MS_MAX) { heard.getValue("power").await() }
            wanted.value = "volume"
            withTimeout(WAIT_MS_MAX) { heard.getValue("volume").await() }
        } finally {
            listening.cancel()
            started.forEach { it.destroy() }
        }
    }

    @Test
    fun `reading ends when every device has gone`() = runBlocking {
        writeGetevent(silentS = 0)
        val listening = listen("power")
        try {
            val heard = ConcurrentLinkedQueue<String>()
            val reading = launch(Dispatchers.IO) { readLines(listening) { heard += it } }
            withTimeout(WAIT_MS_MAX) { reading.join() }
            assertEquals(listOf("power"), heard.toList())
        } finally {
            listening.destroy()
            // Ends the command's own watcher of its input, which holds the output of a wrong command.
            listening.outputStream.close()
        }
    }

    private fun writeGetevent(silentS: Int) {
        val getevent = File(folder.root, "getevent")
        getevent.writeText("#!/bin/sh\necho \"\$2\"\nexec sleep $silentS\n")
        assertTrue(getevent.setExecutable(true))
    }

    private fun listen(device: String): Process =
        ProcessBuilder("sh", "-c", listenCommand(listOf(device)))
            .apply { environment()["PATH"] = "${folder.root}:${environment()["PATH"]}" }
            .start()

    private companion object {
        const val WAIT_MS_MAX = 5_000L
    }
}
