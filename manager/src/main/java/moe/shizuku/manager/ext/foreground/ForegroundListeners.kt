package moe.shizuku.manager.ext.foreground

import android.content.Context
import androidx.core.content.edit
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.storage.Area
import moe.shizuku.manager.storage.StoredPreferences
import moe.shizuku.manager.storage.open
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** What each extension asked for, by its id. */
internal val STORED_FOREGROUND = StoredPreferences("ext_foreground", Area.CREDENTIAL)

internal sealed interface Asked {
    val capability: Capability

    /** The apps in the manifest, as it is when they are watched. */
    data class Listed(val graceMs: Long?) : Asked {
        override val capability = Capability.FOREGROUND
    }

    data class Chosen(val packages: Set<String>, val graceMs: Long?) : Asked {
        override val capability = Capability.FOREGROUND_ANY
    }

    data object EveryApp : Asked {
        override val capability = Capability.FOREGROUND_ANY
    }
}

internal fun Asked.listening(manifest: ExtensionManifest): Listening? =
    if (!manifest.hooks.onAppChanged || capability !in manifest.capabilities) null
    else
        when (this) {
            is Asked.Listed -> Listening.Named(manifest.watchedApps.map { it.value }.toSet(), graceMs, Others.UNNAMED)
            is Asked.Chosen -> Listening.Named(packages, graceMs, Others.NAMED)
            Asked.EveryApp -> Listening.EveryApp
        }

/** Which extensions hear that another app came to the front, for as long as the user allows it. */
internal object ForegroundListeners {
    fun of(context: Context, id: ExtensionId): Listening? {
        val asked = STORED_FOREGROUND.open(context).getString(id.value, null)?.let(::askedOf) ?: return null
        if (!ExtensionHost.permissions(context).check(id, asked.capability)) return null
        return ExtensionHost.find(id)?.manifest?.let(asked::listening)
    }

    fun set(context: Context, id: ExtensionId, asked: Asked) {
        STORED_FOREGROUND.open(context).edit { putString(id.value, asked.stored()) }
        ForegroundService.refresh(context)
    }

    fun clear(context: Context, id: ExtensionId) {
        STORED_FOREGROUND.open(context).edit { remove(id.value) }
        ForegroundService.refresh(context)
    }

    /** Those of extensions that are on. */
    fun active(context: Context): Map<ExtensionId, Listening> =
        STORED_FOREGROUND.open(context)
            .all
            .keys
            .mapNotNull(ExtensionId::parse)
            .filter { ExtensionHost.isExtensionEnabled(context, it.value) }
            .mapNotNull { id -> of(context, id)?.let { id to it } }
            .toMap()
}

private const val KIND = "kind"
private const val LISTED = "listed"
private const val CHOSEN = "chosen"
private const val EVERY = "every"
private const val APPS = "apps"
private const val GRACE_MS = "grace_ms"

internal fun Asked.stored(): String =
    when (this) {
        is Asked.Listed -> JSONObject().put(KIND, LISTED).put(GRACE_MS, graceMs)
        is Asked.Chosen -> JSONObject().put(KIND, CHOSEN).put(APPS, JSONArray(packages)).put(GRACE_MS, graceMs)
        Asked.EveryApp -> JSONObject().put(KIND, EVERY)
    }.toString()

internal fun askedOf(stored: String): Asked? =
    try {
        val json = JSONObject(stored)
        val graceMs = if (json.has(GRACE_MS)) json.getLong(GRACE_MS) else null
        when (json.getString(KIND)) {
            LISTED -> Asked.Listed(graceMs)
            CHOSEN -> {
                val apps = json.getJSONArray(APPS)
                Asked.Chosen((0..<apps.length()).map(apps::getString).toSet(), graceMs)
            }
            EVERY -> Asked.EveryApp
            else -> null
        }
    } catch (_: JSONException) {
        null
    }
