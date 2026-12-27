package rikka.shizuku.server

import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.protocol.PermissionFlags

/** The server's saved permissions, serialized to and from shizuku.json; the field names are the file's. */
class ShizukuConfig {

    var version: Int = LATEST_VERSION

    var packages: MutableList<PackageEntry>? = ArrayList()

    var accessPaused: Boolean = false

    /** [UserKind.wire]s; null (a file from before) serves [UserKind.SERVED_BY_DEFAULT]. */
    var servedUserKinds: List<String>? = null

    fun toJson(): JSONObject {
        val root = JSONObject()
        root.put("version", version)
        root.put("access_paused", accessPaused)
        servedUserKinds?.let { kinds -> root.put("served_user_kinds", JSONArray(kinds)) }
        val entriesArray = JSONArray()
        packages.orEmpty().forEach { entriesArray.put(it.toJson()) }
        root.put("packages", entriesArray)
        return root
    }

    class PackageEntry(val uid: Int, var flags: Int) {

        var packages: MutableList<String>? = ArrayList()

        var timedDeadlineElapsedMs: Long? = null

        var timedExpiresAtWallMs: Long? = null

        var timedBootId: String? = null

        var signerSha256: String? = null

        val isAllowed: Boolean
            get() = PermissionFlags.grantOf(flags) == Allowed

        /** The timed grant's three fields as one lease, or null unless all three are set. */
        val persistedLease: PersistedLease?
            get() {
                val deadline = timedDeadlineElapsedMs
                val expiresAt = timedExpiresAtWallMs
                val boot = timedBootId
                return if (deadline != null && expiresAt != null && boot != null) {
                    PersistedLease(deadline, expiresAt, boot)
                } else {
                    null
                }
            }

        val isTimed: Boolean
            get() = persistedLease != null

        fun toJson(): JSONObject {
            val obj = JSONObject()
            obj.put("uid", uid)
            obj.put("flags", flags)
            val names = JSONArray()
            packages.orEmpty().forEach { names.put(it) }
            obj.put("packages", names)
            timedDeadlineElapsedMs?.let { obj.put("timed_deadline_elapsed_ms", it) }
            timedExpiresAtWallMs?.let { obj.put("timed_expires_at_wall_ms", it) }
            timedBootId?.let { obj.put("timed_boot_id", it) }
            signerSha256?.let { obj.put("signer_sha256", it) }
            return obj
        }

        companion object {
            fun fromJson(obj: JSONObject): PackageEntry {
                val entry = PackageEntry(obj.getInt("uid"), obj.optInt("flags", 0))
                val pkgArray = obj.optJSONArray("packages")
                entry.packages =
                    if (pkgArray == null) {
                        null
                    } else {
                        MutableList(pkgArray.length()) { index -> pkgArray.getString(index) }
                    }
                if (obj.has("timed_deadline_elapsed_ms") && !obj.isNull("timed_deadline_elapsed_ms")) {
                    entry.timedDeadlineElapsedMs = obj.getLong("timed_deadline_elapsed_ms")
                }
                if (obj.has("timed_expires_at_wall_ms") && !obj.isNull("timed_expires_at_wall_ms")) {
                    entry.timedExpiresAtWallMs = obj.getLong("timed_expires_at_wall_ms")
                }
                if (obj.has("timed_boot_id") && !obj.isNull("timed_boot_id")) {
                    entry.timedBootId = obj.getString("timed_boot_id")
                }
                if (obj.has("signer_sha256") && !obj.isNull("signer_sha256")) {
                    entry.signerSha256 = obj.getString("signer_sha256")
                }
                return entry
            }
        }
    }

    companion object {
        const val LATEST_VERSION = 2

        fun fromJson(raw: String): ShizukuConfig {
            val root = JSONObject(raw)
            val cfg = ShizukuConfig()
            cfg.version = root.optInt("version", LATEST_VERSION)
            cfg.accessPaused = root.optBoolean("access_paused", false)
            val kinds = root.optJSONArray("served_user_kinds")
            cfg.servedUserKinds = if (kinds == null) null else List(kinds.length()) { index -> kinds.getString(index) }
            val pkgs = root.optJSONArray("packages")
            cfg.packages =
                if (pkgs == null) {
                    null
                } else {
                    MutableList(pkgs.length()) { index -> PackageEntry.fromJson(pkgs.getJSONObject(index)) }
                }
            return cfg
        }
    }
}
