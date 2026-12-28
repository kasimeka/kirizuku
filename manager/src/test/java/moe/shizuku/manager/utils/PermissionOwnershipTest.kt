package moe.shizuku.manager.utils

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What the Home screen decides to say about Shizuku's permission.
 *
 * The states themselves are Android's: this only maps them. What it has to get right is which of two wrong answers is
 * reported, because they are answered by different things - another package owning the name is uninstalled, a
 * declaration that has not been read back is waited out - and which answers mean there is nothing to say.
 */
class PermissionOwnershipTest {

    private val ours = "moe.shizuku.privileged.api"
    private val copy = "moe.morphe.shizuku.privileged.api"

    @Test
    fun `our own permission is nothing to say`() {
        assertEquals(PermissionOwnership.Ours, permissionOwnership(ours, ours))
    }

    @Test
    fun `another package owning the name is named`() {
        assertEquals(
            PermissionOwnership.Other(copy),
            permissionOwnership(ours, copy),
        )
    }

    @Test
    fun `a look-up that found no permission at all is not registered`() {
        assertEquals(PermissionOwnership.NotRegistered, permissionOwnership(ours, null))
    }
}
