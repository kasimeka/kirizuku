package rikka.shizuku.server

import android.os.Bundle

/** The kind of Android user an app runs in, which decides whether its apps are served. */
enum class UserKind(val wire: String) {
    /** The phone's own user: always served. */
    MAIN("main"),
    WORK_PROFILE("work_profile"),

    /** Another person's user, or a second space. */
    SECONDARY("secondary"),

    /** A sealed-off copy of apps: Private Space, clone or dual apps, Secure Folder. */
    ISOLATED("isolated");

    companion object {
        /** The kinds the user can switch; [MAIN] is always served. */
        val SWITCHABLE: List<UserKind> = listOf(WORK_PROFILE, SECONDARY, ISOLATED)

        val SERVED_BY_DEFAULT: Set<UserKind> = setOf(MAIN, WORK_PROFILE)

        private const val MAIN_USER_ID = 0

        // UserInfo's flags and user types, hidden from the SDK.
        private const val FLAG_MANAGED_PROFILE = 0x20
        private const val FLAG_KNOX_WORKSPACE = 0x1000
        private const val TYPE_MANAGED = "android.os.usertype.profile.MANAGED"
        private val ISOLATED_TYPES = setOf("android.os.usertype.profile.PRIVATE", "android.os.usertype.profile.CLONE")

        /** OEM copies that carry no type of their own: Xiaomi's dual apps (999), Samsung's Knox and Secure Folder. */
        private val ISOLATED_IDS: Set<Int> = (95..96).toSet() + (100..199) + 999

        fun fromWire(wire: String?): UserKind? = entries.firstOrNull { it.wire == wire }

        /** Isolated is asked before work profile: Knox and Secure Folder also carry the managed-profile flag. */
        fun of(userId: Int, userType: String?, flags: Int): UserKind =
            when {
                userId == MAIN_USER_ID -> MAIN
                userType in ISOLATED_TYPES || userId in ISOLATED_IDS || flags and FLAG_KNOX_WORKSPACE != 0 -> ISOLATED
                userType == TYPE_MANAGED || flags and FLAG_MANAGED_PROFILE != 0 -> WORK_PROFILE
                else -> SECONDARY
            }
    }
}

/** Who may use the server: whether every app is paused, and which kinds of user have their apps served. */
data class AccessPolicy(val paused: Boolean, val served: Set<UserKind>) {
    init {
        require(UserKind.MAIN in served) { "the main user is always served" }
    }

    fun serves(kind: UserKind): Boolean = kind in served

    /** What both allow. */
    fun and(other: AccessPolicy): AccessPolicy = AccessPolicy(paused || other.paused, served.intersect(other.served))

    fun withServed(kind: UserKind, serve: Boolean): AccessPolicy {
        require(kind in UserKind.SWITCHABLE) { "$kind cannot be switched" }
        return copy(served = if (serve) served + kind else served - kind)
    }

    companion object {
        val DEFAULT = AccessPolicy(paused = false, served = UserKind.SERVED_BY_DEFAULT)
    }
}

/** A user on the phone, as the settings page lists it. */
data class DeviceUser(val id: Int, val name: String, val kind: UserKind)

/** Evaluated access policy for a specific Android user. */
enum class UserAccess {
    OPEN,
    PAUSED,
    USER_BLOCKED,
}

/**
 * What the manager reads from the server: the policy, the users it applies to, and the server's API version label and
 * powers.
 */
data class AccessState(
    val policy: AccessPolicy,
    val users: List<DeviceUser>,
    val serverApiVersion: String? = null,
    val power: ServerPower = ServerPower.ADB,
) {
    /** Evaluates the full server access policy for [userId] as an exhaustive [UserAccess] value. */
    fun accessForUser(userId: Int): UserAccess {
        val kind = users.firstOrNull { it.id == userId }?.kind ?: UserKind.SECONDARY
        return when {
            policy.paused -> UserAccess.PAUSED
            !policy.serves(kind) -> UserAccess.USER_BLOCKED
            else -> UserAccess.OPEN
        }
    }

    fun toBundle(): Bundle =
        Bundle().apply {
            putBoolean(KEY_PAUSED, policy.paused)
            putStringArrayList(KEY_SERVED, ArrayList(policy.served.map { it.wire }))
            putIntArray(KEY_USER_IDS, users.map { it.id }.toIntArray())
            putStringArrayList(KEY_USER_NAMES, ArrayList(users.map { it.name }))
            putStringArrayList(KEY_USER_KINDS, ArrayList(users.map { it.kind.wire }))
            putString(KEY_POWER, power.wire)
            serverApiVersion?.let { putString(KEY_SERVER_API_VERSION, it) }
        }

    companion object {
        private const val KEY_PAUSED = "access_paused"
        private const val KEY_SERVED = "access_served"
        private const val KEY_USER_IDS = "access_user_ids"
        private const val KEY_USER_NAMES = "access_user_names"
        private const val KEY_USER_KINDS = "access_user_kinds"
        private const val KEY_POWER = "server_power"
        private const val KEY_SERVER_API_VERSION = "server_api_version"

        /** Null when the bundle is not one [toBundle] wrote. */
        fun from(bundle: Bundle): AccessState? {
            val served = bundle.getStringArrayList(KEY_SERVED)?.mapNotNull(UserKind::fromWire)?.toSet() ?: return null
            val ids = bundle.getIntArray(KEY_USER_IDS) ?: return null
            val names = bundle.getStringArrayList(KEY_USER_NAMES) ?: return null
            val kinds = bundle.getStringArrayList(KEY_USER_KINDS) ?: return null
            if (UserKind.MAIN !in served || names.size != ids.size || kinds.size != ids.size) return null
            val users =
                ids.indices.mapNotNull { i -> UserKind.fromWire(kinds[i])?.let { DeviceUser(ids[i], names[i], it) } }
            return AccessState(
                AccessPolicy(bundle.getBoolean(KEY_PAUSED), served),
                users,
                bundle.getString(KEY_SERVER_API_VERSION),
                // A server from before root was one of the shell's.
                ServerPower.fromWire(bundle.getString(KEY_POWER)) ?: ServerPower.ADB,
            )
        }
    }
}
