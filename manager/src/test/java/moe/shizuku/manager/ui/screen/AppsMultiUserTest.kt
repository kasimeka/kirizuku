package moe.shizuku.manager.ui.screen

import moe.shizuku.manager.authorization.ClientProcessInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import rikka.shizuku.server.AccessPolicy
import rikka.shizuku.server.AccessState
import rikka.shizuku.server.DeviceUser
import rikka.shizuku.server.UserKind

class AppsMultiUserTest {

    @Test
    fun `servedUserIds includes only users whose kind is enabled`() {
        val state =
            AccessState(
                policy = AccessPolicy(paused = false, served = setOf(UserKind.MAIN)),
                users =
                    listOf(
                        DeviceUser(0, "Owner", UserKind.MAIN),
                        DeviceUser(10, "Work", UserKind.WORK_PROFILE),
                        DeviceUser(13, "Island", UserKind.ISOLATED),
                    ),
            )
        assertEquals(setOf(0), servedUserIds(state))
        assertNull(servedUserIds(null))
    }

    @Test
    fun `oneTimeGrantUids isolates grants by uid across users`() {
        val mainIslandUid = 10_200
        val isolatedIslandUid = 1_310_200
        val processes =
            mapOf(
                mainIslandUid to listOf(ClientProcessInfo(mainIslandUid, 1001, "com.oasisfeng.island", allowed = true)),
                isolatedIslandUid to
                    listOf(ClientProcessInfo(isolatedIslandUid, 1002, "com.oasisfeng.island", allowed = true)),
            )

        assertEquals(setOf(isolatedIslandUid), oneTimeGrantUids(processes, permanentGrantedUids = setOf(mainIslandUid)))
    }
}
