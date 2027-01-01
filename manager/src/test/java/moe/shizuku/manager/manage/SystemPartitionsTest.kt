package moe.shizuku.manager.manage

import org.junit.Assert.assertEquals
import org.junit.Test

class SystemPartitionsTest {
    @Test
    fun `the last mount on a path is the one in force`() {
        val mounts =
            "/dev/block/dm-1 / ext4 ro,seclabel,relatime 0 0\n" +
                "/dev/block/dm-2 /vendor erofs ro,seclabel 0 0\n" +
                "tmpfs /dev tmpfs rw 0 0\n" +
                "/dev/block/dm-1 / ext4 rw,seclabel 0 0"
        assertEquals(
            listOf("/" to true, "/vendor" to false),
            SystemPartitions.mountedIn(mounts).map { it.path to it.isWritable },
        )
    }
}
