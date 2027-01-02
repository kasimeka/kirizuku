package moe.shizuku.manager.trial

import moe.shizuku.manager.accesslog.Access
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

private const val OWNER = "owner"
private const val USER = "user"
private const val PACKAGE = "package"
private const val STARTED = "started"
private const val SERVER = "server"
private const val INTERNET = "internet"
private const val ENDED = "ended"
private const val BEFORE = "before"
private const val OP = "op"
private const val OF = "of"
private const val MODE = "mode"
private const val TRIES = "tries"
private const val COUNT = "count"
private const val LAST = "last"
private const val UID = "uid"
private const val RULE = "rule"
private const val CHAIN = "chain"
private const val EARLIER = "earlier"
private const val UNTIL = "until"

internal fun Trial.stored(): String =
    JSONObject()
        .put(OWNER, owner.value)
        .put(USER, app.user.value)
        .put(PACKAGE, app.packageName)
        .put(STARTED, startedAtMs)
        .put(SERVER, serverRun)
        .putOpt(INTERNET, internet.stored())
        .putOpt(ENDED, endedAtMs)
        .put(BEFORE, JSONArray(before.map { JSONObject().put(OP, it.op).put(OF, it.of.name).put(MODE, it.mode) }))
        .put(
            TRIES,
            JSONObject().also { all ->
                tries.forEach { (access, tries) ->
                    all.put(access.wire, JSONObject().put(COUNT, tries.count).put(LAST, tries.lastAtMs))
                }
            },
        )
        .put(
            EARLIER,
            JSONArray(
                earlier.map { (app, times) ->
                    JSONObject()
                        .put(USER, app.user.value)
                        .put(PACKAGE, app.packageName)
                        .put(STARTED, times.first)
                        .put(UNTIL, times.last)
                }
            ),
        )
        .toString()

private fun Internet.stored(): JSONObject? =
    when (this) {
        Internet.LeftAlone -> null
        is Internet.Cut -> JSONObject().put(UID, uid).put(RULE, undoesRule).put(CHAIN, undoesChain)
    }

private fun JSONObject.internet() =
    Internet.Cut(uid = getInt(UID), undoesRule = getBoolean(RULE), undoesChain = getBoolean(CHAIN))

private fun JSONArray.objects(): List<JSONObject> = (0..<length()).map(::getJSONObject)

/** Null for what is no whole trial. */
internal fun parseTrial(stored: String): Trial? =
    try {
        val json = JSONObject(stored)
        val tries = json.getJSONObject(TRIES)
        ExtensionId.parse(json.getString(OWNER))?.let { owner ->
            Trial(
                owner = owner,
                app = UserPackage(UserId(json.getInt(USER)), json.getString(PACKAGE)),
                startedAtMs = json.getLong(STARTED),
                serverRun = json.getString(SERVER),
                internet = json.optJSONObject(INTERNET)?.internet() ?: Internet.LeftAlone,
                endedAtMs = if (json.has(ENDED)) json.getLong(ENDED) else null,
                before =
                    json.getJSONArray(BEFORE).objects().mapTo(mutableSetOf()) { was ->
                        OpWas(was.getString(OP), ModeOf.valueOf(was.getString(OF)), was.getString(MODE))
                    },
                tries =
                    Access.entries
                        .filter { tries.has(it.wire) }
                        .associateWith { access ->
                            tries.getJSONObject(access.wire).let { Tries(it.getInt(COUNT), it.getLong(LAST)) }
                        },
                earlier =
                    json.getJSONArray(EARLIER).objects().map {
                        val its = UserPackage(UserId(it.getInt(USER)), it.getString(PACKAGE))
                        Blocked(its, it.getLong(STARTED)..it.getLong(UNTIL))
                    },
            )
        }
    } catch (_: JSONException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
