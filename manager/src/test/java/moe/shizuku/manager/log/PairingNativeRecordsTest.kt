package moe.shizuku.manager.log

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pairing's native records, as its natives write them: their host tests render this sample from the same records and
 * fail when it differs. Read here against the schema file and as this store decodes them.
 */
class PairingNativeRecordsTest {

    private val sample = File("src/main/rust/pairing/pairing-records.jsonl").readLines().filter { it.isNotEmpty() }

    @Test
    fun `every line pairing writes matches the schema file`() {
        val schema = Json.parseToJsonElement(File("../docs/log-schema.json").readText()).jsonObject
        sample.forEach { line ->
            val problems = validate(Json.parseToJsonElement(line).jsonObject, schema)
            assertTrue("$line: $problems", problems.isEmpty())
        }
    }

    @Test
    fun `pairing's records read back as its events, under the app`() {
        val decoded = sample.map { checkNotNull(decode(it)) }
        decoded.forEach { assertEquals(Process.APP, it.envelope.process) }
        assertEquals(
            PairingNativeWhat.entries.filter { it != PANICKED }.map { PairingNativeEvent(it) } +
                listOf(
                    PairingNativeEvent(PANICKED, "panic: pairing/src/natives.rs:7"),
                    PairingNativeEvent(PANICKED, "panic"),
                ),
            decoded.map { it.record },
        )
        assertEquals(
            "a pairing message could not be decrypted, usually because the code was wrong",
            decoded.single { it.record == PairingNativeEvent(NOT_DECRYPTED) }.record?.readable(),
        )
    }
}
