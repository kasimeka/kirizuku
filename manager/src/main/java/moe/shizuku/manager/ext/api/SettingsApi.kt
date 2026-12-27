package moe.shizuku.manager.ext.api

import android.content.Context
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.manifest.AndroidSetting
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ListedUse
import moe.shizuku.manager.ext.settings.ExtensionSettings
import moe.shizuku.manager.ext.settings.Reading
import moe.shizuku.manager.ext.settings.Reviewed
import moe.shizuku.manager.ext.settings.ReviewedChange
import moe.shizuku.manager.ext.settings.SettingRefusal
import moe.shizuku.manager.ext.settings.SettingRight
import moe.shizuku.manager.ext.settings.SettingWatchers
import moe.shizuku.manager.ext.settings.SettingsReviews
import moe.shizuku.manager.ext.settings.Watched
import moe.shizuku.manager.ext.settings.Written
import moe.shizuku.manager.ext.settings.refusalOf
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.vm.LuaValue

private const val SETTINGS_MAX = 64

/** No message here may have a value in it: `settings.any_write` does not let an extension read. */
internal fun settingsApi(app: Context): ApiNamespace =
    apiNamespace("settings") {
        on("names") {
            paged(
                "settings.names",
                LIST_ROWS_MAX,
                { ExtensionSettings.names() ?: refuse(ApiErrorCode.UNAVAILABLE, "Shizuku is not running") },
            ) {
                it.toString().lua()
            }
        }
        on("status") {
            record(
                "held" to ExtensionSettings.heldBy(context.extensionId).lua(),
                "watched" to SettingWatchers.of(app, context.extensionId).orEmpty().lua(),
                "shizuku_running" to isShizukuRunning().lua(),
            )
        }
        on("get") { read(listed()) }
        on("get_any") { read(SettingRight.Any) }
        on("set") { write(listed()) }
        on("set_any") { write(SettingRight.Any) }
        on("keep") { keep() }
        on("reset") {
            ExtensionSettings.release(
                context.extensionId,
                if (args.raw("names") == null) null else args.settings("names", SETTINGS_MAX),
            )
            ExtensionSettings.putBack()
            LuaValue.Nil
        }
        on("watch") { watch(app, Watched.Listed) }
        on("watch_any") { watch(app, Watched.Chosen(args.settings("names", SETTINGS_MAX))) }
        on("unwatch") {
            SettingWatchers.clear(app, context.extensionId)
            LuaValue.Nil
        }
    }

private fun Set<AndroidSetting>.lua(): LuaValue = LuaValue.Array(sorted().map { it.toString().lua() })

private fun ApiCall.listed(): SettingRight = SettingRight.Listed(ownManifest().settings)

private fun ApiCall.read(right: SettingRight): LuaValue {
    val names = args.settings("names", SETTINGS_MAX)
    right.requireAll(names, ListedUse.READ)
    val known = ExtensionSettings.read(names).known()
    return LuaValue.MapVal(known.mapNotNull { (name, value) -> value?.let { name.toString() to it.lua() } }.toMap())
}

private fun ApiCall.write(right: SettingRight): LuaValue {
    val values = args.settingValues("values", SETTINGS_MAX)
    right.requireAll(values.keys, ListedUse.CHANGE)
    return when (val written = ExtensionSettings.set(context.extensionId, values)) {
        Written.Done -> LuaValue.Nil
        is Written.InUse -> inUse(written.holder)
        Written.Unreadable -> refuse(ApiErrorCode.UNAVAILABLE, "Shizuku is not running")
        is Written.Refused -> refuse(ApiErrorCode.FAILED, "Android did not take ${written.setting}; nothing changed")
    }
}

private fun ApiCall.keep(): LuaValue {
    val id = context.extensionId
    val values = args.settingValues("values", SETTINGS_MAX)
    val right = if (Capability.SETTINGS_ANY_WRITE in ownManifest().capabilities) SettingRight.Any else listed()
    right.requireAll(values.keys, ListedUse.CHANGE)
    ExtensionSettings.holderOfAny(values.keys, id)?.let { inUse(it) }
    val current = ExtensionSettings.read(values.keys).known()
    val changes = values.map { (setting, value) -> ReviewedChange(setting, current[setting], value) }
    val allowed =
        when (val reviewed = runBlocking { SettingsReviews.ask(id, changes) }) {
            is Reviewed.Allowed -> reviewed.settings
            Reviewed.Refused -> refuse(ApiErrorCode.DENIED, "the user refused")
            Reviewed.NotShown -> refuse(ApiErrorCode.DENIED, "the extension's screen has to be open to ask the user")
            Reviewed.Busy -> refuse(ApiErrorCode.BUSY, "the user is looking at other changes")
        }
    val kept = ExtensionSettings.keep(id, values.filterKeys { it in allowed })
    if (kept.isEmpty()) refuse(ApiErrorCode.FAILED, "Android did not take any of them")
    return record("kept" to kept.lua())
}

private fun ApiCall.watch(app: Context, watched: Watched): LuaValue {
    if (!ownManifest().hooks.onSettingChanged) {
        refuse(ApiErrorCode.UNSUPPORTED, "the manifest has no 'hooks.on_setting_changed'")
    }
    if (!ExtensionHost.permissions(app).check(context.extensionId, watched.capability)) {
        refuse(ApiErrorCode.DENIED, "allowed only once, and listening needs a permission that lasts")
    }
    SettingWatchers.set(app, context.extensionId, watched)
    return LuaValue.Nil
}

private fun SettingRight.requireAll(settings: Set<AndroidSetting>, use: ListedUse) = settings.forEach { setting ->
    when (refusalOf(setting, use)) {
        null -> Unit
        SettingRefusal.NOT_LISTED ->
            refuse(ApiErrorCode.DENIED, "'manifest.settings' does not list $setting as \"${use.wire}\"")
        SettingRefusal.PROTECTED -> refuse(ApiErrorCode.DENIED, "no extension may change $setting")
    }
}

private fun Map<AndroidSetting, Reading>.known(): Map<AndroidSetting, String?> = mapValues { (_, reading) ->
    when (reading) {
        is Reading.Known -> reading.value
        Reading.Unreadable -> refuse(ApiErrorCode.UNAVAILABLE, "Shizuku is not running")
    }
}

private fun inUse(holder: ExtensionId): Nothing {
    val name = ExtensionHost.find(holder)?.manifest?.name ?: holder.value
    throw InUseException(name, "$name has changed it already")
}
