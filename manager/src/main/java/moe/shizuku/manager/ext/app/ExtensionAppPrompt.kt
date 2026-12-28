package moe.shizuku.manager.ext.app

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.store.InstalledExtension
import moe.shizuku.manager.storage.Area
import moe.shizuku.manager.storage.Keeping
import moe.shizuku.manager.storage.KeyRule
import moe.shizuku.manager.storage.StoredPreferences
import moe.shizuku.manager.storage.StoredValue
import moe.shizuku.manager.storage.open

/** Not in a file, so that a new phone asks again: its launcher has none of the apps yet. */
internal val STORED_APP_OFFERS =
    StoredPreferences(
        "extension_apps",
        Area.CREDENTIAL,
        listOf(KeyRule.Keys(setOf(KEY_WANTED), Keeping.MOMENTARY), KeyRule.Every(Keeping.PRIVATE)),
    )

private const val KEY_WANTED = "wanted"

/** The apps themselves carry this app's package name, so the one that takes over makes its own. */
internal val STORED_EXTENSION_APPS =
    StoredValue(
        "extension_app_parts",
        Keeping.PRIVATE,
        read = {
            val context = ShizukuApplication.appContext
            val had = ExtensionHost.store(context).listEffective().map { it.manifest }
            encodeWanted(had.associate { it.id to ExtensionApps.parts(context, it) })
        },
        write = { bytes ->
            ExtensionAppPrompt(ShizukuApplication.appContext).wanted = decodeWanted(bytes)
            true
        },
    )

internal fun encodeWanted(apps: Map<ExtensionId, Set<ExtensionAppPart>>): ByteArray =
    apps
        .filterValues { it.isNotEmpty() }
        .map { (id, parts) -> "${id.value} ${parts.encoded()}" }
        .joinToString("\n")
        .encodeToByteArray()

internal fun decodeWanted(bytes: ByteArray): Map<ExtensionId, Set<ExtensionAppPart>> =
    bytes
        .decodeToString()
        .lines()
        .mapNotNull { line ->
            ExtensionId.parse(line.substringBefore(' '))?.let { it to decodeParts(line.substringAfter(' ', "")) }
        }
        .toMap()

/** Which extensions the user has been asked about, whatever they said: each is offered as an app once. */
internal class ExtensionAppPrompt(context: Context) {
    private val prefs: SharedPreferences = STORED_APP_OFFERS.open(context)

    fun unasked(extensions: List<InstalledExtension>): List<InstalledExtension> {
        val asked = prefs.getStringSet(KEY_ASKED, emptySet()).orEmpty()
        return extensions.filter {
            it.enabled && !it.hidden && it.manifest.app != null && it.manifest.id.value !in asked
        }
    }

    /** What another install had, until it is made here. */
    var wanted: Map<ExtensionId, Set<ExtensionAppPart>>
        get() = decodeWanted(prefs.getString(KEY_WANTED, "").orEmpty().encodeToByteArray())
        set(value) = prefs.edit { putString(KEY_WANTED, encodeWanted(value).decodeToString()) }

    fun markAsked(id: ExtensionId) {
        val asked = prefs.getStringSet(KEY_ASKED, emptySet()).orEmpty()
        prefs.edit { putStringSet(KEY_ASKED, asked + id.value) }
    }

    /** An answer about [old] holds for [new], which took its place. */
    fun replace(old: ExtensionId, new: ExtensionId) {
        val asked = prefs.getStringSet(KEY_ASKED, emptySet()).orEmpty()
        if (old.value in asked) prefs.edit { putStringSet(KEY_ASKED, asked - old.value + new.value) }
    }

    private companion object {
        const val KEY_ASKED = "asked"
    }
}
