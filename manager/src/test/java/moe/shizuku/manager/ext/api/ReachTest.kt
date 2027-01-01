package moe.shizuku.manager.ext.api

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
                "/systemx" to Reach.LOOK,
                "/proc/1/maps" to Reach.LOOK,
            )
        assertEquals(emptyList<Any>(), open.filter { (path, reach) -> isForRoot(path, reach) })
        assertEquals(emptyList<Any>(), closed.filterNot { (path, reach) -> isForRoot(path, reach) })
    }
}
