package moe.shizuku.manager.files

import org.junit.Assert.assertEquals
import org.junit.Test

class PrivatePathsTest {
    private val private = PrivatePaths("moe.app")

    private fun checkCovers(path: String, expected: Boolean) = assertEquals(path, expected, private.covers(path))

    @Test
    fun `the data of this app is private under each of its names`() {
        checkCovers("/data/data/moe.app", true)
        checkCovers("/data/data/moe.app/shared_prefs/grants.xml", true)
        checkCovers("/data/user/0/moe.app/files", true)
        checkCovers("/data/user_de/10/moe.app", true)
        checkCovers("/data_mirror/data_ce/null/0/moe.app/files", true)
        checkCovers("/data/data/other/../moe.app", true)
        checkCovers("/proc/self/root/data/data/moe.app", true)
    }

    @Test
    fun `what the server keeps is private too`() {
        checkCovers("/data/adb/kirizuku.json", true)
        checkCovers("/data/adb/kirizuku.json.new", true)
        checkCovers("/data/adb/kirizuku.revoked.10", true)
        checkCovers("/data/adb/.kirizuku.revoked.0", true)
        checkCovers("/data/user_de/0/com.android.shell/shizuku.json", true)
        checkCovers("/data/user_de/0/com.android.shell/shizuku_starter.lock", true)
        checkCovers("/data/user_de/0/com.android.shell/kirizuku-starter.jsonl.next", true)
        checkCovers("/data_mirror/data_de/null/0/com.android.shell/shizuku.json", true)
        checkCovers("/data/adb/modules/a/module.prop", false)
        checkCovers("/data/user_de/0/com.android.shell/files/bugreports", false)
    }

    @Test
    fun `other data is not`() {
        checkCovers("/data/data/moe.app2", false)
        checkCovers("/data/data/moe-app", false)
        checkCovers("/sdcard/Android/data/moe.app", false)
        checkCovers("/proc/meminfo", false)
    }

    private fun checkLiesAround(path: String, expected: Boolean) =
        assertEquals(path, expected, private.liesAround(path))

    @Test
    fun `a folder that holds the data of this app would take it along`() {
        checkLiesAround("/data", true)
        checkLiesAround("/data/user/0/", true)
        checkLiesAround("/", true)
        checkLiesAround("/data/adb", true)
        checkLiesAround("/data/user_de/0/com.android.shell", true)
        checkLiesAround("/data_mirror/data_de/null/0/com.android.shell", true)
        checkLiesAround("/data/adb/modules", false)
        checkLiesAround("/data/local/tmp", false)
        checkLiesAround("/sdcard", false)
    }
}
