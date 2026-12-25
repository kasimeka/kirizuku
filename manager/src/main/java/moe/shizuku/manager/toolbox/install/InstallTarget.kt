package moe.shizuku.manager.toolbox.install

import moe.shizuku.manager.users.UserId

sealed interface InstallUser {
    data object Current : InstallUser

    data object All : InstallUser

    data class Id(val id: UserId) : InstallUser

    fun pmValue(): String =
        when (this) {
            Current -> "current"
            All -> "all"
            is Id -> id.value.toString()
        }

    companion object {
        fun parse(raw: String?): InstallUser? =
            when (raw) {
                null,
                "current" -> Current
                "all" -> All
                else -> raw.toIntOrNull()?.let { Id(UserId(it)) }
            }
    }
}

/** Where `pm` puts the package. Auto leaves the flag off. */
enum class InstallLocation {
    Auto,
    Internal,
    Shared;

    fun pmValue(): String? =
        when (this) {
            Auto -> null
            Internal -> "1"
            Shared -> "2"
        }

    companion object {
        fun parse(raw: String?): InstallLocation =
            when (raw) {
                "1",
                "internal" -> Internal
                "2",
                "shared" -> Shared
                else -> Auto
            }

        fun fromStored(value: Int): InstallLocation =
            when (value) {
                1 -> Internal
                2 -> Shared
                else -> Auto
            }
    }

    fun stored(): Int =
        when (this) {
            Auto -> 0
            Internal -> 1
            Shared -> 2
        }
}
