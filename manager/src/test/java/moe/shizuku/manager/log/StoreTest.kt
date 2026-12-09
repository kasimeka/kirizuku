package moe.shizuku.manager.log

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
        store.write(BootEvent(BootWhat.BOOT_COMPLETED))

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
        store.write(BootEvent(BootWhat.LOCKED_BOOT_COMPLETED))
        host.wallMs += MAX_AGE_MS + 1
        store.write(BootEvent(BootWhat.BOOT_COMPLETED))

        assertEquals(listOf("boot_completed"), files.lines.map { field(it, "what") })
        assertEquals(1, store.entries().size)
    }

    @Test
    fun `the store drops the oldest whole records first to stay within its size`() {
        val files = FakeFiles()
        val one = render(sampleEnvelope(), BootEvent(BootWhat.BOOT_COMPLETED)).line.length + 20
        val store = store(files, maxBytes = one * 3)
        UnlockWhat.entries.forEach { store.write(UnlockEvent(it)) }

        val kept = files.lines.map { field(it, "what") }
        assertEquals(UnlockWhat.entries.takeLast(kept.size).map { it.name.lowercase() }, kept)
        assertTrue(kept.size in 1..3)
        files.lines.forEach { assertTrue(it.endsWith("}")) }
    }

    @Test
    fun `the size bound is the UTF-8 bytes the file holds, not characters`() {
        val ascii = Stored(RecordId(1), 1_000, Level.INFO, "legacy", "{\"line\":\"e\"}", Mirror.DONE)
        val accented = ascii.copy(body = "{\"line\":\"é\"}")
        assertEquals(ascii.bytes + 1, accented.bytes)
        assertEquals(MAX_STORE_BYTES, 1024 * 1024)
    }

    @Test
    fun `prune keeps everything that fits and is young enough`() {
        val stored = Stored(RecordId(1), 1_000, Level.INFO, "boot", "{}", Mirror.DONE)
        assertEquals(listOf(stored), prune(listOf(stored), 2_000, 1_000, 10_000))
        assertTrue(prune(listOf(stored), 20_000, 1_000, 10_000).isEmpty())
    }

    @Test
    fun `every record is mirrored to logcat once, at its level`() {
        val logcat = RecordingLogcat()
        val store = store(logcat = logcat)
        store.write(BootEvent(BootWhat.BOOT_COMPLETED))
        store.write(StateMachineEvent(StateMachineWhat.STATUS_BROADCAST_FAILED))

        assertEquals(listOf(Level.INFO, Level.ERROR), logcat.written.map { it.first })
        logcat.written.forEach { (_, line) -> assertNull("the logcat line has no store state", field(line, "logcat")) }
    }

    @Test
    fun `before the unlock a record stays pending, and after it is mirrored again once, marked late, with its own time`() {
        val host = FakeHost(unlocked = false)
        val logcat = RecordingLogcat()
        val files = FakeFiles()
        val store = store(files, logcat, host)

        store.write(BootEvent(BootWhat.LOCKED_BOOT_COMPLETED))
        assertEquals("pending", field(files.lines.single(), "logcat"))
        val bootTime = field(files.lines.single(), "time_ms")

        host.unlocked = true
        host.wallMs += 60_000
        store.write(UnlockEvent(UnlockWhat.UNLOCKED))
        store.write(BootEvent(BootWhat.BOOT_COMPLETED))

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
        store.write(BootEvent(BootWhat.BOOT_COMPLETED))
        assertEquals("pending", field(files.lines.single(), "logcat"))

        logcat.accepting = true
        store.write(UnlockEvent(UnlockWhat.UNLOCKED))
        assertEquals(listOf("boot_completed", "unlocked"), logcat.written.map { field(it.second, "what") })
        assertEquals("true", field(logcat.written.first().second, "mirrored_late"))
        assertTrue(files.lines.all { field(it, "logcat") == "done" })
    }

    @Test
    fun `the store reads back what an earlier process wrote, and mirrors nothing twice`() {
        val files = FakeFiles()
        val first = RecordingLogcat()
        store(files, first).write(BootEvent(BootWhat.BOOT_COMPLETED))

        val second = RecordingLogcat()
        val again = store(files, second)
        again.write(UnlockEvent(UnlockWhat.UNLOCKED))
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
        store.write(BootEvent(BootWhat.BOOT_COMPLETED))

        assertNull(files.legacy)
        val entries = store.entries()
        assertEquals(listOf("legacy", "legacy", "boot"), entries.map { it.event })
        assertEquals("I ShizukuManager: Process started", entries.first().line)
        assertEquals(Level.ERROR, entries[1].level)
        assertEquals(2000L, entries[1].timeMs)
        assertEquals("the legacy lines were in logcat back then", 1, logcat.written.size)

        store.write(UnlockEvent(UnlockWhat.UNLOCKED))
        assertEquals(4, store.entries().size)
    }

    @Test
    fun `the old log waits for the unlock, when its storage can be read`() {
        val host = FakeHost(unlocked = false)
        val files = FakeFiles(legacy = listOf("1000\u001FI\u001FShizukuManager\u001FProcess started"))
        val store = store(files, host = host)
        store.write(BootEvent(BootWhat.LOCKED_BOOT_COMPLETED))
        assertEquals(1, store.entries().size)
        assertFalse(files.legacy == null)
    }

    @Test
    fun `a begun whose work never ended is marked unfinished`() {
        val store = store()
        val finished = RecordId(1)
        val cut = RecordId(2)
        store.begun(finished, null, WorkKind.START)
        store.work(finished, null, Start(StartMethod.WIRELESS, StartTrigger.BOOT, outcome = StartOutcome.STARTED), 10)
        store.begun(cut, null, WorkKind.HIDING)

        val begun = store.entries().filter { it.event == BEGUN }
        assertEquals(listOf(false, true), begun.map { it.unfinished })
    }

    @Test
    fun `a line from logcat is imported as it was, and not mirrored back`() {
        val logcat = RecordingLogcat()
        val host = FakeHost()
        val store = store(logcat = logcat, host = host)
        store.import(listOf(Imported(host.wallMs - 1_000, Level.ERROR, "ShizukuServer", "binder died")))
        val entry = store.entries().single()
        assertEquals("imported", entry.event)
        assertEquals("ShizukuServer: binder died", entry.line)
        assertEquals(Level.ERROR, entry.level)
        assertTrue(logcat.written.isEmpty())
    }

    @Test
    fun `clearing empties the store`() {
        val files = FakeFiles()
        val store = store(files)
        store.write(BootEvent(BootWhat.BOOT_COMPLETED))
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
        assertEquals("the phone finished booting", BootEvent(BootWhat.BOOT_COMPLETED).readable())
    }

    @Test
    fun `a record survives the store's own round trip unchanged`() {
        val store = store()
        samples().forEach { store.write(it) }
        val decoded = store.entries().map { decode(parseStored(it.json)!!.body)!!.record }
        assertEquals(samples(), decoded)
    }
}
