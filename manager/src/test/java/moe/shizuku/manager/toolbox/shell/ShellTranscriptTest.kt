package moe.shizuku.manager.toolbox.shell

import moe.shizuku.manager.shell.ShellLine
import org.junit.Assert.assertEquals
import org.junit.Test

class ShellTranscriptTest {
    private fun ShellTranscript.print(count: Int) = repeat(count) { add(ShellLine("$it", ShellLine.Kind.OUTPUT)) }

    @Test
    fun `a reader gets what came since, also after more lines than are held`() {
        val transcript = ShellTranscript().apply { print(ShellTranscript.LINES_MAX) }
        val next = transcript.read(0).next
        transcript.print(3)
        assertEquals(3, transcript.read(next).lines.size)
        assertEquals(ShellTranscript.LINES_MAX, transcript.read(0).lines.size)
    }

    @Test
    fun `clearing does not give an old number to a new line`() {
        val transcript = ShellTranscript().apply { print(2) }
        transcript.clear()
        transcript.print(1)
        assertEquals(listOf(2), transcript.read(0).lines.map { it.id })
    }
}
