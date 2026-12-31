package moe.shizuku.manager.toolbox.accessibility

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.ExtensionGrant
import moe.shizuku.manager.ext.cap.PermissionLevel
import moe.shizuku.manager.ext.manifest.AccessibilityServiceId
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.storage.Area
import moe.shizuku.manager.storage.StoredPreferences
import moe.shizuku.manager.storage.open
import moe.shizuku.manager.utils.EnvironmentUtils

internal val STORED_KEEP_ALIVE = StoredPreferences("accessibility_keep_alive", Area.CREDENTIAL)

/** The accessibility services that extensions keep on. */
internal object AccessibilityKeepAlive {
    private const val OWNER_PREFIX = "ext:"

    private const val OLD_ENABLED = "enabled"
    private const val OLD_AUTO_BOOT = "auto_boot"
    private const val OLD_PINNED = "pinned"
    private val OLD_OWNER = requireNotNull(ExtensionId.parse("accessibility"))

    fun of(context: Context, id: ExtensionId): KeptOn? = all(context)[id]

    /** What is kept on for [id] now: nothing while it is off or lacks the permission. */
    fun inForce(context: Context, id: ExtensionId): Set<AccessibilityServiceId> =
        of(context, id)?.let { inForce(context, id, it) }.orEmpty()

    fun wanted(context: Context): Set<AccessibilityServiceId> =
        all(context).flatMapTo(mutableSetOf()) { (id, kept) -> inForce(context, id, kept) }

    fun keep(
        context: Context,
        id: ExtensionId,
        scope: KeptScope,
        asked: Set<AccessibilityServiceId>,
        onBoot: Boolean,
    ) {
        synchronized(this) {
            val services = keepable(asked, AccessibilitySettings.enabled(context), of(context, id))
            store(context, mapOf(id to KeptOn(services, scope, onBoot, EnvironmentUtils.getBootCount())))
        }
        AccessibilityKeepAliveService.refresh(context)
    }

    fun clear(context: Context, id: ExtensionId) {
        synchronized(this) { store(context, mapOf(id to null)) }
        AccessibilityKeepAliveService.refresh(context)
    }

    fun switched(context: Context, by: ExtensionId, service: AccessibilityServiceId, isOn: Boolean) {
        synchronized(this) { store(context, all(context).afterSwitch(by, service, isOn)) }
        AccessibilityKeepAliveService.refresh(context)
    }

    /** What it kept on before it was turned off goes on once it is on again. */
    fun extensionSwitched(context: Context, id: ExtensionId, isOn: Boolean) {
        synchronized(this) {
            val kept = of(context, id) ?: return
            if (isOn) store(context, mapOf(id to kept.copy(boot = EnvironmentUtils.getBootCount())))
        }
        AccessibilityKeepAliveService.refresh(context)
    }

    private fun inForce(context: Context, id: ExtensionId, kept: KeptOn): Set<AccessibilityServiceId> {
        val manifest = ExtensionHost.find(id, context)?.manifest ?: return emptySet()
        val isAllowed =
            ExtensionHost.isExtensionEnabled(context, id.value) &&
                kept.scope.capability in manifest.capabilities &&
                ExtensionHost.permissions(context).check(id, kept.scope.capability)
        return if (isAllowed) kept.inForce(EnvironmentUtils.getBootCount(), manifest.accessibilityServices)
        else emptySet()
    }

    private fun all(context: Context): Map<ExtensionId, KeptOn> =
        synchronized(this) {
            val prefs = STORED_KEEP_ALIVE.open(context)
            prefs.carryOver(context)
            prefs.all
                .mapNotNull { (key, stored) ->
                    if (!key.startsWith(OWNER_PREFIX)) return@mapNotNull null
                    val id = ExtensionId.parse(key.removePrefix(OWNER_PREFIX)) ?: return@mapNotNull null
                    (stored as? String)?.let(::keptOnOf)?.let { id to it }
                }
                .toMap()
        }

    private fun store(context: Context, changed: Map<ExtensionId, KeptOn?>) =
        STORED_KEEP_ALIVE.open(context).edit {
            changed.forEach { (id, kept) ->
                if (kept == null) remove(OWNER_PREFIX + id.value) else putString(OWNER_PREFIX + id.value, kept.stored())
            }
        }

    /** Here rather than once at an update, as a backup of an older kirizuku brings the old form back. */
    private fun SharedPreferences.carryOver(context: Context) {
        if (OLD_ENABLED !in this && OLD_AUTO_BOOT !in this && OLD_PINNED !in this) return
        val autoBoot = if (OLD_AUTO_BOOT in this) getBoolean(OLD_AUTO_BOOT, true) else null
        val kept = keptBefore29(getString(OLD_PINNED, null), autoBoot, EnvironmentUtils.getBootCount())
        edit(commit = true) {
            putString(OWNER_PREFIX + OLD_OWNER.value, kept.stored())
            remove(OLD_ENABLED)
            remove(OLD_AUTO_BOOT)
            remove(OLD_PINNED)
        }
        // `accessibility` allowed all of this until 2.9.0 split it up.
        val permissions = ExtensionHost.permissions(context)
        val adb = PermissionLevel.ADB
        if (permissions.check(OLD_OWNER, Capability.ACCESSIBILITY, adb)) {
            permissions.record(OLD_OWNER, Capability.ACCESSIBILITY_ANY_READ, ExtensionGrant.Permanent, adb)
            permissions.record(OLD_OWNER, Capability.ACCESSIBILITY_ANY_WRITE, ExtensionGrant.Permanent, adb)
            permissions.revoke(OLD_OWNER, Capability.ACCESSIBILITY, adb)
        }
    }
}
