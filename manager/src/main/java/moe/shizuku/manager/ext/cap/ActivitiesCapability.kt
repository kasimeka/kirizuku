package moe.shizuku.manager.ext.cap

import android.content.Context
import android.content.pm.PackageManager
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asArrayOrNull
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.toolbox.activities.Activities
import moe.shizuku.manager.toolbox.activities.ActivityFavorites
import moe.shizuku.manager.toolbox.activities.Extra
import moe.shizuku.manager.toolbox.activities.ExtraType
import moe.shizuku.manager.toolbox.activities.Flags
import moe.shizuku.manager.toolbox.activities.IntentSpec
import moe.shizuku.manager.ui.component.appLabel
import moe.shizuku.manager.users.UserApps
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.users.UserState
import moe.shizuku.manager.users.Users
import moe.shizuku.manager.users.userPackageOrOwn

/** Capability provider for `activities` discovery, favorites, intent parsing, and launching. */
class ActivitiesCapability(private val context: Context) : CapabilityProvider {
    override val capability: Capability = Capability.ACTIVITIES
    override val sliceName: String = "activities"

    override fun requiresRuntimeGrant(method: String): Boolean =
        method !in
            setOf(
                "list_apps",
                "list_activities",
                "saved_list",
                "saved_toggle",
                "saved_remove",
                "query_targets",
                "parse_uri",
                "list_flags",
            )

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val m = args.asMapOrNull().orEmpty()
        return when (method) {
            "list_apps" -> listApps()
            "list_activities" -> listActivities(m)
            "saved_list" -> savedList()
            "saved_toggle" -> {
                val pkg = m["package_name"].asStrOrNull().orEmpty()
                val name = m["name"].asStrOrNull().orEmpty()
                val title = m["title"].asStrOrNull().orEmpty()
                if (pkg.isNotBlank() && name.isNotBlank()) {
                    ActivityFavorites.toggle(
                        Activities.Activity(
                            packageName = pkg,
                            name = name,
                            label = title,
                            exported = true,
                            launcher = false,
                        )
                    )
                }
                savedList()
            }
            "saved_remove" -> {
                val pkg = m["package_name"].asStrOrNull().orEmpty()
                val name = m["name"].asStrOrNull().orEmpty()
                if (pkg.isNotBlank() && name.isNotBlank()) {
                    ActivityFavorites.remove(pkg, name)
                }
                savedList()
            }
            "list_flags" ->
                LuaValue.Array(
                    Flags.map { flag ->
                        LuaValue.map(
                            "value" to LuaValue.of(flag.value),
                            "label" to LuaValue.of(context.getString(flag.labelRes)),
                        )
                    }
                )
            "parse_uri" -> {
                val uri = m["uri"].asStrOrNull().orEmpty()
                val spec = IntentSpec.parseUri(uri) ?: return LuaValue.map("ok" to LuaValue.Bool(false))
                LuaValue.map(
                    "ok" to LuaValue.Bool(true),
                    "action" to LuaValue.of(spec.action),
                    "data" to LuaValue.of(spec.data),
                    "type" to LuaValue.of(spec.type),
                    "package_name" to LuaValue.of(spec.packageName),
                    "component" to LuaValue.of(spec.component),
                    "categories" to LuaValue.of(spec.categories),
                    "flags" to LuaValue.Array(spec.flags.map { LuaValue.of(it) }),
                    "extras" to
                        LuaValue.Array(
                            spec.extras.map { extra ->
                                LuaValue.map(
                                    "id" to LuaValue.of(extra.id),
                                    "key" to LuaValue.of(extra.key),
                                    "type" to LuaValue.of(extra.type.name.lowercase()),
                                    "value" to LuaValue.of(extra.value),
                                )
                            }
                        ),
                )
            }
            "query_targets" -> {
                val broadcast = m["broadcast"].asBoolOrNull() == true
                val intent = specFromMap(m).build()
                val targets = Activities.targets(context, intent, broadcast)
                LuaValue.Array(
                    targets.map { t ->
                        LuaValue.map(
                            "label" to LuaValue.of(t.label),
                            "package_name" to LuaValue.of(t.packageName),
                        )
                    }
                )
            }
            "launch_activity" -> {
                val pkg = m["package_name"].asStrOrNull().orEmpty()
                val name = m["name"].asStrOrNull().orEmpty()
                val userId = m["user_id"].asIntOrNull() ?: UserId.self().value
                val exported = m["exported"].asBoolOrNull() == true
                val launcher = m["launcher"].asBoolOrNull() == true
                val activity = Activities.Activity(pkg, name, m["label"].asStrOrNull().orEmpty(), exported, launcher)
                outcomeToLua(Activities.launch(context, activity, UserId(userId)))
            }
            "launch_saved" -> {
                val pkg = m["package_name"].asStrOrNull().orEmpty()
                val name = m["name"].asStrOrNull().orEmpty()
                val activity = Activities.one(context, pkg, name)
                if (activity == null) {
                    LuaValue.map("outcome" to LuaValue.of("gone"))
                } else {
                    outcomeToLua(Activities.launch(context, activity, UserId.self()))
                }
            }
            "launch_intent" -> outcomeToLua(Activities.launch(context, specFromMap(m).build()))
            "send_broadcast" -> outcomeToLua(Activities.broadcast(context, specFromMap(m).build()))
            else -> throw IllegalArgumentException("unknown activities method: $method")
        }
    }

    private fun listApps(): LuaValue {
        val pm = context.packageManager
        val self = UserId.self()
        val knownUsers = Users.known.value
        val apps =
            UserApps.installed(context, PackageManager.GET_ACTIVITIES)
                .filter { !it.activities.isNullOrEmpty() }
                .map { pi ->
                    val up = pi.userPackageOrOwn()
                    val own = up.user == self
                    val info = knownUsers[up.user]
                    val offeredCount =
                        pi.activities?.count { ai -> own || ai.exported } ?: 0
                    val userState =
                        when (info?.state) {
                            null,
                            UserState.RUNNING -> "running"
                            UserState.PAUSED -> "paused"
                            UserState.STOPPED -> "stopped"
                        }
                    LuaValue.map(
                        "package_name" to LuaValue.of(pi.packageName),
                        "user_id" to LuaValue.of(up.user.value),
                        "own_user" to LuaValue.Bool(own),
                        "user_name" to LuaValue.of(info?.name ?: up.user.value.toString()),
                        "user_state" to LuaValue.of(userState),
                        "label" to LuaValue.of(appLabel(pm, pi)),
                        "activity_count" to LuaValue.of(offeredCount),
                    )
                }
                .sortedBy { it.asMapOrNull()?.get("label").asStrOrNull().orEmpty().lowercase() }
        return LuaValue.Array(apps)
    }

    private fun listActivities(m: Map<String, LuaValue>): LuaValue {
        val pkg = m["package_name"].asStrOrNull() ?: return LuaValue.Array(emptyList())
        val userId = UserId(m["user_id"].asIntOrNull() ?: UserId.self().value)
        val offered = Activities.of(context, UserPackage(userId, pkg))
        return LuaValue.Array(
            offered.map { a ->
                LuaValue.map(
                    "package_name" to LuaValue.of(a.packageName),
                    "name" to LuaValue.of(a.name),
                    "label" to LuaValue.of(a.label.orEmpty()),
                    "title" to LuaValue.of(a.title),
                    "short_name" to LuaValue.of(a.shortName),
                    "exported" to LuaValue.Bool(a.exported),
                    "launcher" to LuaValue.Bool(a.launcher),
                    "key" to LuaValue.of("${a.packageName}/${a.name}"),
                )
            }
        )
    }

    private fun savedList(): LuaValue =
        LuaValue.Array(
            ActivityFavorites.all().map { saved ->
                LuaValue.map(
                    "package_name" to LuaValue.of(saved.packageName),
                    "name" to LuaValue.of(saved.name),
                    "title" to LuaValue.of(saved.title),
                    "key" to LuaValue.of(saved.key),
                )
            }
        )

    private fun specFromMap(m: Map<String, LuaValue>): IntentSpec {
        val extras =
            m["extras"].asArrayOrNull().orEmpty().mapIndexedNotNull { idx, item ->
                val em = item.asMapOrNull() ?: return@mapIndexedNotNull null
                val key = em["key"].asStrOrNull().orEmpty()
                val typeName = em["type"].asStrOrNull()?.uppercase() ?: "STRING"
                val type = ExtraType.entries.firstOrNull { it.name == typeName } ?: ExtraType.STRING
                Extra(key = key, type = type, value = em["value"].asStrOrNull().orEmpty(), id = em["id"].asIntOrNull() ?: idx + 1)
            }
        val flags = m["flags"].asArrayOrNull().orEmpty().mapNotNull { it.asIntOrNull() }.toSet()
        return IntentSpec(
            action = m["action"].asStrOrNull().orEmpty(),
            data = m["data"].asStrOrNull().orEmpty(),
            type = m["type"].asStrOrNull().orEmpty(),
            component = m["component"].asStrOrNull().orEmpty(),
            packageName = m["package_name"].asStrOrNull().orEmpty(),
            categories = m["categories"].asStrOrNull().orEmpty(),
            extras = extras,
            flags = flags,
        )
    }

    private fun outcomeToLua(outcome: Activities.Outcome): LuaValue =
        when (outcome) {
            Activities.Outcome.STARTED,
            Activities.Outcome.ELEVATED -> LuaValue.map("outcome" to LuaValue.of("opened"))
            Activities.Outcome.NO_SHELL -> LuaValue.map("outcome" to LuaValue.of("no_shell"))
            Activities.Outcome.REFUSED -> LuaValue.map("outcome" to LuaValue.of("refused"))
        }
}
