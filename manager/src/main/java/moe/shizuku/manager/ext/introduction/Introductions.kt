package moe.shizuku.manager.ext.introduction

import android.content.Context
import androidx.core.content.edit
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.store.InstalledExtension
import moe.shizuku.manager.storage.Area
import moe.shizuku.manager.storage.Keeping
import moe.shizuku.manager.storage.KeyRule
import moe.shizuku.manager.storage.StoredPreferences
import moe.shizuku.manager.storage.open

internal val STORED_INTRODUCTIONS =
    StoredPreferences("extension_introductions", Area.CREDENTIAL, listOf(KeyRule.Every(Keeping.PRIVATE)))

/**
 * The built-in extensions that start off and say in their manifest what they are for: each is introduced once, after an
 * update of the app. An install that was never updated has enough to show as it is, and hears of them with the next
 * one.
 */
internal class Introductions(private val context: Context) {
    private val prefs = STORED_INTRODUCTIONS.open(context)

    fun due(): List<InstalledExtension> {
        val store = ExtensionHost.store(context)
        val seen = prefs.getStringSet(KEY_SEEN, emptySet()).orEmpty()
        if (!wasUpdated()) return emptyList()
        // One that was updated since is the user's copy by now.
        val bundled = store.listBuiltIn().map { it.manifest.id }
        return store.listEffective().filter {
            val id = it.manifest.id
            id in bundled && isDue(it, isKnown = id.value in seen || store.hasChoice(id))
        }
    }

    fun markSeen(ids: List<ExtensionId>) {
        val seen = prefs.getStringSet(KEY_SEEN, emptySet()).orEmpty()
        prefs.edit { putStringSet(KEY_SEEN, seen + ids.map { it.value }) }
    }

    private fun wasUpdated(): Boolean =
        context.packageManager.getPackageInfo(context.packageName, 0).let { it.lastUpdateTime > it.firstInstallTime }

    companion object {
        private const val KEY_SEEN = "seen"

        /** Of one that came with the app. Whoever saw it here, or turned it on or off, knows it. */
        internal fun isDue(extension: InstalledExtension, isKnown: Boolean): Boolean {
            val isOff = !extension.enabled && !extension.hidden
            return isOff && !isKnown && extension.manifest.introduction.isNotEmpty()
        }
    }
}
