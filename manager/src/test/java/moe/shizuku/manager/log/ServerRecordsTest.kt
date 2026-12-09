package moe.shizuku.manager.log

import java.io.File
import java.nio.file.Files
import kirizuku.log.AppVersion
import kirizuku.log.BinderTrigger
import kirizuku.log.Environment
import kirizuku.log.Handover
import kirizuku.log.Log as ServerLog
import kirizuku.log.Recipient
import kirizuku.log.ServerBinder as WrittenBinder
import kirizuku.log.ServerEvent as WrittenEvent
import kirizuku.log.ServerExit as WrittenExit
import kirizuku.log.ServerOutcome
import kirizuku.log.ServerStart as WrittenStart
import kirizuku.log.ServerWhat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The contract between the server's log, which kirizuku-api writes, and this store, which reads it: every record the
 * server writes to its spool matches the schema file and reads back as this app's own record type.
 */
class ServerRecordsTest {

    private fun written(): List<String> {
        val spool = File(Files.createTempDirectory("spool").toFile(), "server.jsonl")
        val environment = Environment(2000, AppVersion("1.4.6", 1234), 36, "arm64-v8a", "Test Phone", "test/fp")
        ServerLog.init(environment, { false }, spool)
        ServerLog.started(
            WrittenStart().apply {
                manager = "moe.shizuku.privileged.api"
                servicesWaitMs = 1_200L
                users = 1
                packages = 300
                listedWhileLocked = true
                clientsHanded = 3
                clientsNotHanded = 1
                outcome = ServerOutcome.RUNNING
            }
        )
        ServerLog.event(
            WrittenBinder.of("com.example", 0, Recipient.MANAGER, BinderTrigger.START, 2, Handover.FAILED)
                .withError(IllegalStateException())
        )
        ServerLog.event(
            WrittenEvent.of(ServerWhat.USER_SERVICE_SHELL_FAILED)
                .withApp("com.example")
                .withUid(10_123)
                .withUser(0)
                .withCount(1)
                .withExitCode(1)
                .withError(java.io.IOException())
        )
        ServerLog.ended(WrittenExit.serviceGone("package", RuntimeException()))
        ServerLog.ended(WrittenExit.hung(Array(2) { StackTraceElement("a.B", "c", "B.kt", it) }))
        return spool.readLines()
    }

    @Test
    fun `every record the server writes matches the schema file`() {
        val schema = Json.parseToJsonElement(File("../docs/log-schema.json").readText()).jsonObject
        val lines = written()
        assertEquals(6, lines.size)
        lines.forEach { line ->
            val problems = validate(Json.parseToJsonElement(line).jsonObject, schema)
            assertTrue("$line: $problems", problems.isEmpty())
        }
    }

    @Test
    fun `every record the server writes reads back as this app's record, under the server`() {
        val decoded = written().map { checkNotNull(parseStored(it)) { it } }.map { checkNotNull(decode(it.body)) }
        assertEquals(
            listOf(
                Begun::class,
                ServerStart::class,
                ServerBinder::class,
                ServerEvent::class,
                ServerExit::class,
                ServerExit::class,
            ),
            decoded.map { it.record?.let { record -> record::class } },
        )
        decoded.forEach { assertEquals(Process.SERVER, it.envelope.process) }
        assertEquals(Begun(WorkKind.SERVER), decoded.first().record)
        assertEquals("the start shares the begun's id", decoded[0].envelope.id, decoded[1].envelope.id)
        decoded.drop(2).forEach { assertEquals(decoded[0].envelope.id, it.envelope.parentId) }
        assertEquals(
            ServerEvent(
                ServerWhat.USER_SERVICE_SHELL_FAILED,
                PackageName("com.example"),
                uid = 10_123,
                user = 0,
                count = 1,
                exitCode = 1,
                error = ErrorClass("java.io.IOException"),
            ),
            decoded[3].record,
        )
    }

    @Test
    fun `a record written before the unlock is spooled as pending`() {
        written().forEach {
            assertEquals("pending", Json.parseToJsonElement(it).jsonObject.getValue("logcat").jsonPrimitive.content)
        }
    }
}
