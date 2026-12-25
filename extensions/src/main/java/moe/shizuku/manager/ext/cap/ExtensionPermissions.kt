package moe.shizuku.manager.ext.cap

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import moe.shizuku.manager.ext.manifest.ExtensionId

/** Decision returned by the runtime permission prompt for a sensitive extension capability. */
sealed interface ExtensionGrant {
    data object Permanent : ExtensionGrant

    data class Timed(val expiresAtMs: Long) : ExtensionGrant

    data object Once : ExtensionGrant

    data object Denied : ExtensionGrant
}

/** Persists per-extension runtime grants for elevated and high-risk capabilities. */
class ExtensionPermissions(
    private val prefs: SharedPreferences,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    constructor(
        context: Context
    ) : this(context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

    fun check(extensionId: ExtensionId, capability: Capability): Boolean {
        if (capability.risk == RiskLevel.STANDARD) return true
        val key = keyFor(extensionId, capability)
        val raw = prefs.getString(key, null) ?: return false
        return when {
            raw == PERMANENT -> true
            raw.startsWith(UNTIL_PREFIX) -> {
                val expiresAtMs = raw.removePrefix(UNTIL_PREFIX).toLongOrNull()
                if (expiresAtMs != null && expiresAtMs > clockMs()) {
                    true
                } else {
                    prefs.edit { remove(key) }
                    false
                }
            }
            else -> false
        }
    }

    fun record(extensionId: ExtensionId, capability: Capability, grant: ExtensionGrant) {
        val key = keyFor(extensionId, capability)
        when (grant) {
            ExtensionGrant.Permanent -> prefs.edit { putString(key, PERMANENT) }
            is ExtensionGrant.Timed -> prefs.edit { putString(key, "$UNTIL_PREFIX${grant.expiresAtMs}") }
            ExtensionGrant.Once -> Unit
            ExtensionGrant.Denied -> prefs.edit { remove(key) }
        }
    }

    fun listGrants(extensionId: ExtensionId): Map<Capability, ExtensionGrant> {
        val prefix = "${extensionId.value}:"
        val now = clockMs()
        val result = linkedMapOf<Capability, ExtensionGrant>()
        prefs.all.forEach { (key, value) ->
            if (!key.startsWith(prefix)) return@forEach
            val cap = Capability.fromId(key.removePrefix(prefix)) ?: return@forEach
            val raw = value as? String ?: return@forEach
            when {
                raw == PERMANENT -> result[cap] = ExtensionGrant.Permanent
                raw.startsWith(UNTIL_PREFIX) -> {
                    val expiresAtMs = raw.removePrefix(UNTIL_PREFIX).toLongOrNull()
                    if (expiresAtMs != null && expiresAtMs > now) {
                        result[cap] = ExtensionGrant.Timed(expiresAtMs)
                    }
                }
            }
        }
        return result
    }

    fun revoke(extensionId: ExtensionId, capability: Capability) {
        prefs.edit { remove(keyFor(extensionId, capability)) }
    }

    fun revokeAll(extensionId: ExtensionId) {
        val prefix = "${extensionId.value}:"
        val keys = prefs.all.keys.filter { it.startsWith(prefix) }
        if (keys.isEmpty()) return
        prefs.edit { keys.forEach(::remove) }
    }

    private fun keyFor(extensionId: ExtensionId, capability: Capability): String =
        "${extensionId.value}:${capability.id}"

    companion object {
        private const val PREFS_NAME = "ext_permissions"
        private const val PERMANENT = "permanent"
        private const val UNTIL_PREFIX = "until:"
        const val FIVE_MINUTES_MS = 5L * 60L * 1000L
    }
}
