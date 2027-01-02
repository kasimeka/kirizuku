package moe.shizuku.manager.manage

import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.utils.RecordingShell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which user a package command acts in: without `--user`, `am force-stop` stops the app in every user. */
class PackageToolsShellTest {

    private val workBank = UserPackage(UserId(13), "com.bank")

    @Test
    fun `only an app that the phone still has can be restored`() {
        fun of(flags: Int, apk: String?) =
            presenceOf(
                ApplicationInfo().apply {
                    this.flags = flags
                    sourceDir = apk
                }
            )
        assertEquals(Presence.INSTALLED, of(ApplicationInfo.FLAG_INSTALLED, "/data/app/base.apk"))
        assertEquals(Presence.RESTORABLE, of(ApplicationInfo.FLAG_SYSTEM, "/system/app/Mail/Mail.apk"))
        assertEquals(Presence.DATA_ONLY, of(0, apk = null))
    }

    @Test
    fun `stopping a work copy stops it in its own user only`() {
        val shell = RecordingShell()

        assertTrue(PackageTools.forceStop(workBank, shell))
        assertEquals(listOf("am force-stop --user 13 com.bank"), shell.commands)
    }

    @Test
    fun `clearing a work copy's data clears it in its own user only`() {
        val shell = RecordingShell()

        assertTrue(PackageTools.clearData(workBank, shell))
        assertEquals(listOf("pm clear --user 13 com.bank"), shell.commands)
    }

    @Test
    fun `suspending and unsuspending a work copy names its user`() {
        val shell = RecordingShell { "==app 0\nPackage com.bank new suspended state: ${"unsuspend" !in it}" }

        assertTrue(PackageTools.setSuspended(workBank, suspended = true, shell = shell))
        assertTrue(PackageTools.setSuspended(workBank, suspended = false, shell = shell))
        assertTrue("pm suspend --user 13 com.bank" in shell.commands[0])
        assertTrue("pm unsuspend --user 13 com.bank" in shell.commands[1])
    }

    @Test
    fun `each app of several is suspended only when Android says so of it`() {
        val apps = listOf("a", "b", "c").map { UserPackage(UserId(0), it) }
        val shell = RecordingShell {
            "==app 0\nPackage a new suspended state: true\n==app 1\nFailure [x]\n==app 2\nPackage c new suspended state: true"
        }

        assertEquals(setOf(apps[0], apps[2]), PackageTools.setSuspended(apps.toSet(), suspended = true, shell = shell))
        assertEquals(1, shell.commands.size)
    }

    @Test
    fun `an app that Android refuses to suspend is not suspended, though the command succeeds`() {
        val shell = RecordingShell { "==app 0\nPackage com.bank new suspended state: false" }

        assertFalse(PackageTools.setSuspended(workBank, suspended = true, shell = shell))
    }

    @Test
    fun `the reason is what Android puts in brackets`() {
        assertEquals("DELETE_FAILED_DEVICE_POLICY_MANAGER", refusalIn("Failure [DELETE_FAILED_DEVICE_POLICY_MANAGER]"))
        assertEquals("not installed for 0", refusalIn("Failure [not installed for 0]"))
        assertNull(refusalIn("Error: no such user"))
        assertNull(refusalIn(null))
    }

    private fun checkUninstall(expected: AppChange, said: String?, found: Result<PackageInfo?>) =
        assertEquals(
            expected,
            PackageTools.uninstallForUser(
                ContextWrapper(null),
                workBank,
                keepsData = false,
                RecordingShell { said },
                find = { found },
            ),
        )

    @Test
    fun `an app counts as removed only when somebody knows that it is gone`() {
        val nobodyAnswers = Result.failure<PackageInfo?>(IllegalStateException("no server"))

        checkUninstall(AppChange.Refused(null), said = null, found = nobodyAnswers)
        checkUninstall(AppChange.Done, said = "Success", found = nobodyAnswers)
        checkUninstall(AppChange.Done, said = null, found = Result.success(null))
        checkUninstall(AppChange.Refused("DENIED"), said = "Failure [DENIED]", found = Result.success(PackageInfo()))
    }

    /** Unit tests run as an Android before 13, where the installer cannot be asked. */
    @Test
    fun `a system app that stays keeps the reason of the shell`() =
        assertEquals(
            AppChange.Refused("DELETE_FAILED_INTERNAL_ERROR"),
            removeThroughInstaller(ContextWrapper(null), workBank, keepsData = false, "DELETE_FAILED_INTERNAL_ERROR"),
        )

    @Test
    fun `an installer that gives no reason leaves the one of the shell`() {
        assertEquals(AppChange.Refused("of pm"), AppChange.Refused(null).orBecause("of pm"))
        assertEquals(AppChange.Refused("its own"), AppChange.Refused("its own").orBecause("of pm"))
        assertEquals(AppChange.Done, AppChange.Done.orBecause("of pm"))
    }

    @Test
    fun `without an answer of the installer only an app that is gone counts as removed`() {
        assertEquals(AppChange.Done, unanswered(Result.success(null)))
        assertEquals(AppChange.Refused(null), unanswered(Result.success(PackageInfo())))
        assertEquals(AppChange.Refused(null), unanswered(Result.failure(SecurityException())))
    }

    @Test
    fun `every app's background limit is read from one answer`() {
        val shell = RecordingShell {
            if (it == "am get-standby-bucket --user 13") "com.bank: 45\ncom.shop: 10\nbroken" else null
        }

        assertEquals(
            mapOf("com.bank" to StandbyBucket.RESTRICTED, "com.shop" to StandbyBucket.ACTIVE),
            PackageTools.readBuckets(UserId(13), shell),
        )
    }

    @Test
    fun `an app is exempt from battery optimisation with or without its id behind it`() {
        val shell = RecordingShell { "system-excidle,com.clock,10063\nsystem,com.phone,1001\nuser,com.bank" }

        assertEquals(setOf("com.phone", "com.bank"), PackageTools.readBatteryUnrestricted(shell))
    }

    @Test
    fun `a work copy's standby bucket is set and read back in its own user`() {
        val shell = RecordingShell { if (it == "am get-standby-bucket --user 13 com.bank") "40" else null }

        assertTrue(PackageTools.setBucket(workBank, StandbyBucket.RARE, shell))
        assertEquals(
            listOf("am set-standby-bucket --user 13 com.bank rare", "am get-standby-bucket --user 13 com.bank"),
            shell.commands,
        )
    }
}
