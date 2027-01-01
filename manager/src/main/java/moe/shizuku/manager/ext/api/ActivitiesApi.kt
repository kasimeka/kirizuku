package moe.shizuku.manager.ext.api

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.toolbox.activities.Activities
import moe.shizuku.manager.toolbox.activities.ActivityFavorites
import moe.shizuku.manager.toolbox.activities.Extra
import moe.shizuku.manager.toolbox.activities.ExtraType
import moe.shizuku.manager.toolbox.activities.Flags
import moe.shizuku.manager.toolbox.activities.IntentOperation
import moe.shizuku.manager.toolbox.activities.IntentSpec
import moe.shizuku.manager.ui.component.appLabel
import moe.shizuku.manager.users.UserApps
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.users.UserState
import moe.shizuku.manager.users.Users
import moe.shizuku.manager.users.ui.userName
import moe.shizuku.manager.users.userPackageOrOwn

private const val EXTRAS_MAX = 64
private const val FLAGS_MAX = 32
private const val TARGETS_MAX = 256

internal fun activitiesApi(app: Context): ApiNamespace =
    apiNamespace("activities") {
        on("apps") { paged("activities.apps", LIST_ROWS_MAX, { listApps(app) }) { it.lua() } }
        on("list") {
            val of = args.app()
            paged("activities.list $of", LIST_ROWS_MAX, { Activities.of(app, of) }) { activity ->
                record(
                    "package_name" to activity.packageName.lua(),
                    "name" to activity.name.lua(),
                    "label" to activity.label?.lua(),
                    "title" to activity.title.lua(),
                    "short_name" to activity.shortName.lua(),
                    "exported" to activity.exported.lua(),
                    "launcher" to activity.launcher.lua(),
                )
            }
        }
        on("favorites") {
            ActivityFavorites.all().pageOf(args.page(LIST_ROWS_MAX)) { favorite ->
                record(
                    "package_name" to favorite.packageName.lua(),
                    "name" to favorite.name.lua(),
                    "title" to favorite.title.lua(),
                )
            }
        }
        on("toggle_favorite") {
            val packageName = args.packageName("package_name").value
            val name = args.text("name")
            val activity =
                Activities.Activity(packageName, name, args.textOrNull("title"), exported = true, launcher = false)
            ActivityFavorites.toggle(activity).any { it.packageName == packageName && it.name == name }.lua()
        }
        on("remove_favorite") {
            val _ = ActivityFavorites.remove(args.packageName("package_name").value, args.text("name"))
            LuaValue.Nil
        }
        on("flags") {
            Flags.lua { flag -> record("value" to flag.value.lua(), "label" to app.getString(flag.labelRes).lua()) }
        }
        on("parse_uri") {
            IntentSpec.parseUri(args.text("uri"))?.lua() ?: refuse(ApiErrorCode.INVALID, "'uri' is no intent")
        }
        on("targets") {
            val kind = args.choice("kind", IntentOperation.entries) { it.name.lowercase() }
            Activities.targets(app, args.intent(app), broadcast = kind == IntentOperation.BROADCAST)
                .take(TARGETS_MAX)
                .lua { target -> record("label" to target.label.lua(), "package_name" to target.packageName.lua()) }
        }
        on("launch") {
            val owner = args.app()
            val name = args.text("name")
            // Read again here: whether an activity may be started plainly is not for the extension to say.
            val activity =
                Activities.of(app, owner).firstOrNull { it.name == name }
                    ?: Activities.one(app, owner.packageName, name)
                    ?: refuse(ApiErrorCode.NOT_FOUND, "${owner.packageName} has no activity $name")
            started(Activities.launch(app, activity, owner.user))
        }
        on("start") { started(Activities.launch(app, args.intent(app))) }
        on("broadcast") { started(Activities.broadcast(app, args.intent(app))) }
    }

private class AppRow(val app: UserPackage, val label: String, val fields: LuaValue) {
    fun lua(): LuaValue = fields
}

private fun listApps(context: Context): List<AppRow> {
    val self = UserId.self()
    val installed = UserApps.installed(context, PackageManager.GET_ACTIVITIES).filter { !it.activities.isNullOrEmpty() }
    // Reading the apps is what reads the users.
    val users = Users.known.value
    return installed
        .map { info ->
            val app = info.userPackageOrOwn()
            val own = app.user == self
            val user = users[app.user]
            val label = appLabel(context.packageManager, info)
            AppRow(
                app,
                label,
                app.lua(
                    "own_user" to own.lua(),
                    "user_name" to userName(context.resources, app.user, user?.name).lua(),
                    "user_state" to
                        when (user?.state) {
                            null,
                            UserState.RUNNING -> "running"
                            UserState.PAUSED -> "paused"
                            UserState.STOPPED -> "stopped"
                        }.lua(),
                    "label" to label.lua(),
                    "activity_count" to info.activities.orEmpty().count { own || it.exported }.lua(),
                ),
            )
        }
        .sortedWith(compareBy({ it.label.lowercase() }, { it.app.packageName }, { it.app.user.value }))
}

private fun started(outcome: Activities.Outcome): LuaValue =
    when (outcome) {
        Activities.Outcome.STARTED,
        Activities.Outcome.ELEVATED -> LuaValue.Nil
        Activities.Outcome.NO_SHELL -> refuse(ApiErrorCode.UNAVAILABLE, "Shizuku is not running")
        Activities.Outcome.REFUSED -> refuse(ApiErrorCode.FAILED, "Android refused it")
    }

private fun IntentSpec.lua(): LuaValue =
    record(
        "action" to action.present(),
        "data" to data.present(),
        "type" to type.present(),
        "package_name" to packageName.present(),
        "component" to component.present(),
        "categories" to categories.present(),
        "flags" to flags.lua { it.lua() },
        "extras" to
            extras.lua { extra ->
                record(
                    "key" to extra.key.lua(),
                    "type" to extra.type.name.lowercase().lua(),
                    "value" to extra.value.lua(),
                )
            },
    )

private fun String.present(): LuaValue? = takeIf { it.isNotEmpty() }?.lua()

private fun ApiArgs.intent(context: Context): Intent {
    val fields = record("intent")
    val spec =
        IntentSpec(
            action = fields.textOrNull("action").orEmpty(),
            data = fields.textOrNull("data").orEmpty(),
            type = fields.textOrNull("type").orEmpty(),
            packageName = fields.textOrNull("package_name").orEmpty(),
            component = fields.textOrNull("component").orEmpty(),
            categories = fields.textOrNull("categories").orEmpty(),
            flags = fields.ints("flags", FLAGS_MAX).toSet(),
            extras =
                fields.records("extras", EXTRAS_MAX).mapIndexed { index, extra ->
                    Extra(
                        key = extra.text("key"),
                        type = extra.choice("type", ExtraType.entries) { it.name.lowercase() },
                        value = extra.text("value"),
                        id = index,
                    )
                },
        )
    if (listOf(spec.action, spec.data, spec.component, spec.packageName).all { it.isEmpty() }) {
        refuse(ApiErrorCode.INVALID, "'intent' names no action, data, component or package")
    }
    val intent = spec.build()
    // With a read grant such a uri would hand any file this app can open to the app that is started.
    val authority = intent.data?.authority.orEmpty().substringAfterLast('@')
    if (authority == context.packageName || authority.startsWith("${context.packageName}.")) {
        refuse(ApiErrorCode.DENIED, "an intent cannot carry this app's own files")
    }
    return intent
}
