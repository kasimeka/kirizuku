package moe.shizuku.manager.move

import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private const val OLD = "moe.shizuku.privileged.api"
private const val NEW = "com.example.kirizuku"

class MoveCommandsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `the new app may do what this one may`() {
        val access =
            OwnAccess(
                permissions = listOf("android.permission.POST_NOTIFICATIONS"),
                ops = listOf("REQUEST_INSTALL_PACKAGES"),
                runsInBackground = true,
                accessibilityServices = "com.a/.Talk:$OLD/moe.shizuku.manager.adb.Pairing",
            )

        assertEquals(
            listOf(
                "pm grant --user 10 $NEW android.permission.POST_NOTIFICATIONS",
                "cmd appops set --user 10 $NEW REQUEST_INSTALL_PACKAGES allow",
                "cmd deviceidle whitelist +$NEW",
                "settings put --user 10 secure enabled_accessibility_services " +
                    "'com.a/.Talk:$OLD/moe.shizuku.manager.adb.Pairing:$NEW/moe.shizuku.manager.adb.Pairing'",
            ),
            setUpCommands(OLD, NEW, 10, access),
        )
    }

    @Test
    fun `accessibility is left alone when this app has none, or the new one has it already`() {
        fun commands(services: String) =
            setUpCommands(OLD, NEW, 0, OwnAccess(emptyList(), emptyList(), false, services))

        assertEquals(emptyList<String>(), commands(""))
        assertEquals(emptyList<String>(), commands("com.a/.Talk"))
        assertEquals(emptyList<String>(), commands("$OLD/a.B:$NEW/a.B"))
    }

    private fun waitForLine(file: File, line: String) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (line !in file.readLines() && System.nanoTime() < end) Thread.onSpinWait()
    }

    /** Runs in a real shell with doubles for Android's commands, which write down how they were called. */
    @Test
    fun `the removal installs the new app again, starts its service and opens it, in that order`() {
        val calls = folder.newFile("calls")
        val app = folder.newFolder("app dir")
        val starter = File(app, "lib/arm64/libshizuku.so")
        starter.parentFile!!.mkdirs()
        val bin = folder.newFolder("bin")
        fun double(file: File, body: String) {
            file.writeText("#!/bin/sh\n$body\n")
            assertTrue(file.setExecutable(true))
        }
        double(starter, "echo started >> $calls")
        double(File(bin, "setsid"), "exec \"\$@\"")
        double(File(bin, "am"), "echo \"am \$*\" >> $calls; echo done >> $calls")
        double(
            File(bin, "pm"),
            "case \$1 in path) echo 'package:$app/base.apk';; *) echo \"pm \$*\" >> $calls;; esac",
        )

        val command = removalCommand(OLD, NEW, 0, "moe.shizuku.manager.MainActivity")
        // As ShizukuShell wraps it.
        val shell =
            ProcessBuilder("sh", "-c", "{ $command ; } > /dev/null 2>&1; echo \$?")
                .apply { environment()["PATH"] = "$bin:${environment()["PATH"]}" }
                .start()

        assertTrue(shell.waitFor(10, TimeUnit.SECONDS))
        assertEquals("0", shell.inputStream.bufferedReader().readText().trim())
        waitForLine(calls, "done")
        assertEquals(
            listOf(
                "pm uninstall --user 0 $OLD",
                "pm install -r -d --user 0 $app/base.apk",
                "started",
                "am start --user 0 -n $NEW/moe.shizuku.manager.MainActivity",
                "done",
            ),
            calls.readLines(),
        )
    }
}
