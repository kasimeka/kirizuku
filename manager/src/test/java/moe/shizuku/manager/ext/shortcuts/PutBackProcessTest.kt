package moe.shizuku.manager.ext.shortcuts

import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Runs the real command in a real shell. Only `device_config` is a double: it keeps the one delay in a file. */
class PutBackProcessTest {
    @get:Rule val folder = TemporaryFolder()

    private val delay by lazy { File(folder.root, "delay") }
    private val asked by lazy { File(folder.root, "asked") }
    private lateinit var process: Process

    @Before
    fun setUp() {
        val config = File(folder.root, "device_config")
        config.writeText(
            """
            #!/bin/sh
            case "${'$'}1" in
              get) cat "$delay"; echo get >> "$asked" ;;
              put) echo "${'$'}4" > "$delay"; echo put >> "$asked" ;;
              delete) echo null > "$delay"; echo put >> "$asked" ;;
            esac
            """
                .trimIndent()
        )
        assertTrue(config.setExecutable(true))
        delay.writeText("3000")
        process =
            ProcessBuilder("sh", "-c", putBackAtEndCommand(SystemAction.SCREENSHOT))
                .apply { environment()["PATH"] = "${folder.root}:${environment()["PATH"]}" }
                .start()
        assertEquals('\n'.code, process.inputStream.read())
    }

    @After
    fun tearDown() {
        process.destroyForcibly()
    }

    private fun remember(vararg lines: String) {
        lines.forEach { process.outputStream.write("$it\n".toByteArray()) }
        process.outputStream.flush()
    }

    private fun waitUntilAsked(what: String) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_S_MAX)
        while (!(asked.exists() && what in asked.readLines())) {
            assertTrue("never asked to $what", System.nanoTime() < end)
            Thread.onSpinWait()
        }
    }

    @Test
    fun `the phone's own delay is back once the input ends`() {
        remember("null")
        process.outputStream.close()

        waitUntilAsked("put")
        assertEquals("null", delay.readText().trim())
    }

    @Test
    fun `the last delay that it was told comes back`() {
        remember("null", "800")
        process.outputStream.close()

        waitUntilAsked("put")
        assertEquals("800", delay.readText().trim())
    }

    @Test
    fun `it outlives the command, which the server ends with its input`() {
        remember("800")
        process.destroy()
        process.outputStream.close()

        waitUntilAsked("put")
        assertEquals("800", delay.readText().trim())
    }

    @Test
    fun `a delay that somebody else set since stays`() {
        delay.writeText("700")
        remember("null")
        process.outputStream.close()

        assertTrue(process.waitFor(WAIT_S_MAX, TimeUnit.SECONDS))
        assertEquals(listOf("get"), asked.readLines())
        assertEquals("700", delay.readText().trim())
    }

    private companion object {
        const val WAIT_S_MAX = 5L
    }
}
