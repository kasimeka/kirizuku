package moe.shizuku.manager.ext.api

import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.users.UserId
import org.junit.Assert.assertEquals
import org.junit.Test

class ReachTest {
    @Test
    fun `root's own files are asked for by themselves`() {
        val open =
            listOf(
                "/storage/emulated/0/a" to Reach.CHANGE,
                "/sdcard" to Reach.READ_ALL,
                "/data/local/tmp/a" to Reach.CHANGE,
                "/system/etc/hosts" to Reach.LOOK,
                "/vendor" to Reach.READ_ALL,
                "/" to Reach.LOOK,
            )
        val closed =
            listOf(
                "/data/data/a.b" to Reach.LOOK,
                "/data" to Reach.LOOK,
                "/data/local/tmpx" to Reach.LOOK,
                "/system/etc/hosts" to Reach.CHANGE,
                "/" to Reach.READ_ALL,
                "/" to Reach.SEARCH,
                "/systemx" to Reach.LOOK,
                "/proc/1/maps" to Reach.LOOK,
            )
        assertEquals(emptyList<Any>(), open.filter { (path, reach) -> isForRoot(path, reach) })
        assertEquals(emptyList<Any>(), closed.filterNot { (path, reach) -> isForRoot(path, reach) })
    }

    @Test
    fun `another user's files are asked for by themselves`() {
        fun needs(path: String, isRoot: Boolean) =
            needsOf(Capability.FILES_READ, listOf(path to Reach.LOOK), isRoot, UserId(0))
        val profile = setOf(Capability.FILES_READ, Capability.FILES_PROFILES)
        assertEquals(profile, needs("/storage/emulated/10/a", isRoot = false))
        assertEquals(profile, needs("/storage/emulated/10/a", isRoot = true))
        for (other in listOf("/data/media/10/a", "/mnt/user/0/emulated/10", "/mnt/runtime/default/emulated/10/a")) {
            assertEquals(other, profile, needs(other, isRoot = false))
        }
        for (shared in listOf("/sdcard/a", "/storage/self/primary")) {
            assertEquals(shared, setOf(Capability.FILES_READ), needs(shared, isRoot = false))
            val fromSecond = needsOf(Capability.FILES_READ, listOf(shared to Reach.LOOK), isRoot = false, UserId(10))
            assertEquals(shared, profile, fromSecond)
        }
        assertEquals(setOf(Capability.FILES_READ), needs("/storage/emulated/0/a", isRoot = false))
        assertEquals(setOf(Capability.FILES_READ, Capability.FILES_ROOT), needs("/data/a", isRoot = true))
    }

    @Test
    fun `what goes into a folder above the storages may end in another user's`() {
        fun needs(path: String, reach: Reach) =
            needsOf(Capability.FILES_WRITE, listOf(path to reach), isRoot = false, UserId(0))
        for (path in listOf("/", "/storage", "/storage/emulated/", "/data/media", "/mnt/user/0/emulated")) {
            assertEquals(path, setOf(Capability.FILES_WRITE, Capability.FILES_PROFILES), needs(path, Reach.CHANGE))
            assertEquals(path, setOf(Capability.FILES_WRITE, Capability.FILES_PROFILES), needs(path, Reach.READ_ALL))
            assertEquals(path, setOf(Capability.FILES_WRITE), needs(path, Reach.LOOK))
            assertEquals(path, setOf(Capability.FILES_WRITE), needs(path, Reach.SEARCH))
        }
    }
}
