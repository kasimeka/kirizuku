package moe.shizuku.manager.log

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * kish's records, as its natives write them: their host tests render this sample from the same records and fail when it
 * differs. Read here against the schema file and as this store decodes them.
 */
class KishRecordsTest {

    private val sample =
        File(
                System.getProperty("kirizuku.kishRecords")
                    ?: "../.gradle/git-deps/kirizuku-api/kish/src/main/rust/kish-records.jsonl"
            )
            .readLines()
            .filter { it.isNotEmpty() }

    @Test
    fun `every line kish writes matches the schema file`() {
        val schema = Json.parseToJsonElement(File("../docs/log-schema.json").readText()).jsonObject
        sample.forEach { line ->
            val problems = validate(Json.parseToJsonElement(line).jsonObject, schema)
            assertTrue("$line: $problems", problems.isEmpty())
        }
    }

    @Test
    fun `kish's records read back as its events, under kish`() {
        val decoded = sample.map { checkNotNull(decode(it)) }
        decoded.forEach { assertEquals(Process.KISH, it.envelope.process) }
        assertEquals(
            listOf(
                KishEvent(WINDOW_SIZE_NOT_SET, "TIOCSWINSZ: EBADF"),
                KishEvent(WINDOW_SIZE_NOT_READ, "TIOCGWINSZ: ENOTTY"),
                KishEvent(TERMINAL_NOT_RESTORED, "tcsetattr: EIO"),
                KishEvent(PANICKED, "panic: kish/src/host.rs:7"),
                KishEvent(PANICKED, "panic"),
            ),
            decoded.map { it.record },
        )
        assertEquals(
            "kish could not resize the shell's window (error: TIOCSWINSZ: EBADF)",
            decoded.first().record?.readable(),
        )
    }
}
