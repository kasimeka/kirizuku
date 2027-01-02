package moe.shizuku.manager.trial

import moe.shizuku.manager.accesslog.Access
import moe.shizuku.manager.accesslog.Use
import moe.shizuku.manager.accesslog.UseKind
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.utils.Shell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrialTest {
    private val app = UserPackage(UserId(10), "p.q")
    private val trial =
        Trial(
            owner = checkNotNull(ExtensionId.parse("privacy-manager")),
            app = app,
            startedAtMs = 1_000,
            serverRun = "b 1",
            internet = Internet.Cut(uid = 10_156, undoesRule = true, undoesChain = true),
            endedAtMs = null,
            before = setOf(OpWas("CAMERA", ModeOf.UID, "foreground"), OpWas("READ_CLIPBOARD", ModeOf.PACKAGE, "allow")),
            tries = mapOf(Access.CAMERA to Tries(2, 5_000)),
            earlier = listOf(Blocked(UserPackage(UserId(0), "a.b"), 100L..900L)),
        )

    private fun refused(access: Access, atMs: Long, of: UserPackage = app, isRefused: Boolean = true) =
        Use(UseKind(of, access, isInFront = true, isRefused), atMs, null)

    @Test
    fun `a try counts once, however often it is looked at`() {
        val once = trial.with(listOf(refused(Access.CONTACTS, 2_000)))
        assertEquals(Tries(1, 2_000), once.tries[Access.CONTACTS])
        assertEquals(once, once.with(listOf(refused(Access.CONTACTS, 2_000))))
        assertEquals(Tries(2, 3_000), once.with(listOf(refused(Access.CONTACTS, 3_000))).tries[Access.CONTACTS])
    }

    @Test
    fun `what was before it, of another app, or not refused does not count`() {
        val none =
            trial.with(
                listOf(
                    refused(Access.CONTACTS, 999),
                    refused(Access.CONTACTS, 2_000, of = UserPackage(UserId(0), "p.q")),
                    refused(Access.CONTACTS, 2_000, isRefused = false),
                )
            )
        assertEquals(trial, none)
    }

    @Test
    fun `the camera's whole seconds do not put a try before the start`() {
        val late = trial.copy(startedAtMs = 5_061)
        assertEquals(true, late.caused(refused(Access.CAMERA, 5_000)))
        assertEquals(false, late.caused(refused(Access.CONTACTS, 5_000)))
        assertEquals(false, late.caused(refused(Access.CAMERA, 4_000)))
    }

    @Test
    fun `what is refused after it ended is not its doing`() {
        val over = trial.copy(endedAtMs = 9_000)
        assertEquals(true, over.caused(refused(Access.CONTACTS, 9_000)))
        assertEquals(false, over.caused(refused(Access.CONTACTS, 9_001)))
    }

    @Test
    fun `what an earlier one refused is still not the app's doing once another is tested`() {
        val first = trial.copy(endedAtMs = 9_000)
        val other = UserPackage(UserId(0), "p.q")
        val next = trial.copy(app = other, startedAtMs = 20_000, endedAtMs = null, earlier = first.history())
        assertEquals(true, next.explains(refused(Access.CONTACTS, 5_000)))
        assertEquals(false, next.explains(refused(Access.CONTACTS, 9_001)))
        assertEquals(false, next.explains(refused(Access.CONTACTS, 5_000, isRefused = false)))
        assertEquals(true, next.explains(refused(Access.CONTACTS, 21_000, of = other)))
        assertEquals(true, next.explains(refused(Access.CONTACTS, 500, of = UserPackage(UserId(0), "a.b"))))
    }

    @Test
    fun `each test of the same app counts, not only its last`() {
        val second =
            trial.copy(startedAtMs = 20_000, endedAtMs = 30_000, earlier = trial.copy(endedAtMs = 9_000).history())
        val third = trial.copy(app = UserPackage(UserId(0), "c.d"), startedAtMs = 40_000, earlier = second.history())
        assertEquals(true, third.explains(refused(Access.CONTACTS, 5_000)))
        assertEquals(true, third.explains(refused(Access.CONTACTS, 25_000)))
        assertEquals(false, third.explains(refused(Access.CONTACTS, 15_000)))
    }

    @Test
    fun `it is the same after it was stored`() {
        assertEquals(trial, parseTrial(trial.stored()))
        assertEquals(trial.copy(endedAtMs = 9_000), parseTrial(trial.copy(endedAtMs = 9_000).stored()))
        assertNull(parseTrial("{}"))
        assertNull(parseTrial(""))
    }

    private val dump =
        """
        Current AppOps Service state:
          Uid u0a156:
              CAMERA: mode=ignore
            Package p.q:
          Uid u10a156:
            state=top
              CAMERA: mode=foreground
              WRITE_CONTACTS: mode=ignore
              READ_CLIPBOARD: mode=ignore
            Package p.q:
              READ_CLIPBOARD (ignore): 
              CAMERA (deny / switch COARSE_LOCATION=allow): 
        """
            .trimIndent()

    @Test
    fun `every op has the mode that decides about it, in Android's own word`() {
        val modes = checkNotNull(parseModes(dump, app)).associate { it.op to it.mode }
        assertEquals("foreground", modes["CAMERA"])
        assertEquals("ignore", modes["WRITE_CONTACTS"])
        assertEquals("ignore", modes["READ_CLIPBOARD"])
        assertEquals("allow", modes["READ_CONTACTS"])
        assertEquals(BLOCKED_OPS.keys, modes.keys)
        assertEquals(parseModes(dump, app), parseModes(dump.replace("Current AppOps", "AppOps"), app))
    }

    @Test
    fun `an app that never did anything has nothing set, and no answer is not that`() {
        val modes = checkNotNull(parseModes(dump, UserPackage(UserId(11), "p.q")))
        assertEquals(setOf("allow"), modes.mapTo(mutableSetOf()) { it.mode })
        assertNull(parseModes("", app))
    }

    /** A phone that keeps what it is told. */
    private class Phone(var modes: Map<String, String>) : Shell {
        override fun output(command: String): String =
            "Current AppOps Service state:\nUid u10a156:\n" +
                modes.entries.joinToString("\n") { (op, mode) -> "$op: mode=$mode" }

        override fun ok(command: String): Boolean {
            command.split("; ").forEach { one ->
                val (op, mode) = one.split(' ').takeLast(2)
                modes = modes + (op to mode)
            }
            return true
        }
    }

    @Test
    fun `only what is still blocked is put back`() {
        val phone = Phone(mapOf("CAMERA" to "ignore", "RECORD_AUDIO" to "foreground"))
        val shell = TrialShell(phone)
        val before = setOf(OpWas("CAMERA", ModeOf.UID, "foreground"), OpWas("RECORD_AUDIO", ModeOf.UID, "allow"))
        assertEquals(true, shell.putBack(app, before))
        assertEquals("foreground", phone.modes["CAMERA"])
        assertEquals("foreground", phone.modes["RECORD_AUDIO"])
    }

    @Test
    fun `a phone that stops answering has put nothing back`() {
        val phone = Phone(mapOf("CAMERA" to "ignore"))
        val silent =
            object : Shell by phone {
                var answers = 1

                override fun output(command: String): String? = if (answers-- > 0) phone.output(command) else null

                override fun ok(command: String): Boolean = false
            }
        assertEquals(false, TrialShell(silent).putBack(app, setOf(OpWas("CAMERA", ModeOf.UID, "foreground"))))
    }

    /** As Android's: taking away a rule that is not there fails. */
    private class Firewall(private val saysWhatIsSet: Boolean) : TrialFirewall {
        val blocked = mutableSetOf<Int>()
        var isChainOn = false

        override fun isBlocked(uid: Int): Boolean? = if (saysWhatIsSet) uid in blocked else null

        override fun setBlocked(uid: Int, isBlocked: Boolean): Boolean =
            if (isBlocked) true.also { blocked += uid } else blocked.remove(uid)

        override fun isOn(): Boolean? = if (saysWhatIsSet) isChainOn else null

        override fun setOn(isOn: Boolean): Boolean = true.also { isChainOn = isOn }
    }

    @Test
    fun `the internet is back after a trial, also when a restart took the rules away first`() {
        for (saysWhatIsSet in listOf(true, false)) for (restarts in listOf(false, true)) {
            val firewall = Firewall(saysWhatIsSet)
            val network = TrialNetwork(firewall)
            val cut = network.plan(10_156)
            assertEquals(true, network.cut(cut))
            assertEquals(true, firewall.isChainOn && 10_156 in firewall.blocked)
            if (restarts) firewall.blocked.clear()
            assertEquals(true, network.undo(cut).isBack)
            assertEquals(false, firewall.isChainOn || 10_156 in firewall.blocked)
        }
    }

    @Test
    fun `an app that stayed online is stored as that`() {
        val online = trial.copy(internet = Internet.LeftAlone)
        assertEquals(online, parseTrial(online.stored()))
    }
}
