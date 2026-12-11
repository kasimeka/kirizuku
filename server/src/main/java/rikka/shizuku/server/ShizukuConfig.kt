package rikka.shizuku.server

import com.google.gson.annotations.SerializedName
import rikka.shizuku.protocol.PermissionFlags

/** The server's saved permissions, as Gson reads and writes shizuku.json; the field names are the file's. */
class ShizukuConfig {

    @field:SerializedName("version") var version: Int = LATEST_VERSION

    /** Null only as Gson reads a file without it; [ShizukuConfigManager] fills it in on load. */
    @field:SerializedName("packages") var packages: MutableList<PackageEntry>? = ArrayList()

    @field:SerializedName("access_paused") var accessPaused: Boolean = false

    /** [UserKind.wire]s; null (a file from before) serves [UserKind.SERVED_BY_DEFAULT]. */
    @field:SerializedName("served_user_kinds") var servedUserKinds: List<String>? = null

    class PackageEntry(@field:SerializedName("uid") val uid: Int, @field:SerializedName("flags") var flags: Int) {

        /** Null only as Gson reads an entry without it; [ShizukuConfigManager] fills it in on load. */
        @field:SerializedName("packages") var packages: MutableList<String>? = ArrayList()

        @field:SerializedName("timed_deadline_elapsed_ms") var timedDeadlineElapsedMs: Long? = null

        @field:SerializedName("timed_expires_at_wall_ms") var timedExpiresAtWallMs: Long? = null

        @field:SerializedName("timed_boot_id") var timedBootId: String? = null

        @field:SerializedName("signer_sha256") var signerSha256: String? = null

        val isAllowed: Boolean
            get() = PermissionFlags.grantOf(flags) == Allowed

        val isTimed: Boolean
            get() = timedDeadlineElapsedMs != null && timedExpiresAtWallMs != null && timedBootId != null
    }

    companion object {
        const val LATEST_VERSION = 2
    }
}
