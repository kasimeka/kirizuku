package moe.shizuku.manager.stop

import java.io.File
import moe.shizuku.manager.sourceOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whatever goes on in the background must ask whether kirizuku was stopped, wherever it is begun. */
class BackgroundServicesTest {
    private val withoutPart =
        setOf(
            // Only while the user pairs.
            "AdbPairingTutorialActivity.doStartPairingService",
            "AdbPairingTutorialActivity.startOrFallBack",
            "AdbPairingAccessibilityService.onPaired",
            // One start, whose request asked already.
            "LockedBootStartService.start",
            "AdbStartWorker.enqueue",
            // The end of a hide, by a watch that asked when it was started.
            "HidingWatchService.armAlarm",
            // Whoever calls it asked.
            "StartedServices.startInFront",
        )

    private val begins =
        Regex(
            """startForegroundService\(|\.startInFront\(|\bstartService\(|enqueueUnique\w*\(|\.set(Exact)?(AndAllowWhileIdle)?\(AlarmManager"""
        )

    @Test
    fun `each place that begins something in the background asks the stop mark first`() {
        val notAsking =
            File("src/main/java")
                .walk()
                .filter { it.extension == "kt" }
                .flatMap { file ->
                    val lines = file.readLines()
                    lines.indices
                        .filter { begins in lines[it] }
                        .map { at ->
                            val from = (at downTo 0).first { "fun " in lines[it] }
                            val name = lines[from].substringAfter("fun ").substringBefore('(').substringAfter('.')
                            val asks =
                                lines.subList(from, at).any {
                                    ".mayRunNow()" in it || "mayCheckByItself()" in it || "isArmed()" in it
                                }
                            "${file.nameWithoutExtension}.$name" to asks
                        }
                }
                .filterNot { (_, asks) -> asks }
                .mapTo(mutableSetOf()) { (place, _) -> place }
        assertEquals(withoutPart, notAsking)
    }

    @Test
    fun `Harakiri ends every look for updates that nobody asked for`() {
        val may = sourceOf("UpdateHelper", "mayCheckByItself")
        assertTrue(may, "BackgroundPart.UPDATE_CHECK.mayRunNow()" in may)
        val looks =
            listOf(
                "HomeScreen" to "checkForUpdate",
                "ExtensionUpdatePrompt" to "offer",
                "UpdateCheckWorker" to "doWork",
            )
        assertEquals(emptyList<Any>(), looks.filterNot { (file, name) -> "mayCheckByItself()" in sourceOf(file, name) })
    }

    @Test
    fun `the boot puts the debugging switches back only where nothing was stopped`() {
        val reapply = sourceOf("AdbWithoutDeveloperOptions", "reapplyAdbWithoutDeveloperOptionsIfEnabled")
        assertTrue(reapply, "BackgroundPart.DEBUG_SWITCHES.mayRunNow()" in reapply)
    }

    @Test
    fun `Cancel in the notification calls the start off whatever becomes of the stop`() {
        val cancel = sourceOf("NotifCancelReceiver", "onReceive")
        assertTrue(cancel, cancel.indexOf("callOffStarts(") in 0..<cancel.indexOf("if ("))
    }

    @Test
    fun `the notification of a start goes with the start that is called off`() {
        val callOff = sourceOf("StartActions", "callOffStarts")
        assertTrue(callOff, "listOf(ShizukuReceiverStarter.NOTIFICATION_ID, AdbStartRun.NOTIFICATION_ID)" in callOff)
    }

    @Test
    fun `Retry in the notification ends a stop like every start of the user`() {
        val retry = sourceOf("NotifAttemptReceiver", "onReceive")
        assertTrue(retry, retry.indexOf("Background.startWanted(") in 0..<retry.indexOf("AdbStartWorker.enqueue("))
    }

    @Test
    fun `a start that was queued while kirizuku was stopped starts nothing`() {
        val execute = sourceOf("AdbStartRun", "execute")
        assertTrue(
            execute,
            execute.indexOf("!BackgroundPart.START.mayRunNow()") in 0..<execute.indexOf("startServer()"),
        )
    }

    @Test
    fun `Harakiri ends each service that Android would start again`() {
        val returns = Regex("""\b(START_STICKY|START_REDELIVER_INTENT)$""", RegexOption.MULTILINE)
        val comingBack =
            File("src/main/java")
                .walk()
                .filter { it.extension == "kt" && returns in it.readText() }
                .mapTo(mutableSetOf()) { it.nameWithoutExtension }
        val ending =
            sourceOf("Background", "settle") +
                sourceOf("Shortcuts", "refresh") +
                sourceOf("Stopping", "endWithoutServer")
        assertTrue("$comingBack", "HidingWatchService" in comingBack)
        assertEquals(emptySet<String>(), comingBack.filterNotTo(mutableSetOf()) { Regex("\\b$it\\b") in ending })
    }

    @Test
    fun `the unlock brings back what a start before it could not`() {
        val unlocked = sourceOf("UserUnlockedStarter", "onUnlocked")
        val parts = listOf("WatchdogService.start(", "WatchdogAlarmReceiver.schedule(", "UpdateCheckWorker.schedule(")
        assertEquals(emptyList<String>(), parts.filterNot { it in unlocked })
    }

    @Test
    fun `Harakiri leaves the screen before it waits for a server that may still come`() {
        val end = sourceOf("Stopping", "endWithoutServer")
        assertTrue(end, end.indexOf("finishAndRemoveTask()") in 0..<end.indexOf("withTimeoutOrNull("))
    }

    @Test
    fun `a stop takes back what the watchdog told of the server`() {
        val settle = sourceOf("Background", "settle")
        assertTrue(settle, "if (!BackgroundPart.WATCHDOG.mayRunNow()) WatchdogService.withdrawNotices(" in settle)
        val withdraw = sourceOf("WatchdogService", "withdrawNotices")
        val notices = listOf("NOTIFICATION_ID_CRASH", "NOTIFICATION_ID_GAVE_UP", "NOTIFICATION_ID_NOT_RUNNING")
        assertEquals(emptyList<String>(), notices.filterNot { it in withdraw })
    }

    @Test
    fun `nothing is hidden once a stop has put everything back`() {
        val hide = sourceOf("Hiding", "hide")
        assertTrue(hide, hide.indexOf("BackgroundPart.HIDING_WATCH.mayRunNow()") in 0..<hide.indexOf("hideSignal("))
    }

    @Test
    fun `the boot changes the stop mark in turn with every other change`() {
        val boot = sourceOf("ShizukuSettings", "noteBootIfNeeded")
        assertTrue(boot, "changeStopMark {" in boot)
        assertTrue(boot, "KEY_STOP_MARK" !in boot)
    }

    @Test
    fun `only a start of the user ends a stop`() {
        val decide = sourceOf("ShizukuReceiverStarter", "decide")
        assertTrue(decide, "if (endsStop) Background.startWanted(" in decide)
    }
}
