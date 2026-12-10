package moe.shizuku.manager.utils

/** A run of text in a release note, with the style its Markdown asked for. */
sealed interface NoteSpan {
    val text: String

    data class Plain(override val text: String) : NoteSpan

    data class Bold(override val text: String) : NoteSpan

    data class Code(override val text: String) : NoteSpan

    data class Link(override val text: String, val url: String) : NoteSpan
}

/** One block of a release note: what the update dialog lays out. */
sealed interface NoteBlock {
    val spans: List<NoteSpan>

    data class Heading(override val spans: List<NoteSpan>) : NoteBlock

    data class Bullet(override val spans: List<NoteSpan>) : NoteBlock

    data class Paragraph(override val spans: List<NoteSpan>) : NoteBlock
}

private val HEADING = Regex("""^#{1,6}\s+(.*)$""")
private val BULLET = Regex("""^\s*[-*+]\s+(.*)$""")
private val INLINE = Regex("""\*\*(.+?)\*\*|`([^`]+)`|\[([^\]]+)]\((https?://[^)\s]+)\)""")
private const val GROUP_BOLD = 1
private const val GROUP_CODE = 2
private const val GROUP_LINK_TEXT = 3
private const val GROUP_LINK_URL = 4

/**
 * The subset of Markdown kirizuku's release notes use: headings, bullets, paragraphs, bold, code and links. Anything
 * else is kept as plain text, so nothing a note says is dropped.
 */
fun parseReleaseNotes(markdown: String): List<NoteBlock> {
    val blocks = mutableListOf<NoteBlock>()
    val paragraph = mutableListOf<String>()

    fun endParagraph() {
        if (paragraph.isNotEmpty()) blocks += NoteBlock.Paragraph(parseInline(paragraph.joinToString(" ")))
        paragraph.clear()
    }

    markdown
        .lineSequence()
        .map { it.trimEnd() }
        .forEach { line ->
            val heading = HEADING.matchEntire(line)
            val bullet = BULLET.matchEntire(line)
            when {
                line.isBlank() -> endParagraph()
                heading != null -> {
                    endParagraph()
                    blocks += NoteBlock.Heading(parseInline(heading.groupValues[1]))
                }
                bullet != null -> {
                    endParagraph()
                    blocks += NoteBlock.Bullet(parseInline(bullet.groupValues[1]))
                }
                else -> paragraph += line.trim()
            }
        }
    endParagraph()
    return blocks
}

internal fun parseInline(text: String): List<NoteSpan> {
    val spans = mutableListOf<NoteSpan>()
    var at = 0
    INLINE.findAll(text).forEach { match ->
        if (match.range.first > at) spans += NoteSpan.Plain(text.substring(at, match.range.first))
        val groups = match.groupValues
        spans +=
            when {
                groups[GROUP_BOLD].isNotEmpty() -> NoteSpan.Bold(groups[GROUP_BOLD])
                groups[GROUP_CODE].isNotEmpty() -> NoteSpan.Code(groups[GROUP_CODE])
                else -> NoteSpan.Link(groups[GROUP_LINK_TEXT], groups[GROUP_LINK_URL])
            }
        at = match.range.last + 1
    }
    if (at < text.length) spans += NoteSpan.Plain(text.substring(at))
    return spans
}
