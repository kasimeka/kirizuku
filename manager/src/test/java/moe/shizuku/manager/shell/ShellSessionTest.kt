package moe.shizuku.manager.shell

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellSessionTest {
    private class Done : Process() {
        override fun getInputStream(): InputStream = ByteArrayInputStream("/sdcard\n".toByteArray())

        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))

        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()

        override fun waitFor() = 0

        override fun exitValue() = 0

        override fun destroy() = Unit
    }

    @Test
    fun `a command that may not be root does nothing on a server that is`() {
        val folder = createTempDirectory("bin").toFile()
        try {
            val id = folder.resolve("id").apply { writeText("#!/bin/sh\necho 0\n") }
            assertTrue(id.setExecutable(true))
            val session =
                ShellSession(
                    hasServer = { true },
                    newProcess = { command ->
                        ProcessBuilder(command)
                            .apply { environment().merge("PATH", folder.path) { old, own -> "$own:$old" } }
                            .start()
                    },
                )
            fun printed(mayBeRoot: Boolean): List<String> = buildList {
                val _ =
                    session.run("echo done", mayBeRoot) { line ->
                        if (line.kind == ShellLine.Kind.OUTPUT) synchronized(this) { add(line.text) }
                    }
            }
            assertEquals(
                listOf(emptyList(), listOf("done")),
                listOf(printed(mayBeRoot = false), printed(mayBeRoot = true)),
            )
        } finally {
            val _ = folder.deleteRecursively()
        }
    }

    @Test
    fun `opening runs nothing that was exported, and a command still has it`() {
        val scripts = mutableListOf<String>()
        val session =
            ShellSession(
                hasServer = { true },
                newProcess = { command ->
                    scripts += command.last()
                    Done()
                },
            )
        session.export("export TMOUT=a[$(id)]")
        session.openInPreferredDirectory()
        session.run("true") {}
        assertEquals(listOf(false, true), scripts.map { "TMOUT" in it })
    }
}
