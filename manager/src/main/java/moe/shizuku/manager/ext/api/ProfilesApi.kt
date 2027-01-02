package moe.shizuku.manager.ext.api

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.store.isAllowedForGood
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.profiles.AskedConnection
import moe.shizuku.manager.profiles.AskedCrossing
import moe.shizuku.manager.profiles.ConnectableApp
import moe.shizuku.manager.profiles.ConnectedApps
import moe.shizuku.manager.profiles.Crossing
import moe.shizuku.manager.profiles.CrossingRule
import moe.shizuku.manager.profiles.Disconnected
import moe.shizuku.manager.profiles.NumberedUser
import moe.shizuku.manager.profiles.PERSONAL
import moe.shizuku.manager.profiles.ProfileAnswer
import moe.shizuku.manager.profiles.ProfileCrossings
import moe.shizuku.manager.profiles.ProfileReach
import moe.shizuku.manager.profiles.SideCopy
import moe.shizuku.manager.profiles.WorkProfile
import moe.shizuku.manager.profiles.WorkProfiles
import moe.shizuku.manager.profiles.serialOf
import moe.shizuku.manager.users.UserId

private const val PROFILE_NAME_LENGTH_MAX = 50

private val CAN_PAUSE = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

private fun requireProfiles() {
    requireMainUser()
    requireShizuku()
}

private fun requireMainUser() {
    if (UserId.self() != PERSONAL) {
        refuse(ApiErrorCode.UNSUPPORTED, "only the phone's main user can manage work profiles")
    }
}

private fun WorkProfiles.listed(): List<WorkProfile> = all().orRefuse()

private fun ApiCall.profile(profiles: WorkProfiles): WorkProfile {
    val id = UserId(args.int("user_id", 0..Int.MAX_VALUE))
    return profiles.listed().firstOrNull { it.user.id == id }
        ?: refuse(ApiErrorCode.NOT_FOUND, "user ${id.value} is no work profile")
}

private fun <T> ProfileAnswer<T>.orRefuse(): T =
    when (this) {
        is ProfileAnswer.Done -> value
        is ProfileAnswer.Refused -> refuse(ApiErrorCode.FAILED, why)
    }

private fun ProfileAnswer<Unit>.lua(): LuaValue {
    orRefuse()
    return LuaValue.Nil
}

