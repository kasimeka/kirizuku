package moe.shizuku.manager.ext.store

import android.content.Context
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.PermissionLevel
import moe.shizuku.manager.ext.manifest.ExtensionId

/** For what goes on without the extension. Root's for good allows ADB's too. */
fun isAllowedForGood(context: Context, id: ExtensionId, capability: Capability): Boolean =
    ExtensionHost.permissions(context).listGrants(id, PermissionLevel.ADB)[capability] == Permanent

/** Whether what [id] has set up with [capability] may stay: it is there, on, and allowed. */
fun mayKeep(context: Context, id: ExtensionId, capability: Capability): Boolean =
    ExtensionHost.isExtensionEnabled(context, id.value) &&
        capability in ExtensionHost.find(id, context)?.manifest?.capabilities.orEmpty() &&
        isAllowedForGood(context, id, capability)
