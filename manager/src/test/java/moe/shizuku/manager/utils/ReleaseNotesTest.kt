package moe.shizuku.manager.utils

import moe.shizuku.manager.utils.NoteBlock.Bullet
import moe.shizuku.manager.utils.NoteBlock.Heading
import moe.shizuku.manager.utils.NoteBlock.Paragraph
import moe.shizuku.manager.utils.NoteSpan.Bold
import moe.shizuku.manager.utils.NoteSpan.Code
import moe.shizuku.manager.utils.NoteSpan.Link
import moe.shizuku.manager.utils.NoteSpan.Plain
import org.junit.Assert.assertEquals
import org.junit.Test

/** The release notes the update dialog shows are GitHub Markdown, read down to the parts kirizuku's notes use. */
class ReleaseNotesTest {

    @Test
    fun `headings, bullets and paragraphs are told apart`() {
        val notes =
            """
            This release adds things.

            ## App access

            - A **Pause all apps** switch.
            * Another one.
            """
                .trimIndent()

        assertEquals(
            listOf(
                Paragraph(listOf(Plain("This release adds things."))),
                Heading(listOf(Plain("App access"))),
                Bullet(listOf(Plain("A "), Bold("Pause all apps"), Plain(" switch."))),
                Bullet(listOf(Plain("Another one."))),
            ),
            parseReleaseNotes(notes),
        )
    }

    @Test
    fun `lines of one paragraph are joined, and a blank line ends it`() {
        assertEquals(
            listOf(Paragraph(listOf(Plain("one two"))), Paragraph(listOf(Plain("three")))),
            parseReleaseNotes("one\ntwo\n\nthree"),
        )
    }

    @Test
    fun `code and links are kept with what they point at`() {
        assertEquals(
            listOf(
                Plain("run "),
                Code("adb tcpip"),
                Plain(", thanks to "),
                Link("@wujun909", "https://github.com/wujun909"),
            ),
            parseInline("run `adb tcpip`, thanks to [@wujun909](https://github.com/wujun909)"),
        )
    }

    @Test
    fun `markup it does not know stays as text`() {
        assertEquals(
            listOf(Plain("a _soft_ [link](relative) and **unclosed")),
            parseInline("a _soft_ [link](relative) and **unclosed"),
        )
    }

    @Test
    fun `an empty note has no blocks`() {
        assertEquals(emptyList<NoteBlock>(), parseReleaseNotes("\n\n"))
    }
}