internal fun profilesApi(app: Context): ApiNamespace =
    apiNamespace("profiles") {
        val profiles = WorkProfiles()
        onChecked("list", { requireProfiles() }) {
            profiles.listed().lua {
                record(
                    "user_id" to it.user.id.value.lua(),
                    "name" to it.user.name?.lua(),
                    "paused" to it.isPaused.lua(),
                    "can_pause" to CAN_PAUSE.lua(),
                    "owner" to it.policy.owner?.lua(),
                    "blocks_debugging" to it.policy.blocksDebugging.lua(),
                )
            }
        }
        on("open_settings") {
            try {
                app.startActivity(Intent(Settings.ACTION_SYNC_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: ActivityNotFoundException) {
                refuse(ApiErrorCode.UNSUPPORTED, "this phone has no such page")
            }
            LuaValue.Nil
        }
        changes(app, profiles)
        crossing(app, profiles)
        reach(app, profiles)
    }

private fun ApiNamespaceBuilder.changes(app: Context, profiles: WorkProfiles) {
    onChecked("create", { requireProfiles() }) {
        val name = args.text("name", PROFILE_NAME_LENGTH_MAX).trim()
        if (name.isEmpty() || name.startsWith('-')) refuse(ApiErrorCode.INVALID, "'name' must be a name")
        record("user_id" to profiles.create(name).orRefuse().value.lua())
    }
    onChecked("set_paused", { requireProfiles() }) {
        val isPaused = args.flag("paused")
        if (!CAN_PAUSE) refuse(ApiErrorCode.UNSUPPORTED, "Android 11 lets only the launcher pause a work profile")
        profiles.setPaused(profile(profiles).user.id, isPaused).orRefuse().lua()
    }
    onChecked("add_app", { requireProfiles() }) {
        val packageName = args.packageName("package_name")
        profiles.addApp(openProfile(profiles), packageName).lua()
    }
    onChecked("remove_app", { requireProfiles() }) {
        val packageName = args.packageName("package_name")
        val user = openProfile(profiles)
        val removed = profiles.removeApp(user, packageName).lua()
        ConnectedApps.unsetApp(user, packageName.value)
        removed
    }
    onChecked("delete", { requireProfiles() }) {
        val profile = profile(profiles)
        profile.policy.keepsIt?.let { refuse(ApiErrorCode.DENIED, it) }
        val deleted = profiles.delete(profile.user.id).lua()
        ProfileCrossings.refresh(app)
        ConnectedApps.unsetDeleted(profile.user.id)
        deleted
    }
}

/** One whose owner lets ADB in. */
private fun ApiCall.openProfile(profiles: WorkProfiles): UserId {
    val profile = profile(profiles)
    profile.policy.keepsAdbOut?.let { refuse(ApiErrorCode.DENIED, it) }
    return profile.user.id
}

private fun ApiNamespaceBuilder.crossing(app: Context, profiles: WorkProfiles) {
    on("crossings") {
        ProfileCrossings.allowedBy(context.extensionId).lua {
            record("user_id" to it.profile.value.lua(), "kind" to it.kind.wire.lua())
        }
    }
    onChecked("set_crossing", { if (args.flag("allowed")) requireProfiles() else requireMainUser() }) {
        val kind = args.choice("kind", Crossing.entries) { it.wire }
        val isAllowed = args.flag("allowed")
        val rule = CrossingRule(UserId(args.int("user_id", 0..Int.MAX_VALUE)), kind)
        if (rule.kind.startsInProfile && isShizukuRunning()) {
            // Neither can a rule of its side be taken back then, and it would go on behind a switch that is off.
            val known = (profiles.all() as? ProfileAnswer.Done)?.value.orEmpty()
            val policy = known.firstOrNull { it.user.id == rule.profile }?.policy
            policy?.keepsAdbOut?.let { refuse(ApiErrorCode.DENIED, it) }
        }
        if (isAllowed) {
            val _ = profile(profiles)
            requireForGood(app)
        }
        val isDone = blocking { ProfileCrossings.set(app, AskedCrossing(context.extensionId, rule), isAllowed) }
        // What is to end without a server ends when the next one starts.
        changed(isDone || (!isAllowed && !isShizukuRunning()), "Android did not take the rule")
    }
}

private fun ApiCall.requireForGood(app: Context) {
    if (!isAllowedForGood(app, context.extensionId, Capability.PROFILES_CROSSING)) {
        refuse(ApiErrorCode.DENIED, "this needs the permanent permission: allow it under the extension's permissions")
    }
}

private fun ApiNamespaceBuilder.reach(app: Context, profiles: WorkProfiles) {
    onChecked("reach", { requireProfiles() }) {
        val profile = profile(profiles)
        profile.policy.keepsAdbOut?.let { refuse(ApiErrorCode.DENIED, it) }
        val reach = ProfileReach(profile.user.id)
        record(
            "apps" to
                connectable(app, profile).lua {
                    record("package_name" to it.packageName.lua(), "connected" to it.isConnected.lua())
                },
            "shared_accounts" to
                reach.sharedAccounts()?.lua { record("name" to it.name.lua(), "type" to it.type.lua()) },
            "directory_search" to reach.hasDirectorySearch()?.lua(),
        )
    }
    onChecked("set_connected", { if (args.flag("connected")) requireProfiles() else requireMainUser() }) {
        val packageName = args.packageName("package_name").value
        val user = UserId(args.int("user_id", 0..Int.MAX_VALUE))
        if (user == PERSONAL) refuse(ApiErrorCode.INVALID, "'user_id' must be a work profile")
        if (isShizukuRunning()) {
            val _ = profile(profiles)
        }
        val serial = serialOf(user) ?: refuse(ApiErrorCode.NOT_FOUND, "user ${user.value} is gone")
        val asked = AskedConnection(context.extensionId, SideCopy(NumberedUser(user, serial), packageName))
        if (args.flag("connected")) {
            val profile = profile(profiles)
            profile.policy.keepsAdbOut?.let { refuse(ApiErrorCode.DENIED, it) }
            requireForGood(app)
            if (connectable(app, profile).none { it.packageName == packageName }) {
                refuse(ApiErrorCode.NOT_FOUND, "$packageName cannot be connected")
            }
            changed(blocking { ConnectedApps.connect(app, asked) }, "Android did not take it")
        } else {
            val state = blocking { ConnectedApps.disconnect(asked) }
            if (state == Disconnected.WANTED_BY_ANOTHER) {
                refuse(ApiErrorCode.FAILED, "another extension keeps $packageName connected")
            }
            changed(state == Disconnected.ENDED || !isShizukuRunning(), "Android did not take it back yet")
        }
    }
    onChecked("set_directory_search", { requireProfiles() }) {
        val isAllowed = args.flag("allowed")
        changed(ProfileReach(openProfile(profiles)).setDirectorySearch(isAllowed), "Android did not take it")
    }
}

private fun connectable(app: Context, profile: WorkProfile): List<ConnectableApp> =
    ProfileReach(profile.user.id).apps(app, profile.policy.owner)
        ?: refuse(ApiErrorCode.FAILED, "the connected apps could not be read")
