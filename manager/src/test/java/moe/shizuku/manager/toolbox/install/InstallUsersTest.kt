package moe.shizuku.manager.toolbox.install

import moe.shizuku.manager.users.AppUser
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserState
import org.junit.Assert.assertEquals
import org.junit.Test
import rikka.shizuku.server.UserKind

class InstallUsersTest {

    @Test
    fun `install for lists this user, each other user and profile, then all users`() {
        val choices =
            installUserChoices(
                users =
                    listOf(
                        AppUser(UserId(0), "Owner", UserKind.MAIN, UserState.RUNNING),
                        AppUser(UserId(10), "Work", UserKind.WORK_PROFILE, UserState.RUNNING),
                        AppUser(UserId(11), "Island", UserKind.WORK_PROFILE, UserState.PAUSED),
                    ),
                self = UserId(0),
            )

        assertEquals(
            listOf(InstallUser.Current, InstallUser.Id(UserId(10)), InstallUser.Id(UserId(11)), InstallUser.All),
            choices.map { it.user },
        )
        assertEquals(
            listOf(null, "Work", "Island", null),
            choices.map { (it as? InstallUserChoice.Other)?.appUser?.name },
        )
    }

    @Test
    fun `a device with one user still offers this user and all users`() {
        val choices =
            installUserChoices(
                users = listOf(AppUser(UserId(0), "Owner", UserKind.MAIN, UserState.RUNNING)),
                self = UserId(0),
            )

        assertEquals(listOf(InstallUser.Current, InstallUser.All), choices.map { it.user })
    }
}
