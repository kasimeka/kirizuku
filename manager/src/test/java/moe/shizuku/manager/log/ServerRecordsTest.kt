package moe.shizuku.manager.log

import java.io.File
import java.nio.file.Files
import kirizuku.log.AppVersion
import kirizuku.log.BinderTrigger
import kirizuku.log.Environment
import kirizuku.log.Handover
import kirizuku.log.Listing
import kirizuku.log.Log as ServerLog
import kirizuku.log.ProcessKind
import kirizuku.log.Recipient
import kirizuku.log.ServerBinder as WrittenBinder
import kirizuku.log.ServerEvent as WrittenEvent
import kirizuku.log.ServerExit as WrittenExit
import kirizuku.log.ServerOutcome
import kirizuku.log.ServerStart as WrittenStart
import kirizuku.log.StubForward as WrittenStubForward
import kirizuku.log.StubOutcome
import kirizuku.log.StubVia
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

    private val environment = Environment(2000, AppVersion("1.4.6", 1234), 36, "arm64-v8a", "Test Phone", "test/fp")

    private fun written(): List<String> {
        val spool = File(Files.createTempDirectory("spool").toFile(), "server.jsonl")
        ServerLog.init(environment, { false }, spool)
        val _ =
            ServerLog.started(
                WrittenStart.Running("moe.shizuku.privileged.api", 1_200L, Listing(1, 300, whileLocked = true), 3, 1)
            )
        ServerLog.event(
            WrittenBinder.of("com.example", 0, Recipient.MANAGER, BinderTrigger.START, 2, Handover.FAILED)
                .withError(IllegalStateException())
        )
        // Between them, every field a server event has.
        ServerLog.event(WrittenEvent.UserServiceShellFailed("com.example", 1))
        ServerLog.event(WrittenEvent.ConfigEntryDeduped(10_123, 2))
        ServerLog.event(WrittenEvent.IdleExemptionFailed("com.example", 0, java.io.IOException()))
        ServerLog.event(WrittenStubForward.Failed(StubVia.STATUS, "a.WATCHDOG_STATUS", "b", RuntimeException()))
        ServerLog.ended(WrittenExit.serviceGone("package", RuntimeException()))
        ServerLog.ended(WrittenExit.hung(Array(2) { StackTraceElement("a.B", "c", "B.kt", it) }))
        return spool.readLines()
    }

    @Test
    fun `every record the server writes matches the schema file`() {
        val schema = Json.parseToJsonElement(File("../docs/log-schema.json").readText()).jsonObject
        val lines = written()
        assertEquals(9, lines.size)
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
                ServerEvent::class,
                ServerEvent::class,
                StubForward::class,
                ServerExit::class,
                ServerExit::class,
            ),
            decoded.map { it.record?.let { record -> record::class } },
        )
        decoded.forEach { assertEquals(Process.SERVER, it.envelope.process) }
        assertEquals(Begun(SERVER), decoded.first().record)
        assertEquals("the start shares the begun's id", decoded[0].envelope.id, decoded[1].envelope.id)
        decoded.drop(2).forEach { assertEquals(decoded[0].envelope.id, it.envelope.parentId) }
        assertEquals(
            ServerStart(
                PackageName("moe.shizuku.privileged.api"),
                servicesWaitMs = 1_200,
                users = 1,
                packages = 300,
                listedWhileLocked = true,
                clientsHanded = 3,
                clientsNotHanded = 1,
                outcome = ServerOutcome.RUNNING,
            ),
            decoded[1].record,
        )
        assertEquals(
            listOf(
                ServerEvent(USER_SERVICE_SHELL_FAILED, PackageName("com.example"), exitCode = 1),
                ServerEvent(CONFIG_ENTRY_DEDUPED, uid = 10_123, count = 2),
                ServerEvent(
                    IDLE_EXEMPTION_FAILED,
                    PackageName("com.example"),
                    user = 0,
                    error = ErrorClass("java.io.IOException"),
                ),
                StubForward(
                    StubVia.STATUS,
                    "a.WATCHDOG_STATUS",
                    StubOutcome.FAILED,
                    PackageName("b"),
                    ErrorClass("java.lang.RuntimeException"),
                ),
            ),
            decoded.subList(3, 7).map { it.record },
        )
    }

    @Test
    fun `a failed start and a start with no manager read back with what they got as far as`() {
        val spool = File(Files.createTempDirectory("spool").toFile(), "server.jsonl")
        ServerLog.init(environment, { true }, spool)
        val _ = ServerLog.started(WrittenStart.ManagerMissing(null, 900L, Listing(2, 10, whileLocked = false)))
        ServerLog.init(environment, { true }, spool)
        ServerLog.crashed("moe.shizuku.privileged.api", IllegalStateException())
        val records = spool.readLines().map { checkNotNull(decode(checkNotNull(parseStored(it)).body)).record }
        assertEquals(
            ServerStart(
                servicesWaitMs = 900,
                users = 2,
                packages = 10,
                listedWhileLocked = false,
                outcome = ServerOutcome.MANAGER_MISSING,
            ),
            records[1],
        )
        assertEquals(
            ServerStart(
                PackageName("moe.shizuku.privileged.api"),
                outcome = ServerOutcome.FAILED,
                error = ErrorClass("java.lang.IllegalStateException"),
            ),
            records[3],
        )
    }

    @Test
    fun `the stub's records are the stub's`() {
        val spool = File(Files.createTempDirectory("spool").toFile(), "stub.jsonl")
        ServerLog.init(
            Environment(2000, AppVersion("1.4.6", 1234), 36, "arm64-v8a", "Test Phone", "test/fp", ProcessKind.STUB),
            { true },
            spool,
        )
        ServerLog.event(WrittenStubForward.Forwarded(StubVia.BINDER_BROADCAST, "a.REQUEST_BINDER", "b"))
        val decoded = checkNotNull(decode(checkNotNull(parseStored(spool.readLines().last())).body))
        assertEquals(Process.STUB, decoded.envelope.process)
        assertEquals(
            StubForward(StubVia.BINDER_BROADCAST, "a.REQUEST_BINDER", StubOutcome.FORWARDED, PackageName("b")),
            decoded.record,
        )
    }

    @Test
    fun `a record written before the unlock is spooled as pending`() {
        written().forEach {
            assertEquals("pending", Json.parseToJsonElement(it).jsonObject.getValue("logcat").jsonPrimitive.content)
        }
    }
}
