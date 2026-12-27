package moe.shizuku.manager.toolbox.accessibility

import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.manifest.AccessibilityServiceId
import moe.shizuku.manager.ext.manifest.ListedUse
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Which services an extension asked to keep on. */
internal enum class KeptScope(val wire: String, val capability: Capability) {
    /** Those that its manifest marks as changed. */
    LISTED("listed", Capability.ACCESSIBILITY),
    CHOSEN("chosen", Capability.ACCESSIBILITY_ANY_WRITE),

    /** Every one that was on, and those that it turns on later. */
    EVERYTHING("everything", Capability.ACCESSIBILITY_ANY_WRITE),
}

/** @param boot the boot in which it was last asked for: without [onBoot] it ends with that one. */
internal data class KeptOn(
    val services: Set<AccessibilityServiceId>,
    val scope: KeptScope,
    val onBoot: Boolean,
    val boot: Int,
)

/** The services of [asked] that are on; one that is kept already may be off only until it is put back. */
internal fun keepable(
    asked: Set<AccessibilityServiceId>,
    on: Set<AccessibilityServiceId>,
    kept: KeptOn?,
): Set<AccessibilityServiceId> = asked intersect (on + kept?.services.orEmpty())

/** What is kept on for an extension that is on and has the permission, with what its manifest lists by now. */
internal fun KeptOn.inForce(
    boot: Int,
    listed: Map<AccessibilityServiceId, ListedUse>,
): Set<AccessibilityServiceId> =
    when {
        !onBoot && this.boot != boot -> emptySet()
        scope == KeptScope.LISTED -> services.filterTo(mutableSetOf()) { listed[it] == ListedUse.CHANGE }
        else -> services
    }

/** Once [by] turned [service] on or off: one turned off is kept on by nobody, or it would come straight back. */
internal fun <T> Map<T, KeptOn>.afterSwitch(by: T, service: AccessibilityServiceId, isOn: Boolean): Map<T, KeptOn> =
    mapValues { (owner, kept) ->
        when {
            !isOn -> kept.copy(services = kept.services - service)
            owner == by && kept.scope == KeptScope.EVERYTHING -> kept.copy(services = kept.services + service)
            else -> kept
        }
    }

private const val SERVICES = "services"
private const val SCOPE = "scope"
private const val ON_BOOT = "on_boot"
private const val BOOT = "boot"

internal fun KeptOn.stored(): String =
    JSONObject()
        .put(SERVICES, JSONArray(services.map { it.toString() }))
        .put(SCOPE, scope.wire)
        .put(ON_BOOT, onBoot)
        .put(BOOT, boot)
        .toString()

internal fun keptOnOf(stored: String): KeptOn? =
    try {
        val json = JSONObject(stored)
        val services = json.getJSONArray(SERVICES)
        KeptScope.entries
            .firstOrNull { it.wire == json.getString(SCOPE) }
            ?.let { scope ->
                KeptOn(
                    (0..<services.length()).mapNotNull { AccessibilityServiceId.parse(services.getString(it)) }.toSet(),
                    scope,
                    json.getBoolean(ON_BOOT),
                    json.getInt(BOOT),
                )
            }
    } catch (_: JSONException) {
        null
    }

/** What kirizuku before 2.9.0 stored for its own Accessibility extension, the only one that could keep services on. */
internal fun keptBefore29(pinned: String?, autoBoot: Boolean?, boot: Int): KeptOn =
    KeptOn(serviceIds(pinned), KeptScope.CHOSEN, onBoot = autoBoot ?: true, boot)

/** Android's own form of such a list. */
internal fun serviceIds(list: String?): Set<AccessibilityServiceId> =
    list.orEmpty().split(':').mapNotNull(AccessibilityServiceId::parse).toSet()
