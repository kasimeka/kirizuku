package moe.shizuku.manager.ext.store

import android.content.Context
import androidx.core.content.edit
import moe.shizuku.manager.storage.Area
import moe.shizuku.manager.storage.Keeping
import moe.shizuku.manager.storage.KeyRule
import moe.shizuku.manager.storage.StoredPreferences
import moe.shizuku.manager.storage.open
import moe.shizuku.manager.utils.UpdateHelper

internal val STORED_UPDATE_OFFERS =
    StoredPreferences("extension_updates", Area.CREDENTIAL, listOf(KeyRule.Every(Keeping.PRIVATE)))

/**
 * Offers newer extensions when the app is opened, looking at most once an hour and offering each version once. The
 * setting that turns the app's own update checks off turns these off too, and so does Harakiri.
 */
class ExtensionUpdatePrompt(context: Context) {
    private val prefs = STORED_UPDATE_OFFERS.open(context)

    /** Every update there is, or nothing when no look is due or none of them is new since the last offer. */
    suspend fun offer(installed: () -> List<InstalledExtension>, now: Long): List<ExtensionUpdate> {
        if (!UpdateHelper.mayCheckByItself() || !isCheckDue(prefs.getLong(KEY_CHECKED_AT, 0L), now)) {
            return emptyList()
        }
        val check = ExtensionCatalog.checkUpdates(installed())
        // Without an answer there was no look, so the next opening of the app takes it.
        if (check.failed) return emptyList()
        val offered = prefs.getStringSet(KEY_OFFERED, emptySet()).orEmpty()
        val keys = check.updates.map(::offerKey).toSet()
        prefs.edit {
            putLong(KEY_CHECKED_AT, now)
            putStringSet(KEY_OFFERED, keys)
        }
        return if (offered.containsAll(keys)) emptyList() else check.updates
    }

    /** A failed install must not spend the offer. */
    fun handBack(update: ExtensionUpdate) {
        val offered = prefs.getStringSet(KEY_OFFERED, emptySet()).orEmpty()
        prefs.edit { putStringSet(KEY_OFFERED, offered - offerKey(update)) }
    }

    companion object {
        private const val KEY_CHECKED_AT = "checked_at"
        private const val KEY_OFFERED = "offered"
        private const val INTERVAL_MS = 60 * 60 * 1000L

        /** A clock set back since the last look makes one due, rather than none until it has caught up. */
        internal fun isCheckDue(checkedAt: Long, now: Long): Boolean = now - checkedAt !in 0 until INTERVAL_MS

        internal fun offerKey(update: ExtensionUpdate): String =
            "${update.extension.manifest.id.value}@${update.latestVersion}"
    }
}
