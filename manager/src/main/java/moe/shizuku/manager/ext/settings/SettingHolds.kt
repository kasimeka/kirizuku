package moe.shizuku.manager.ext.settings

import moe.shizuku.manager.ext.manifest.AndroidSetting
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ListedUse

/** What an extension may do with settings, by the list in its manifest or by a permission for all of them. */
internal sealed interface SettingRight {
    data class Listed(val uses: Map<AndroidSetting, ListedUse>) : SettingRight

    data object Any : SettingRight
}

internal enum class SettingRefusal {
    /** The manifest does not list it, or only to read it. */
    NOT_LISTED,

    /** No extension may change it. */
    PROTECTED,
}

internal fun SettingRight.refusalOf(setting: AndroidSetting, use: ListedUse): SettingRefusal? {
    val isCovered =
        when (this) {
            is SettingRight.Listed -> uses[setting]?.let { it >= use } == true
            SettingRight.Any -> true
        }
    return when {
        use == ListedUse.CHANGE && setting.isProtected -> PROTECTED
        !isCovered -> NOT_LISTED
        else -> null
    }
}

/**
 * A setting that an extension changed, and will give back.
 *
 * @param before null when the setting was not there, as [written] is when it was taken away.
 * @param isReleasing whether the extension is done with it, and only the undo is left to do.
 */
internal data class Hold(
    val holder: ExtensionId,
    val before: String?,
    val written: String?,
    val isReleasing: Boolean = false,
)

/** Whoever changes a setting first has it until they give it back. */
internal fun Map<AndroidSetting, Hold>.heldByAnother(settings: Set<AndroidSetting>, id: ExtensionId): Hold? =
    settings.firstNotNullOfOrNull { setting ->
        this[setting]?.takeIf { it.holder != id && !it.isReleasing }
    }

/** The hold of [id] once it writes [value] over [current]. What something else wrote meanwhile is what goes back. */
internal fun Hold?.next(id: ExtensionId, current: String?, value: String?): Hold =
    Hold(id, before = if (this != null && current == written) before else current, written = value)

/** Why [id] cannot change [settings]; null when it can. */
internal fun Map<AndroidSetting, Hold>.refusal(
    settings: Set<AndroidSetting>,
    id: ExtensionId,
    isEnabled: Boolean,
): Written? =
    if (isEnabled) heldByAnother(settings, id)?.let { Written.InUse(it.holder) }
    // What it changed would never be put back, as that is done when it is turned off.
    else Written.TurnedOff

internal sealed interface Undo {
    /** @param value null to delete the setting. */
    data class PutBack(val value: String?) : Undo

    /** Something else changed it since, and that stays. */
    data object Leave : Undo
}

internal fun Hold.undo(current: String?): Undo = if (current == written) Undo.PutBack(before) else Undo.Leave
