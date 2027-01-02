package moe.shizuku.manager.accesslog

import java.time.LocalDateTime
import java.time.ZoneOffset
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneRecordsTest {
    private val probe = UserPackage(UserId(0), "p.q")
    private val now = at("2027-01-02T09:45:40")

    private fun at(time: String): Long = LocalDateTime.parse(time).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun uses(dump: String) = PhoneRecords.lastUses(dump.trimIndent(), ZoneOffset.UTC)

    private fun kind(access: Access, isInFront: Boolean = true, isRefused: Boolean = false, app: UserPackage = probe) =
        UseKind(app, access, isInFront, isRefused)

    @Test
    fun `each access is there with its last time and how long it took`() {
        val uses =
            uses(
                """
                  Uid u0a156:
                    Package p.q:
                      READ_CONTACTS (allow): 
                          Access: [top-s] 2027-01-02 09:45:20.846 (-31s790ms)
                      RECORD_AUDIO (allow): 
                          Access: [top-s] 2027-01-02 09:45:20.914 (-31s722ms) duration=+1s16ms
                """
            )
        assertEquals(
            listOf(
                Use(kind(Access.CONTACTS), at("2027-01-02T09:45:20.846"), null),
                Use(kind(Access.MICROPHONE), at("2027-01-02T09:45:20.914"), 1_016),
            ),
            uses,
        )
    }

    @Test
    fun `a refusal, and what happens off the screen, are kinds of their own`() {
        val uses =
            uses(
                """
                  Uid u10a156:
                    Package p.q:
                      READ_CLIPBOARD (ignore): 
                          Access: [cch-s] 2027-01-02 09:45:20.000 (-31s790ms)
                          Reject: [fgsvc-s]2027-01-02 09:45:21.000 (-30s790ms)
                """
            )
        val atWork = UserPackage(UserId(10), "p.q")
        assertEquals(
            setOf(
                kind(Access.CLIPBOARD, isInFront = false, app = atWork),
                kind(Access.CLIPBOARD, isInFront = false, isRefused = true, app = atWork),
            ),
            uses.mapTo(mutableSetOf()) { it.kind },
        )
    }

    @Test
    fun `two ops for one thing are one use, at the later time`() {
        val uses =
            uses(
                """
                  Uid u0a156:
                    Package p.q:
                      COARSE_LOCATION (allow): 
                          Access: [top-s] 2027-01-02 09:45:20.000 (-31s)
                      FINE_LOCATION (allow / switch COARSE_LOCATION=allow): 
                          Access: [top-s] 2027-01-02 09:45:25.000 (-26s)
                """
            )
        assertEquals(listOf(Use(kind(Access.LOCATION), at("2027-01-02T09:45:25"), null)), uses)
    }

    @Test
    fun `the system itself and ops of no interest are left out`() {
        val uses =
            uses(
                """
                  Uid 1000:
                    Package android:
                      FINE_LOCATION (allow): 
                          Access: [pers-s] 2027-01-02 09:45:20.000 (-31s)
                  Uid u0a156:
                    Package p.q:
                      FINE_LOCATION (allow): 
                      WAKE_LOCK (allow): 
                          Access: [top-s] 2027-01-02 09:45:20.000 (-31s)
                """
            )
        assertEquals(emptyList<Use>(), uses)
    }

    @Test
    fun `the lines that are read leave no time under the wrong op`() {
        val dump =
            """
              Uid u0a148:
                  READ_CONTACTS: mode=ignore
                Package a.b:
                  READ_CONTACTS (allow): 
                  START_FOREGROUND (allow): 
                    null=[
                      Access: [fgsvc-s] 2027-01-02 09:45:20.000 (-31s) duration=+19s589ms
                    ]
                Package p.q:
                  GPS (allow / switch COARSE_LOCATION=allow): 
                    null=[
                      Access: [top-s] 2027-01-02 09:45:21.000 (-30s)
                    ]
                  READ_CALENDAR (allow): 
                    null=[
                      Access: [top-s] 2027-01-02 09:45:22.000 (-29s)
                    ]
            """
        val read = dump.lines().filter(Regex(PhoneRecords.OP_LINES)::containsMatchIn).joinToString("\n")
        assertEquals(listOf(Use(kind(Access.CALENDAR), at("2027-01-02T09:45:22"), null)), uses(read))
    }

    @Test
    fun `durations add up over their units`() {
        assertEquals(2 * 60_000L + 9_843, PhoneRecords.durationOf("+2m9s843ms"))
        assertEquals(86_400_000L + 3_600_000, PhoneRecords.durationOf("+1d1h"))
        assertNull(PhoneRecords.durationOf(""))
    }

    @Test
    fun `the camera's log has the latest first, and no year`() {
        val log =
            """
            01-02 09:45:22 : DISCONNECT device 1 client for package p.q (PID 2628)
            01-02 09:45:20 : CONNECT device 1 client for package p.q (PID 2628)
            12-31 23:59:00 : REJECT device 1 client for package a.b (PID 7)
            """
                .trimIndent()
        assertEquals(
            listOf(
                PhoneRecords.CameraUse("p.q", isRefused = false, at("2027-01-02T09:45:20"), 2_000, "01-02 09:45:20"),
                PhoneRecords.CameraUse("a.b", isRefused = true, at("2026-12-31T23:59:00"), null, "12-31 23:59:00"),
            ),
            PhoneRecords.cameraUses(log, ZoneOffset.UTC, now),
        )
    }

    @Test
    fun `what the camera's own log has is not counted twice`() {
        val fromOps = Use(kind(Access.CAMERA), at("2027-01-02T09:45:21"), null)
        val other = Use(kind(Access.CONTACTS), at("2027-01-02T09:45:21"), null)
        val camera = PhoneRecords.CameraUse("p.q", isRefused = false, at("2027-01-02T09:45:20"), null, "01-02 09:45:20")
        assertEquals(listOf(other), listOf(fromOps, other).withoutDoubles(listOf(camera), slackMs = 3_000))
        assertEquals(listOf(fromOps, other), listOf(fromOps, other).withoutDoubles(emptyList(), slackMs = 3_000))
    }

    @Test
    fun `traffic is by app, and a counter that began anew gives none`() {
        val table =
            """
            mAppUidStatsMap:
              uid rxBytes rxPackets txBytes txPackets
              10156 6155 11 1324 12
            """
                .trimIndent()
        val now = PhoneRecords.traffic(table)
        assertEquals(mapOf(AppUid(10_156) to Traffic(6_155, 1_324)), now)
        assertEquals(Traffic(155, 24), Traffic(6_155, 1_324) - Traffic(6_000, 1_300))
        assertNull(Traffic(10, 10) - Traffic(6_000, 0))
    }

    @Test
    fun `an app without traffic had none, and a phone that does not count says nothing`() {
        val read = PhoneRecords.Read(emptyList(), emptyList(), PhoneRecords.traffic("mAppUidStatsMap:"))
        assertEquals(Traffic(0, 0), read.trafficOf(AppUid(10_156)))
        assertNull(read.trafficOf(null))
        assertNull(read.copy(traffic = PhoneRecords.traffic("")).trafficOf(AppUid(10_156)))
    }

    @Test
    fun `an answer without all of its parts is none`() {
        assertNull(PhoneRecords.parse("sh: dumpsys: not found", ZoneOffset.UTC, now))
    }

    @Test
    fun `what is older than the log keeps is not for it`() {
        val nowMs = 200 * 86_400_000L
        assertEquals(110 * 86_400_000L, logFrom(sinceMs = null, nowMs))
        assertEquals(110 * 86_400_000L, logFrom(sinceMs = 0, nowMs))
        assertEquals(nowMs - 1, logFrom(nowMs - 1, nowMs))
    }

    @Test
    fun `an app that opened after its camera did was in the background then`() {
        val app = UserPackage(UserId(0), "a.b")
        val watch = AccessLog.Watch(0, OpenVisit(app, uid = null, fromMs = 60_000, before = null), session = this)
        fun mayHaveShown(atMs: Long, of: AccessLog.Watch?) =
            of.mayHaveShown(PhoneRecords.CameraUse("a.b", isRefused = false, atMs, null, stamp = "s"), slackMs = 3_000)
        assertEquals(false, mayHaveShown(30_000, watch))
        assertEquals(true, mayHaveShown(58_000, watch))
        assertEquals(true, mayHaveShown(2_000, watch))
        assertEquals(true, mayHaveShown(30_000, null))
    }
}
