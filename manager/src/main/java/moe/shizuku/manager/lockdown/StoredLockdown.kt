package moe.shizuku.manager.lockdown

import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

private const val OWNER = "owner"
private const val LOCKED = "locked"
private const val ONLY = "only"
private const val SUSPENDED = "suspended"

internal fun Lockdown.stored(): String =
    JSONObject()
        .put(OWNER, owner.value)
        .apply {
            when (scope) {
                is LockdownScope.AllBut -> put(LOCKED, scope.apps.stored())
                is LockdownScope.Only -> put(ONLY, scope.app.numbered())
            }
        }
        .put(SUSPENDED, suspended.stored())
        .toString()

/** Null for what is no whole lockdown. */
internal fun parseLockdown(stored: String): Lockdown? =
    try {
        val json = JSONObject(stored)
        val owner = ExtensionId.parse(json.getString(OWNER))
        val scope =
            if (json.has(ONLY)) parseApp(json.getString(ONLY))?.let(LockdownScope::Only)
            else LockdownScope.AllBut(json.getJSONArray(LOCKED).apps())
        if (owner == null || scope == null) null else Lockdown(owner, scope, json.getJSONArray(SUSPENDED).apps())
    } catch (_: JSONException) {
        null
    }

private fun Set<UserPackage>.stored(): JSONArray = JSONArray(map { it.numbered() })

private fun JSONArray.apps(): Set<UserPackage> =
    (0 until length()).mapNotNullTo(mutableSetOf()) { parseApp(getString(it)) }

private fun UserPackage.numbered(): String = "${user.value}:$packageName"

private fun parseApp(stored: String): UserPackage? =
    stored.substringBefore(':', "").toIntOrNull()?.let { UserPackage(UserId(it), stored.substringAfter(':')) }
