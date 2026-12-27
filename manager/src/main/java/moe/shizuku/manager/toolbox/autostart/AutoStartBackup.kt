package moe.shizuku.manager.toolbox.autostart

import moe.shizuku.manager.manage.AppOps
import moe.shizuku.manager.storage.Keeping
import moe.shizuku.manager.storage.StoredValue
import moe.shizuku.manager.storage.strings
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import org.json.JSONArray
import org.json.JSONException
import rikka.shizuku.Shizuku

/** The apps that may not start by themselves. Android keeps the list, and the shell reads and writes it. */
internal val STORED_AUTOSTART =
    StoredValue(
        "autostart",
        Keeping.OF_THE_DEVICE,
        read = {
            if (shellAvailable()) {
                val self = UserId.self()
                val apps = AppOps.readOpDeniedInstalled(AutoStartGate.OP).map { it.stored(self) }
                JSONArray(apps.sorted()).toString().encodeToByteArray()
            } else {
                null
            }
        },
        write = { bytes -> parse(bytes)?.takeIf { shellAvailable() }?.let(::deny) != null },
    )

/** A copy of a user this device lacks fails to write and changes nothing: Android has the record. */
private fun deny(apps: Set<UserPackage>) {
    val denied = AppOps.readOpDeniedInstalled(AutoStartGate.OP)
    (denied - apps).forEach {
        val _ = AppOps.setOpBlocked(it, AutoStartGate.OP, false)
    }
    (apps - denied).forEach {
        val _ = AppOps.setOpBlocked(it, AutoStartGate.OP, true)
    }
}

private fun parse(bytes: ByteArray): Set<UserPackage>? =
    try {
        val self = UserId.self()
        JSONArray(bytes.decodeToString()).strings()?.mapNotNullTo(mutableSetOf()) { UserPackage.parse(it.trim(), self) }
    } catch (_: JSONException) {
        null
    }

private fun shellAvailable(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
