package rikka.shizuku.server

import org.junit.Assert.assertEquals
import org.junit.Test

class ConfigFileGuardTest {
    private fun stat(isRegularFile: Boolean, uid: Int, mode: Int, sizeBytes: Long = 200) =
        FileSecurityStat(isRegularFile, uid, mode, sizeBytes)

    @Test
    fun `rejects a file that would fill the server's memory`() {
        fun checkOf(sizeBytes: Long) =
            validateConfigFile(stat(isRegularFile = true, uid = 2000, mode = 0b110_000_000, sizeBytes), 2000)
        assertEquals(ConfigFileCheck.Valid, checkOf(CONFIG_FILE_BYTES_MAX))
        assertEquals(ConfigFileCheck.TooLarge(CONFIG_FILE_BYTES_MAX + 1), checkOf(CONFIG_FILE_BYTES_MAX + 1))
    }

    @Test
    fun `accepts regular file owned by self with 0600 or 0400`() {
        assertEquals(
            ConfigFileCheck.Valid,
            validateConfigFile(stat(isRegularFile = true, uid = 2000, mode = 0b110_000_000), 2000),
        )
        assertEquals(
            ConfigFileCheck.Valid,
            validateConfigFile(stat(isRegularFile = true, uid = 2000, mode = 0b100_000_000), 2000),
        )
    }

    @Test
    fun `rejects symlinks and non-regular files`() {
        assertEquals(
            ConfigFileCheck.NotRegularFile,
            validateConfigFile(stat(isRegularFile = false, uid = 2000, mode = 0b110_000_000), 2000),
        )
    }

    @Test
    fun `rejects wrong owner uid`() {
        assertEquals(
            ConfigFileCheck.WrongOwner(actualUid = 10123, expectedUid = 2000),
            validateConfigFile(stat(isRegularFile = true, uid = 10123, mode = 0b110_000_000), 2000),
        )
    }

    @Test
    fun `rejects group-writable and world-writable modes`() {
        val groupWritable = 0b110_010_000
        val worldWritable = 0b110_000_010
        val allWritable = 0b110_110_110
        assertEquals(
            ConfigFileCheck.UnsafePermissions(groupWritable),
            validateConfigFile(stat(isRegularFile = true, uid = 2000, mode = groupWritable), 2000),
        )
        assertEquals(
            ConfigFileCheck.UnsafePermissions(worldWritable),
            validateConfigFile(stat(isRegularFile = true, uid = 2000, mode = worldWritable), 2000),
        )
        assertEquals(
            ConfigFileCheck.UnsafePermissions(allWritable),
            validateConfigFile(stat(isRegularFile = true, uid = 2000, mode = allWritable), 2000),
        )
    }
}
