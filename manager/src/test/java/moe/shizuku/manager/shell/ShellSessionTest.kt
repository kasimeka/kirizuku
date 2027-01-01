package moe.shizuku.manager.shell

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import org.junit.Assert.assertEquals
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
