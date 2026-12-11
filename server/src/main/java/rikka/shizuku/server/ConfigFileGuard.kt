package rikka.shizuku.server

/** `0600` (owner read/write only). */
const val CONFIG_FILE_MODE: Int = 0b110_000_000

/** Group-write or world-write permission bits (`0022`). */
const val UNSAFE_WRITE_BITS: Int = 0b000_010_010

data class FileSecurityStat(
    val isRegularFile: Boolean,
    val uid: Int,
    val mode: Int,
)

sealed interface ConfigFileCheck {
    data object Valid : ConfigFileCheck

    data object NotRegularFile : ConfigFileCheck

    data class WrongOwner(val actualUid: Int, val expectedUid: Int) : ConfigFileCheck

    data class UnsafePermissions(val mode: Int) : ConfigFileCheck
}

fun validateConfigFile(stat: FileSecurityStat, expectedUid: Int): ConfigFileCheck =
    when {
        !stat.isRegularFile -> ConfigFileCheck.NotRegularFile
        stat.uid != expectedUid -> ConfigFileCheck.WrongOwner(stat.uid, expectedUid)
        (stat.mode and UNSAFE_WRITE_BITS) != 0 -> ConfigFileCheck.UnsafePermissions(stat.mode)
        else -> ConfigFileCheck.Valid
    }
