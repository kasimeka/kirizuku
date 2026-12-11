package rikka.shizuku.server

import android.content.pm.PermissionInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionOwnershipGuardTest {

    private val manager = "moe.shizuku.privileged.api"

    @Test
    fun `accepts permission owned by manager with dangerous protection`() {
        assertTrue(
            isTrustedManagerPermission(
                PermissionSpec(ownerPackage = manager, baseProtection = PermissionInfo.PROTECTION_DANGEROUS),
                expectedManagerPackage = manager,
            )
        )
    }

    @Test
    fun `rejects null, squatted owner, and non-dangerous protection levels`() {
        assertFalse(isTrustedManagerPermission(null, expectedManagerPackage = manager))
        assertFalse(
            isTrustedManagerPermission(
                PermissionSpec(ownerPackage = "com.evil.squatter", baseProtection = PermissionInfo.PROTECTION_DANGEROUS),
                expectedManagerPackage = manager,
            )
        )
        assertFalse(
            isTrustedManagerPermission(
                PermissionSpec(ownerPackage = manager, baseProtection = PermissionInfo.PROTECTION_NORMAL),
                expectedManagerPackage = manager,
            )
        )
        assertFalse(
            isTrustedManagerPermission(
                PermissionSpec(ownerPackage = manager, baseProtection = PermissionInfo.PROTECTION_SIGNATURE),
                expectedManagerPackage = manager,
            )
        )
    }
}
