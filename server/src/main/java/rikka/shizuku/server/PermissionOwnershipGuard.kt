package rikka.shizuku.server

import android.content.pm.PermissionInfo

data class PermissionSpec(
    val ownerPackage: String,
    val baseProtection: Int,
)

/**
 * Verifies that the Shizuku API permission is actually declared by the trusted manager package
 * with dangerous protection before the server adopts or syncs OS-level grants.
 */
fun isTrustedManagerPermission(spec: PermissionSpec?, expectedManagerPackage: String): Boolean =
    spec != null &&
        spec.ownerPackage == expectedManagerPackage &&
        spec.baseProtection == PermissionInfo.PROTECTION_DANGEROUS
