package moe.shizuku.manager.ext.settings

import android.content.Context
import androidx.core.content.edit
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ext.manifest.AndroidSetting
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.storage.Area
import moe.shizuku.manager.storage.Keeping
import moe.shizuku.manager.storage.KeyRule
import moe.shizuku.manager.storage.StoredPreferences
import moe.shizuku.manager.storage.open
import org.json.JSONException
import org.json.JSONObject

/** The [Hold] of each setting that an extension changed, by the setting. Whoever takes over has to put them back. */
internal val STORED_SETTING_HOLDS =
    StoredPreferences("ext_setting_holds", Area.CREDENTIAL, listOf(KeyRule.Every(Keeping.PRIVATE)))

internal sealed interface Written {
    data object Done : Written

    data class InUse(val holder: ExtensionId) : Written

    /** While it was asking. */
    data object TurnedOff : Written

    /** Nothing was changed. */
    data object Unreadable : Written

    /** Android kept [setting] as it was, and the others are as they were. */
    data class Refused(val setting: AndroidSetting) : Written
}

/** The settings that extensions changed. One change at a time, so that nobody reads one that is half done. */
internal object ExtensionSettings {
    private val app: Context
        get() = ShizukuApplication.appContext

    private val device by lazy { SettingsDevice(app) }

    /** What each extension that listens takes its settings to be, so that its own changes are no news to it. */
    private val known = HashMap<ExtensionId, Map<AndroidSetting, String?>>()

    fun read(settings: Set<AndroidSetting>): Map<AndroidSetting, Reading> = device.read(settings)

    fun names(): List<AndroidSetting>? = device.names()

    fun heldBy(id: ExtensionId): Set<AndroidSetting> = holds().filterValues { it.holder == id && !it.isReleasing }.keys

    fun holderOfAny(settings: Set<AndroidSetting>, id: ExtensionId): ExtensionId? =
        holds().heldByAnother(settings, id)?.holder

    /** Null for a setting that is not to be there, here and in [keep]. */
    fun set(id: ExtensionId, values: Map<AndroidSetting, String?>): Written =
        synchronized(this) {
            val holds = holds()
            holds.refusal(values.keys, id, ExtensionHost.isExtensionEnabled(app, id.value))?.let {
                return it
            }
            val current = device.read(values.keys).mapValues { (_, reading) -> reading as? Reading.Known }
            if (current.values.any { it == null }) return Written.Unreadable
            // Before the first change: a process that dies halfway still knows what to put back.
            store(values.mapValues { (setting, value) -> holds[setting].next(id, current[setting]?.value, value) })
            val refused = values.entries.firstOrNull { (setting, value) -> !write(id, setting, value) }
            if (refused == null) return Written.Done
            // The refused one too: Android may have stored something else than it was given.
            (values.keys.takeWhile { it != refused.key } + refused.key).forEach {
                val _ = write(id, it, current[it]?.value)
            }
            store(values.keys.associateWith { holds[it] })
            Written.Refused(refused.key)
        }

    /** For good, so nobody holds it from then on. The settings that took. */
    fun keep(id: ExtensionId, values: Map<AndroidSetting, String?>): Set<AndroidSetting> =
        synchronized(this) {
            val free = values.filterKeys { holds().heldByAnother(setOf(it), id) == null }
            val kept = free.filter { (setting, value) -> write(id, setting, value) }.keys
            store(kept.associateWith { null })
            kept
        }

    /** Gives back [settings], or all that [id] holds; what cannot be put back yet is when the server starts. */
    fun release(id: ExtensionId, settings: Set<AndroidSetting>? = null) {
        synchronized(this) {
            val released =
                holds().filter { (setting, hold) ->
                    hold.holder == id && (settings == null || setting in settings)
                }
            store(released.mapValues { (_, hold) -> hold.copy(isReleasing = true) })
        }
    }

    /** Blocking. Only what was given back. */
    fun putBack() {
        synchronized(this) {
            val releasing = holds().filterValues { it.isReleasing }
            if (releasing.isEmpty()) return
            val current = device.read(releasing.keys)
            val done = releasing.filter { (setting, hold) ->
                when (val reading = current[setting]) {
                    is Reading.Known ->
                        when (val undo = hold.undo(reading.value)) {
                            is Undo.PutBack -> write(hold.holder, setting, undo.value)
                            Undo.Leave -> true
                        }
                    Reading.Unreadable,
                    null -> false
                }
            }
            store(done.mapValues { null })
        }
    }

    /** What changed for [id] since it last looked at [settings]; the first look is no change. */
    fun news(id: ExtensionId, settings: Set<AndroidSetting>): List<SettingChange> =
        synchronized(this) {
            val before = known[id].orEmpty().filterKeys { it in settings }
            val now =
                device.read(settings).mapNotNull { (setting, reading) ->
                    (reading as? Reading.Known)?.let { setting to it.value }
                }
            known[id] = before + now
            changes(before, now.toMap())
        }

    fun forget(id: ExtensionId) {
        synchronized(this) { known.remove(id) }
    }

    private fun write(id: ExtensionId, setting: AndroidSetting, value: String?): Boolean {
        val written = device.write(setting, value)
        if (written) known[id]?.takeIf { setting in it }?.let { known[id] = it + (setting to value) }
        return written
    }

    private fun holds(): Map<AndroidSetting, Hold> =
        STORED_SETTING_HOLDS.open(app)
            .all
            .mapNotNull { (name, stored) ->
                val setting = AndroidSetting.parse(name) ?: return@mapNotNull null
                (stored as? String)?.let(::holdOf)?.let { setting to it }
            }
            .toMap()

    /** On the disk before it returns. A null [Hold] is none. */
    private fun store(changed: Map<AndroidSetting, Hold?>) {
        if (changed.isEmpty()) return
        STORED_SETTING_HOLDS.open(app).edit(commit = true) {
            changed.forEach { (setting, hold) ->
                if (hold == null) remove(setting.toString()) else putString(setting.toString(), hold.stored())
            }
        }
    }
}

/** @param value null when the setting is gone; [previous] when it was not there. */
internal data class SettingChange(val setting: AndroidSetting, val value: String?, val previous: String?)

internal fun changes(before: Map<AndroidSetting, String?>, now: Map<AndroidSetting, String?>): List<SettingChange> =
    now.filter { (setting, value) -> setting in before && before[setting] != value }
        .map { (setting, value) -> SettingChange(setting, value, before[setting]) }

private const val HOLDER = "holder"
private const val BEFORE = "before"
private const val WRITTEN = "written"
private const val RELEASING = "releasing"

internal fun Hold.stored(): String =
    JSONObject()
        .put(HOLDER, holder.value)
        .put(BEFORE, before)
        .put(WRITTEN, written)
        .put(RELEASING, isReleasing)
        .toString()

internal fun holdOf(stored: String): Hold? =
    try {
        val json = JSONObject(stored)
        ExtensionId.parse(json.getString(HOLDER))?.let {
            Hold(
                it,
                before = if (json.has(BEFORE)) json.getString(BEFORE) else null,
                written = if (json.has(WRITTEN)) json.getString(WRITTEN) else null,
                isReleasing = json.getBoolean(RELEASING),
            )
        }
    } catch (_: JSONException) {
        null
    }
