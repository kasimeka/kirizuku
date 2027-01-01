package rikka.shizuku.server

import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.protocol.Grant
import rikka.shizuku.protocol.PermissionFlags

/** What was decided for a uid. */
sealed interface Decision {
    data object Undecided : Decision

    data object Denied : Decision

    /** [signer] is null for one that the official server saved, until the app's own is known. */
    data class Allowed(val signer: SignerSha256?) : Decision

    data class Timed(val signer: SignerSha256, val lease: PersistedLease) : Decision
}

val Decision.flags: Int
    get() =
        when (this) {
            Decision.Undecided -> 0
            Decision.Denied -> PermissionFlags.DENIED
            is Decision.Allowed,
            is Decision.Timed -> PermissionFlags.ALLOWED
        }

/**
 * What a start makes of the record of an app that Android already lets use the API, or null when the record is not
 * Android's to change; [signer] is the app's own now.
 */
fun adoptedDecision(recorded: Decision, signer: SignerSha256): Decision? =
    when (recorded) {
        Decision.Denied,
        is Decision.Timed -> null
        Decision.Undecided -> Decision.Allowed(signer)
        // One that names its signer stays with it: the app's own may be another one's by now.
        is Decision.Allowed -> Decision.Allowed(recorded.signer ?: signer)
    }

/**
 * What a grant that ended leaves. A permission that Android did not take back is denied, as a start would read it as a
 * grant; [platformGranted] is null when that cannot be told.
 */
fun decisionAfterGrant(platformGranted: Boolean?): Decision =
    if (platformGranted == true) Decision.Denied else Decision.Undecided

/** The server's saved permissions, serialized to and from shizuku.json; the field names are the file's. */
data class ShizukuConfig(
    val version: Int = LATEST_VERSION,
    val packages: List<PackageEntry> = emptyList(),
    val accessPaused: Boolean = false,
    /** [UserKind.wire]s; null (a file from before) serves [UserKind.SERVED_BY_DEFAULT]. */
    val servedUserKinds: List<String>? = null,
) {
    fun toJson(): JSONObject =
        JSONObject().apply {
            put("version", version)
            put("access_paused", accessPaused)
            servedUserKinds?.let { put("served_user_kinds", JSONArray(it)) }
            put("packages", JSONArray(packages.map { it.toJson() }))
        }

    /** [otherFlags] are those that say nothing about the permission. */
    data class PackageEntry(
        val uid: Int,
        val packages: List<String> = emptyList(),
        val decision: Decision = Decision.Undecided,
        val otherFlags: Int = 0,
    ) {
        init {
            require(otherFlags and PermissionFlags.MASK_PERMISSION == 0) { "a permission outside of the decision" }
        }

        val flags: Int
            get() = otherFlags or decision.flags

        /** What was decided until somebody decides again: nothing for one allowed for a time. */
        val grantForGood: Grant?
            get() =
                when (decision) {
                    Decision.Undecided,
                    is Decision.Timed -> null
                    Decision.Denied -> Denied
                    is Decision.Allowed -> Allowed
                }

        /** [signer] is needed for a grant: without one nothing changes. */
        fun changed(packages: List<String>, mask: Int, values: Int, signer: SignerSha256?): PackageEntry {
            val changed =
                if (mask and PermissionFlags.MASK_PERMISSION == 0) {
                    decision
                } else {
                    when (PermissionFlags.grantOf(mask and values)) {
                        Allowed -> Decision.Allowed(signer ?: return this)
                        Denied -> Decision.Denied
                        null -> Decision.Undecided
                    }
                }
            val otherMask = mask and PermissionFlags.MASK_PERMISSION.inv()
            return copy(
                packages = (this.packages + packages).distinct(),
                decision = changed,
                otherFlags = (otherFlags and otherMask.inv()) or (values and otherMask),
            )
        }

        fun toJson(): JSONObject =
            JSONObject().apply {
                put("uid", uid)
                put("flags", flags)
                put("packages", JSONArray(packages))
                when (val decision = decision) {
                    Decision.Undecided,
                    Decision.Denied -> Unit
                    is Decision.Allowed -> decision.signer?.let { put(SIGNER, it.hex) }
                    is Decision.Timed -> {
                        put(SIGNER, decision.signer.hex)
                        put(DEADLINE, decision.lease.deadlineElapsedMs)
                        put(EXPIRES_AT, decision.lease.expiresAtWallMs)
                        put(BOOT, decision.lease.bootId)
                    }
                }
            }

        companion object {
            private const val SIGNER = "signer_sha256"
            private const val DEADLINE = "timed_deadline_elapsed_ms"
            private const val EXPIRES_AT = "timed_expires_at_wall_ms"
            private const val BOOT = "timed_boot_id"

            fun fromJson(json: JSONObject): PackageEntry {
                val flags = json.optInt("flags", 0)
                return PackageEntry(
                    uid = json.getInt("uid"),
                    packages = json.optJSONArray("packages")?.strings().orEmpty(),
                    decision =
                        when (PermissionFlags.grantOf(flags)) {
                            null -> Decision.Undecided
                            Denied -> Decision.Denied
                            Allowed -> allowed(json)
                        },
                    otherFlags = flags and PermissionFlags.MASK_PERMISSION.inv(),
                )
            }

            /** One with a time that is not whole counts as over: read as permanent, it would never end. */
            private fun allowed(json: JSONObject): Decision {
                val signer = SignerSha256.parseOrNull(json.optString(SIGNER))
                val times = listOf(DEADLINE, EXPIRES_AT, BOOT).count { json.has(it) && !json.isNull(it) }
                return when {
                    // Damaged, which is not the same as saved without one.
                    signer == null && json.has(SIGNER) -> Decision.Undecided
                    times == 0 -> Decision.Allowed(signer)
                    times < TIMED_FIELDS || signer == null -> Decision.Undecided
                    else ->
                        Decision.Timed(
                            signer,
                            PersistedLease(json.getLong(DEADLINE), json.getLong(EXPIRES_AT), json.getString(BOOT)),
                        )
                }
            }

            private const val TIMED_FIELDS = 3
        }
    }

    companion object {
        const val LATEST_VERSION = 2

        fun fromJson(raw: String): ShizukuConfig {
            val root = JSONObject(raw)
            val entries = root.optJSONArray("packages") ?: JSONArray()
            return ShizukuConfig(
                version = root.optInt("version", LATEST_VERSION),
                packages = List(entries.length()) { PackageEntry.fromJson(entries.getJSONObject(it)) },
                accessPaused = root.optBoolean("access_paused", false),
                servedUserKinds = root.optJSONArray("served_user_kinds")?.strings(),
            )
        }

        private fun JSONArray.strings(): List<String> = List(length(), ::getString)
    }
}
