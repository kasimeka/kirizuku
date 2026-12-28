package moe.shizuku.manager.log

import kirizuku.log.ServerOutcome
import kirizuku.log.ServerWhat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoreTest {

    private fun RecordStore.write(record: Record) = event(RecordId.next(), null, record)

    private fun field(line: String, name: String): String? =
        Json.parseToJsonElement(line).jsonObject[name]?.jsonPrimitive?.content

    @Test
    fun `a record is stored as one JSON line with the shared fields filled in`() {
        val files = FakeFiles()
        val store = store(files)
        store.write(BootEvent(BOOT_COMPLETED))

        val line = files.lines.single()
        assertEquals("boot", field(line, "event"))
        assertEquals("boot_completed", field(line, "what"))
        assertEquals("info", field(line, "level"))
        assertEquals("app", field(line, "process"))
        assertEquals("1.4.6", field(line, "app_version_name"))
        assertEquals("17", field(line, "boot_count"))
        assertEquals("true", field(line, "user_unlocked"))
        assertEquals("done", field(line, "logcat"))
    }

    @Test
    fun `the store drops whole records older than a day`() {
        val host = FakeHost()
        val files = FakeFiles()
        val store = store(files, host = host)
        store.write(BootEvent(LOCKED_BOOT_COMPLETED))
        host.wallMs += MAX_AGE_MS + 1
        store.write(BootEvent(BOOT_COMPLETED))
        assertEquals(1, store.entries().size)

        host.wallMs += MAX_AGE_MS / 2
        store.write(BootEvent(BOOT_COMPLETED))
        assertEquals(listOf("boot_completed", "boot_completed"), files.lines.map { field(it, "what") })
    }

    @Test
    fun `a full store is not written anew for each record`() {
        val files = FakeFiles()
        val one = render(sampleEnvelope(), BootEvent(BOOT_COMPLETED)).line.length + 20
        val store = store(files, maxBytes = one * 40)
        repeat(400) { store.write(BootEvent(BOOT_COMPLETED)) }
        assertTrue("written anew ${files.replaced} times", files.replaced in 1..60)
    }

    @Test
    fun `the store drops the oldest whole records first to stay within its size`() {
        val files = FakeFiles()
        val one = render(sampleEnvelope(), BootEvent(BOOT_COMPLETED)).line.length + 20
        val store = store(files, maxBytes = one * 3)
        UnlockWhat.entries.forEach { store.write(UnlockEvent(it)) }

        val kept = files.lines.map { field(it, "what") }
        assertEquals(UnlockWhat.entries.takeLast(kept.size).map { it.name.lowercase() }, kept)
        assertTrue(kept.size in 1..3)
        files.lines.forEach { assertTrue(it.endsWith("}")) }
    }

    @Test
    fun `the size bound is the UTF-8 bytes the file holds, not characters`() {
        val ascii = Stored(RecordId(1), 1_000, INFO, "legacy", "{\"line\":\"e\"}", DONE)
        val accented = ascii.copy(body = "{\"line\":\"é\"}")
        assertEquals(ascii.bytes + 1, accented.bytes)
        assertEquals(MAX_STORE_BYTES, 1024 * 1024)
    }

    @Test
    fun `prune keeps everything that fits and is young enough`() {
        val stored = Stored(RecordId(1), 1_000, INFO, "boot", "{}", DONE)
        assertEquals(listOf(stored), prune(listOf(stored), 2_000, 1_000, 10_000))
        assertTrue(prune(listOf(stored), 20_000, 1_000, 10_000).isEmpty())
    }

    @Test
    fun `every record is mirrored to logcat once, at its level`() {
        val logcat = RecordingLogcat()
        val store = store(logcat = logcat)
        store.write(BootEvent(BOOT_COMPLETED))
        store.write(StateMachineEvent(STATUS_BROADCAST_FAILED))

        assertEquals(listOf(Level.INFO, Level.ERROR), logcat.written.map { it.first })
        logcat.written.forEach { (_, line) -> assertNull("the logcat line has no store state", field(line, "logcat")) }
    }

    @Test
    fun `before the unlock a record stays pending, and after it is mirrored again once, marked late, with its own time`() {
        val host = FakeHost(unlocked = false)
        val logcat = RecordingLogcat()
        val files = FakeFiles()
        val store = store(files, logcat, host)

        store.write(BootEvent(LOCKED_BOOT_COMPLETED))
        assertEquals("pending", field(files.lines.single(), "logcat"))
        val bootTime = field(files.lines.single(), "time_ms")

        host.unlocked = true
        host.wallMs += 60_000
        store.write(UnlockEvent(UNLOCKED))
        store.write(BootEvent(BOOT_COMPLETED))

        val late = logcat.written.filter { field(it.second, "mirrored_late") == "true" }
        assertEquals(1, late.size)
        assertEquals("locked_boot_completed", field(late.single().second, "what"))
        assertEquals(bootTime, field(late.single().second, "time_ms"))
        assertTrue(files.lines.all { field(it, "logcat") == "done" })
        assertEquals(4, logcat.written.size)
    }

    @Test
    fun `a record logcat refused is caught up on the next write`() {
        val logcat = RecordingLogcat(accepting = false)
        val files = FakeFiles()
        val store = store(files, logcat)
        store.write(BootEvent(BOOT_COMPLETED))
        assertEquals("pending", field(files.lines.single(), "logcat"))

        logcat.accepting = true
        store.write(UnlockEvent(UNLOCKED))
        assertEquals(listOf("boot_completed", "unlocked"), logcat.written.map { field(it.second, "what") })
        assertEquals("true", field(logcat.written.first().second, "mirrored_late"))
        assertTrue(files.lines.all { field(it, "logcat") == "done" })
    }

    @Test
    fun `the store reads back what an earlier process wrote, and mirrors nothing twice`() {
        val files = FakeFiles()
        val first = RecordingLogcat()
        store(files, first).write(BootEvent(BOOT_COMPLETED))

        val second = RecordingLogcat()
        val again = store(files, second)
        again.write(UnlockEvent(UNLOCKED))
        assertEquals(2, again.entries().size)
        assertEquals(1, second.written.size)
    }

    @Test
    fun `the old text log is converted once into legacy records, in time order, then removed`() {
        val host = FakeHost(wallMs = 3_000)
        val files =
            FakeFiles(
                legacy =
                    listOf(
                        "1000\u001FI\u001FShizukuManager\u001FProcess started",
                        "not a line of the old log",
                        "2000\u001FE\u001FShizukuWatchdog\u001FGiving up",
                    )
            )
        val logcat = RecordingLogcat()
        val store = store(files, logcat, host)
        store.write(BootEvent(BOOT_COMPLETED))

        assertNull(files.legacy)
        val entries = store.entries()
        assertEquals(listOf("legacy", "legacy", "boot"), entries.map { it.event })
        assertEquals("I ShizukuManager: Process started", entries.first().line)
        assertEquals(Level.ERROR, entries[1].level)
        assertEquals(2000L, entries[1].timeMs)
        assertEquals("the legacy lines were in logcat back then", 1, logcat.written.size)

        store.write(UnlockEvent(UNLOCKED))
        assertEquals(4, store.entries().size)
    }

    @Test
    fun `the old log waits for the unlock, when its storage can be read`() {
        val host = FakeHost(unlocked = false)
        val files = FakeFiles(legacy = listOf("1000\u001FI\u001FShizukuManager\u001FProcess started"))
        val store = store(files, host = host)
        store.write(BootEvent(LOCKED_BOOT_COMPLETED))
        assertEquals(1, store.entries().size)
        assertFalse(files.legacy == null)
    }

    @Test
    fun `a begun whose work never ended is marked unfinished`() {
        val store = store()
        val finished = RecordId(1)
        val cut = RecordId(2)
        store.begun(finished, null, START)
        store.work(finished, null, Start(WIRELESS, BOOT, outcome = STARTED), 10)
        store.begun(cut, null, HIDING)

        val begun = store.entries().filter { it.event == BEGUN }
        assertEquals(listOf(false, true), begun.map { it.unfinished })
    }

    @Test
    fun `work that ended is stored twice, and each is found by its own key`() {
        val store = store()
        store.begun(RecordId(1), null, START)
        store.work(RecordId(1), null, Start(WIRELESS, BOOT, outcome = STARTED), 10)

        assertEquals(listOf("1 begun", "1 start"), store.entries().map { it.key })
    }

    private fun spooled(timeMs: Long, mirror: Mirror, what: ServerWhat = CLIENT_ATTACHED): Stored {
        val id = RecordId.next()
        val stamp = Stamp(id, null, timeMs, 0, false, null)
        val rendered = render(envelope(testEnvironment, stamp, INFO).copy(process = SERVER), ServerEvent(what))
        return Stored(id, timeMs, INFO, rendered.event, rendered.line, mirror)
    }

    private fun spool(vararg records: Stored) = records.joinToString("\n", postfix = "\n") { fileLine(it) }

    @Test
    fun `collection takes only the spool's records after the last one it took`() {
        val files = FakeFiles()
        val host = FakeHost()
        val store = store(files, host = host)
        val first = spooled(host.wallMs - 3_000, DONE)
        val second = spooled(host.wallMs - 2_000, DONE)
        assertEquals(2, store.collect(SERVER, spool(first, second)))
        assertEquals(Collected(second.id, "server_event"), files.cursors[SERVER])

        val third = spooled(host.wallMs - 1_000, DONE)
        assertEquals(0, store.collect(SERVER, spool(first, second)))
        assertEquals(1, store.collect(SERVER, spool(first, second, third)))
        assertEquals(listOf(first.id, second.id, third.id), store.entries().map { it.id })
    }

    @Test
    fun `collection takes the whole spool when the last record taken has been dropped from it`() {
        val files = FakeFiles()
        val host = FakeHost()
        val store = store(files, host = host)
        files.cursors[SERVER] = Collected(RecordId(42), "server_event")
        val kept = spooled(host.wallMs - 1_000, DONE)
        assertEquals(1, store.collect(SERVER, spool(kept)))
    }

    @Test
    fun `the work a begun opens is collected after the begun, though they share an id`() {
        val files = FakeFiles()
        val host = FakeHost()
        val store = store(files, host = host)
        val id = RecordId.next()
        fun line(event: Record, timeMs: Long): Stored {
            val stamp = Stamp(id, null, timeMs, 0, true, null)
            val rendered = render(envelope(testEnvironment, stamp, INFO).copy(process = SERVER), event)
            return Stored(id, timeMs, INFO, rendered.event, rendered.line, DONE)
        }
        val begun = line(Begun(SERVER), host.wallMs - 2_000)
        val start = line(ServerStart(outcome = ServerOutcome.RUNNING), host.wallMs - 1_000)
        assertEquals(1, store.collect(SERVER, spool(begun)))
        assertEquals(1, store.collect(SERVER, spool(begun, start)))
        assertEquals(listOf("begun", "server"), store.entries().map { it.event })
        assertEquals(listOf(false), store.entries().filter { it.event == BEGUN }.map { it.unfinished })
    }

    @Test
    fun `a lost cursor takes nothing the store already has`() {
        val files = FakeFiles()
        val host = FakeHost()
        val store = store(files, host = host)
        val one = spooled(host.wallMs - 1_000, DONE)
        store.collect(SERVER, spool(one))
        files.cursors.clear()
        assertEquals(0, store.collect(SERVER, spool(one)))
        assertEquals(1, store.entries().size)
    }

    @Test
    fun `collected records are merged with the app's in time order`() {
        val host = FakeHost()
        val store = store(host = host)
        store.write(BootEvent(BOOT_COMPLETED))
        val earlier = spooled(host.wallMs - 5_000, DONE)
        store.collect(SERVER, spool(earlier))
        assertEquals(listOf("server_event", "boot"), store.entries().map { it.event })
    }

    @Test
    fun `a collected record logcat may not have is mirrored once, marked late, with its own time`() {
        val logcat = RecordingLogcat()
        val host = FakeHost()
        val files = FakeFiles()
        val store = store(files, logcat, host)
        val pending = spooled(host.wallMs - 60_000, PENDING, UNLOCK_WAIT)
        val done = spooled(host.wallMs - 30_000, DONE)
        store.collect(SERVER, spool(pending, done))

        val late = logcat.written.single().second
        assertEquals("unlock_wait", field(late, "what"))
        assertEquals("true", field(late, "mirrored_late"))
        assertEquals("server", field(late, "process"))
        assertEquals(pending.timeMs.toString(), field(late, "time_ms"))
        assertTrue(files.lines.all { field(it, "logcat") == "done" })

        store.write(UnlockEvent(UNLOCKED))
        assertEquals("nothing is mirrored twice", 2, logcat.written.size)
    }

    @Test
    fun `before the unlock a collected pending record waits to be mirrored`() {
        val logcat = RecordingLogcat()
        val host = FakeHost(unlocked = false)
        val store = store(logcat = logcat, host = host)
        store.collect(SERVER, spool(spooled(host.wallMs - 1_000, PENDING)))
        assertTrue(logcat.written.isEmpty())

        host.unlocked = true
        store.write(UnlockEvent(UNLOCKED))
        assertEquals("true", field(logcat.written.first().second, "mirrored_late"))
    }

    @Test
    fun `a spool line that is not a whole record is skipped`() {
        val host = FakeHost()
        val store = store(host = host)
        val whole = spooled(host.wallMs - 1_000, DONE)
        assertEquals(1, store.collect(SERVER, "\"time_ms\":1,\"pid\":2}\n" + spool(whole) + "{\"event\":"))
        assertEquals(0, Log.collect(SERVER, null))
    }

    @Test
    fun `clearing empties the store`() {
        val files = FakeFiles()
        val store = store(files)
        store.write(BootEvent(BOOT_COMPLETED))
        store.clear()
        assertTrue(files.lines.isEmpty())
        assertTrue(store.entries().isEmpty())
    }

    @Test
    fun `each event's readable line is a sentence of its own`() {
        val store = store()
        samples().forEach { store.write(it) }
        val lines = store.entries().map { it.line }
        assertEquals(samples().size, lines.size)
        lines.forEach { assertFalse(it, it.isBlank() || it.startsWith("{")) }
        assertEquals(
            "loopback start by watchdog_restart: started (port: 5555, why: timed_out, ports tried: 2, server: exited, " +
                "error: java.util.concurrent.TimeoutException)",
            fullStart().readable(),
        )
        assertEquals(
            "hid for com.bank.app, ended: left (hidden: usb_debugging, would not hide: vpn, would not come back: " +
                "private_dns, error: x.Y)",
            samples().filterIsInstance<HidingInterval>().single().readable(),
        )
        assertEquals("the phone finished booting", BootEvent(BOOT_COMPLETED).readable())
    }

    @Test
    fun `a record survives the store's own round trip unchanged`() {
        val store = store()
        samples().forEach { store.write(it) }
        val decoded = store.entries().map { decode(parseStored(it.json)!!.body)!!.record }
        assertEquals(samples(), decoded)
    }

    @Test
    fun `the records of another store are added in time order, each once`() {
        val host = FakeHost()
        val other = FakeFiles()
        store(other, host = host).write(BootEvent(LOCKED_BOOT_COMPLETED))
        host.wallMs += 1
        val files = FakeFiles()
        val store = store(files, host = host)
        store.write(BootEvent(BOOT_COMPLETED))

        repeat(2) { store.adopt(other.lines.joinToString("\n")) }

        assertEquals(listOf("locked_boot_completed", "boot_completed"), files.lines.map { field(it, "what") })
        assertEquals(2, store.entries().size)
    }
}
