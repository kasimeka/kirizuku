package moe.shizuku.manager.toolbox.install

import moe.shizuku.manager.users.AppUser
import moe.shizuku.manager.users.UserId

sealed interface InstallUserChoice {
    val user: InstallUser

    data object Current : InstallUserChoice {
        override val user = InstallUser.Current
    }

    data class Other(val appUser: AppUser) : InstallUserChoice {
        override val user = InstallUser.Id(appUser.id)
    }

    data object All : InstallUserChoice {
        override val user = InstallUser.All
    }
}

fun installUserChoices(users: List<AppUser>, self: UserId): List<InstallUserChoice> =
    listOf(InstallUserChoice.Current) +
        users.filter { it.id != self }.sortedBy { it.id.value }.map { InstallUserChoice.Other(it) } +
        InstallUserChoice.All
