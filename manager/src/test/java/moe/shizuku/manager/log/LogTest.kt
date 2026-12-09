package moe.shizuku.manager.log

import java.io.IOException
import java.lang.management.ManagementFactory
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class LogTest {

    private val sink = RecordingSink()

    @Before
    fun install() {
        Log.sink = sink
    }

    @After
    fun uninstall() {
        Log.sink = Sink.Nowhere
    }

    @Test
    fun `a unit of work writes its record once, when it returns`() {
        val record = Watchdog(WatchdogTrigger.RECOVERY_POLL)
        val answer =
            Log.work(record) { id ->
                assertTrue("nothing is written while the work runs", sink.written.isEmpty())
                record.decision = WatchdogDecision.RESTART
                id
            }
        assertEquals(1, sink.written.size)
        assertEquals(answer, sink.written.single().first)
        assertSame(record, sink.written.single().third)
        assertEquals(Level.INFO, record.level)
    }

    @Test
    fun `a unit of work that throws still writes its record, as an error with the exception's class`() {
        val record = Watchdog(WatchdogTrigger.RECOVERY_POLL)
        try {
            Log.work(record) { throw IOException("the shell went away") }
            fail("the exception is rethrown")
        } catch (_: IOException) {
            // Expected.
        }
        assertEquals(1, sink.written.size)
        assertEquals(ErrorClass("java.io.IOException"), record.error)
        assertEquals(Level.ERROR, record.level)
    }

    @Test
    fun `a cancelled unit of work is written as cancelled, not as an error`() {
        val record = Start(StartMethod.WIRELESS, StartTrigger.BOOT)
        val _ = runCatching { Log.work(record) { throw CancellationException("replaced") } }
        assertEquals(1, sink.written.size)
        assertNull(record.error)
        assertEquals(StartOutcome.CANCELLED, record.outcome)
        assertEquals(Level.INFO, record.level)
    }

    @Test
    fun `work a process death can cut short writes a begun record first, under the same id`() {
        val record = Start(StartMethod.USB, StartTrigger.HOME_START)
        val id =
            Log.work(record) { id ->
                assertEquals(listOf(id to WorkKind.START), sink.begun)
                id
            }
        assertEquals(id, sink.written.single().first)
    }

    @Test
    fun `short work writes no begun record`() {
        Log.work(Watchdog(WatchdogTrigger.SHUTDOWN)) {}
        assertTrue(sink.begun.isEmpty())
    }

    @Test
    fun `work opened across calls is written when it ends, and only once`() {
        val opened = Log.open(HidingInterval(PackageName("com.bank.app")))
        assertEquals(1, sink.begun.size)
        assertTrue(sink.written.isEmpty())
        opened.record.end = HidingEnd.LEFT
        opened.end()
        assertEquals(1, sink.written.size)
        assertTrue(runCatching { opened.end() }.isFailure)
        assertEquals(1, sink.written.size)
    }

    @Test
    fun `a record's parent is carried to the sink`() {
        val parent = RecordId(99)
        Log.work(Start(StartMethod.WIRELESS, StartTrigger.BOOT), parent) {}
        assertEquals(parent, sink.written.single().second)
    }

    @Test
    fun `a pairing code, a key or a token is refused, never written`() {
        listOf(
                "123456",
                "123 456",
                "123-456",
                "QAAAAFbwRFKj2n8x0Y7rK3vT9mL4pZ1sW6uH",
                "Bearer abcdefgh12345678",
                "-----BEGIN PRIVATE KEY-----",
            )
            .forEach { secret ->
                val line = render(sampleEnvelope(), Legacy(secret)).line
                val fields = Json.parseToJsonElement(line).jsonObject
                assertFalse("$secret was written", line.contains(secret))
                assertEquals(REFUSED, fields.getValue("line").jsonPrimitive.content)
                assertEquals(listOf("line"), fields.getValue("refused").jsonArray.map { it.jsonPrimitive.content })
            }
    }

    @Test
    fun `ordinary values are not taken for secrets`() {
        listOf(
                "com.example.app",
                "java.util.concurrent.TimeoutException",
                "android.app.ForegroundServiceStartNotAllowedException",
                "I ShizukuManager: Port 37727 resolved (mDNS)",
                "adb_wifi_enabled",
            )
            .forEach { assertFalse(it, Secrets.looksSecret(it)) }
    }

    @Test
    fun `field names that would hold a secret are forbidden`() {
        listOf("pairing_code", "auth_token", "password", "private_key", "adb_key").forEach {
            assertTrue(it, Secrets.forbiddenName(it))
        }
        listOf("exit_code", "server_exit_code", "port", "app").forEach { assertFalse(it, Secrets.forbiddenName(it)) }
    }

    @Test
    fun `a logged unit of work allocates its record and nothing per field beyond it`() {
        val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val kept = arrayOfNulls<Any>(1)
        val noting =
            object : Sink by RecordingSink() {
                override fun begun(id: RecordId, parent: RecordId?, kind: WorkKind) = Unit

                override fun work(id: RecordId, parent: RecordId?, record: Work, durationMs: Long) {
                    kept[0] = record
                }

                override fun event(id: RecordId, parent: RecordId?, record: Record) = Unit
            }
        Log.sink = noting

        fun unit() {
            val record = Watchdog(WatchdogTrigger.RECOVERY_POLL)
            Log.work(record) {
                record.seen = ServerState.CRASHED
                record.decision = WatchdogDecision.RESTART
                record.retryArmed = true
                record.breakerAttempts = 3
            }
        }

        fun recordAlone() {
            kept[0] = Watchdog(WatchdogTrigger.RECOVERY_POLL)
        }

        fun allocated(times: Int, block: () -> Unit): Long {
            val before = threads.currentThreadAllocatedBytes
            repeat(times) { block() }
            return threads.currentThreadAllocatedBytes - before
        }

        repeat(WARMUP) {
            unit()
            recordAlone()
        }
        val perUnit = allocated(ROUNDS, ::unit)
        val perRecord = allocated(ROUNDS, ::recordAlone)
        // Under a byte a unit beyond the record: the measurement's own noise, never an object.
        assertTrue(
            "a unit allocated ${perUnit / ROUNDS} B against its record's ${perRecord / ROUNDS} B",
            perUnit - perRecord < ROUNDS,
        )
    }

    private companion object {
        const val WARMUP = 50_000
        const val ROUNDS = 10_000
    }
}
