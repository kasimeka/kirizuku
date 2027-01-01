package rikka.shizuku.server

/** `0600` (owner read/write only). */
const val CONFIG_FILE_MODE: Int = 0b110_000_000

/** Group-write or world-write permission bits (`0022`). */
const val UNSAFE_WRITE_BITS: Int = 0b000_010_010

/** Thousands of apps fit; every app that may use ADB can write the file, which is read whole. */
const val CONFIG_FILE_BYTES_MAX: Long = 4L * 1024 * 1024

data class FileSecurityStat(
    val isRegularFile: Boolean,
    val uid: Int,
    val mode: Int,
    val sizeBytes: Long,
)

sealed interface ConfigFileCheck {
    data object Valid : ConfigFileCheck

    data object NotRegularFile : ConfigFileCheck

    data class WrongOwner(val actualUid: Int, val expectedUid: Int) : ConfigFileCheck

    data class UnsafePermissions(val mode: Int) : ConfigFileCheck

    data class TooLarge(val sizeBytes: Long) : ConfigFileCheck
}

fun validateConfigFile(stat: FileSecurityStat, expectedUid: Int): ConfigFileCheck =
    when {
        !stat.isRegularFile -> ConfigFileCheck.NotRegularFile
        stat.uid != expectedUid -> ConfigFileCheck.WrongOwner(stat.uid, expectedUid)
        (stat.mode and UNSAFE_WRITE_BITS) != 0 -> ConfigFileCheck.UnsafePermissions(stat.mode)
        stat.sizeBytes > CONFIG_FILE_BYTES_MAX -> ConfigFileCheck.TooLarge(stat.sizeBytes)
        else -> ConfigFileCheck.Valid
    }
