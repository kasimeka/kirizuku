package moe.shizuku.manager.ext.api

import android.content.Context
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.manifest.AccessibilityServiceId
import moe.shizuku.manager.ext.manifest.ListedUse
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asArrayOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.toolbox.accessibility.AccessibilityKeepAlive
import moe.shizuku.manager.toolbox.accessibility.AccessibilityServiceEntry
import moe.shizuku.manager.toolbox.accessibility.AccessibilitySettings
import moe.shizuku.manager.toolbox.accessibility.KeptScope

private const val SERVICES_MAX = 64

/** `accessibility.any_write` does not let an extension read, so nothing here may say what state a service was in. */
internal fun accessibilityApi(app: Context): ApiNamespace =
    apiNamespace("accessibility") {
        on("services") { AccessibilitySettings.installed(app).pageOf(args.page(LIST_ROWS_MAX)) { it.lua() } }
        on("get") {
            val listed = ownManifest().accessibilityServices
            val on = AccessibilitySettings.enabled(app)
            AccessibilitySettings.installed(app).filter { it.id in listed }.lua { it.lua(isOn = it.id in on) }
        }
        on("get_any") {
            val on = AccessibilitySettings.enabled(app)
            AccessibilitySettings.installed(app).pageOf(args.page(LIST_ROWS_MAX)) { it.lua(isOn = it.id in on) }
        }
        on("set_enabled") {
            requireListed(setOf(service()))
            switch(app)
        }
        on("set_any_enabled") { switch(app) }
        on("keep_on") {
            val services = args.services() ?: refuse(ApiErrorCode.INVALID, "'services' is required")
            requireListed(services)
            keep(app, KeptScope.LISTED, services)
        }
        on("keep_any_on") {
            val services = args.services()
            if (services == null) keep(app, KeptScope.EVERYTHING, AccessibilitySettings.enabled(app))
            else keep(app, KeptScope.CHOSEN, services)
        }
        on("stop_keeping_on") {
            AccessibilityKeepAlive.clear(app, context.extensionId)
            LuaValue.Nil
        }
        on("kept_on") {
            val kept = AccessibilityKeepAlive.of(app, context.extensionId)
            record(
                "keeping" to AccessibilityKeepAlive.inForce(app, context.extensionId).isNotEmpty().lua(),
                "on_boot" to (kept?.onBoot ?: true).lua(),
                "services" to kept?.services.orEmpty().filter(mayRead(app)).sorted().lua { it.toString().lua() },
            )
        }
    }

private fun AccessibilityServiceEntry.lua(isOn: Boolean? = null): LuaValue =
    record(
        "id" to id.toString().lua(),
        "label" to label.lua(),
        "app_label" to appLabel.lua(),
        "package_name" to id.packageName.value.lua(),
        "enabled" to isOn?.lua(),
    )

private fun ApiCall.service(): AccessibilityServiceId =
    AccessibilityServiceId.parse(args.text("id"))
        ?: refuse(ApiErrorCode.INVALID, "'id' must be a service, as 'package/class'")

/** Null when absent. An empty list is none. */
private fun ApiArgs.services(): Set<AccessibilityServiceId>? =
    raw("services")?.let { value ->
        value
            .asArrayOrNull()
            ?.takeIf { it.size <= SERVICES_MAX }
            ?.map { it.asStrOrNull()?.let(AccessibilityServiceId::parse) }
            ?.takeIf { null !in it }
            ?.filterNotNull()
            ?.toSet() ?: refuse(ApiErrorCode.INVALID, "'services' must be up to $SERVICES_MAX, as 'package/class'")
    }

private fun ApiCall.requireListed(services: Set<AccessibilityServiceId>) {
    val listed = ownManifest().accessibilityServices
    services
        .firstOrNull { listed[it] != ListedUse.CHANGE }
        ?.let { refuse(ApiErrorCode.DENIED, "'manifest.accessibility' does not list $it as \"change\"") }
}

private fun ApiCall.switch(app: Context): LuaValue {
    val id = service()
    val isOn = args.flag("enabled")
    if (AccessibilitySettings.installed(app).none { it.id == id }) {
        refuse(ApiErrorCode.NOT_FOUND, "no accessibility service is named $id")
    }
    // Before a service goes off: whoever keeps it on would turn it back on at once.
    if (!isOn) AccessibilityKeepAlive.switched(app, context.extensionId, id, isOn = false)
    if (!AccessibilitySettings.setEnabled(app, id, isOn)) {
        refuse(ApiErrorCode.FAILED, "Android did not take the change")
    }
    if (isOn) AccessibilityKeepAlive.switched(app, context.extensionId, id, isOn = true)
    return LuaValue.Nil
}

private fun ApiCall.keep(app: Context, scope: KeptScope, services: Set<AccessibilityServiceId>): LuaValue {
    if (!ExtensionHost.permissions(app).check(context.extensionId, scope.capability)) {
        refuse(ApiErrorCode.DENIED, "allowed only once, and keeping services on needs a permission that lasts")
    }
    AccessibilityKeepAlive.keep(app, context.extensionId, scope, services, args.flagOrNull("on_boot") ?: true)
    return LuaValue.Nil
}

private fun ApiCall.mayRead(app: Context): (AccessibilityServiceId) -> Boolean {
    val manifest = ownManifest()
    fun has(capability: Capability) =
        capability in manifest.capabilities && ExtensionHost.permissions(app).check(context.extensionId, capability)
    val readsAny = has(Capability.ACCESSIBILITY_ANY_READ)
    val readsListed = has(Capability.ACCESSIBILITY)
    return { readsAny || (readsListed && it in manifest.accessibilityServices) }
}
