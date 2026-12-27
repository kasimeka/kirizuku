package moe.shizuku.manager.ext.app

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.store.InstalledExtension

/** Which extensions the user has been asked about, whatever they said: each is offered as an app once. */
internal class ExtensionAppPrompt(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("extension_apps", Context.MODE_PRIVATE)

    fun unasked(extensions: List<InstalledExtension>): List<InstalledExtension> {
        val asked = prefs.getStringSet(KEY_ASKED, emptySet()).orEmpty()
        return extensions.filter {
            it.enabled && !it.hidden && it.manifest.app != null && it.manifest.id.value !in asked
        }
    }

    fun markAsked(id: ExtensionId) {
        val asked = prefs.getStringSet(KEY_ASKED, emptySet()).orEmpty()
        prefs.edit { putStringSet(KEY_ASKED, asked + id.value) }
    }

    private companion object {
        const val KEY_ASKED = "asked"
    }
}
