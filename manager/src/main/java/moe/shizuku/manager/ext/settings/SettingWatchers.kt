package moe.shizuku.manager.ext.settings

import android.content.Context
import androidx.core.content.edit
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.manifest.AndroidSetting
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.storage.Area
import moe.shizuku.manager.storage.StoredPreferences
import moe.shizuku.manager.storage.open

/** Which settings each extension asked to hear of, by its id. */
internal val STORED_SETTING_WATCHERS = StoredPreferences("ext_setting_watchers", Area.CREDENTIAL)

internal sealed interface Watched {
    val capability: Capability

    /** Those in the manifest, as it is when they are watched. */
    data object Listed : Watched {
        override val capability = Capability.SETTINGS
    }

    data class Chosen(val settings: Set<AndroidSetting>) : Watched {
        override val capability = Capability.SETTINGS_ANY_READ
    }
}

/** Null when the manifest does not allow it, as after an update. */
internal fun Watched.settings(manifest: ExtensionManifest): Set<AndroidSetting>? =
    if (!manifest.hooks.onSettingChanged || capability !in manifest.capabilities) null
    else
        when (this) {
            Watched.Listed -> manifest.settings.keys
            is Watched.Chosen -> settings
        }

private const val LISTED = "listed"

/** No name of a setting has a space in it. */
internal fun Watched.stored(): String =
    when (this) {
        Watched.Listed -> LISTED
        is Watched.Chosen -> settings.joinToString(" ")
    }

internal fun watchedOf(stored: String): Watched =
    if (stored == LISTED) Watched.Listed
    else Watched.Chosen(stored.split(' ').mapNotNull(AndroidSetting::parse).toSet())

/** Which extensions hear that a setting changed, for as long as the user allows it. */
internal object SettingWatchers {
    fun of(context: Context, id: ExtensionId): Set<AndroidSetting>? {
        val watched = STORED_SETTING_WATCHERS.open(context).getString(id.value, null)?.let(::watchedOf) ?: return null
        if (!ExtensionHost.permissions(context).check(id, watched.capability)) return null
        return ExtensionHost.find(id)?.manifest?.let(watched::settings)
    }

    fun set(context: Context, id: ExtensionId, watched: Watched) {
        STORED_SETTING_WATCHERS.open(context).edit { putString(id.value, watched.stored()) }
        SettingsWatchService.refresh(context)
    }

    fun clear(context: Context, id: ExtensionId) {
        STORED_SETTING_WATCHERS.open(context).edit { remove(id.value) }
        SettingsWatchService.refresh(context)
    }

    /** Those of extensions that are on. */
    fun active(context: Context): Map<ExtensionId, Set<AndroidSetting>> =
        STORED_SETTING_WATCHERS.open(context)
            .all
            .keys
            .mapNotNull(ExtensionId::parse)
            .filter { ExtensionHost.isExtensionEnabled(context, it.value) }
            .mapNotNull { id -> of(context, id)?.let { id to it } }
            .toMap()
}
