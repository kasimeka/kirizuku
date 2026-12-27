package moe.shizuku.manager.toolbox.autostart

import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.store.ExtensionStore
import moe.shizuku.manager.manage.AppOps

private val AUTOSTART = requireNotNull(ExtensionId.parse("autostart"))

/**
 * App ops does the same, so Block autostart is off from the start. It stays on for those who block apps with it, as
 * turning it off would let them go. The server has to run to tell, so this is settled when it first does.
 */
internal fun settleAutoStart(store: ExtensionStore) {
    if (store.hasChoice(AUTOSTART)) return
    val isUsed = AppOps.readOpDeniedInstalled(AutoStartGate.OP).isNotEmpty()
    store.setEnabled(AUTOSTART, isUsed)
    store.setHidden(AUTOSTART, !isUsed)
}
