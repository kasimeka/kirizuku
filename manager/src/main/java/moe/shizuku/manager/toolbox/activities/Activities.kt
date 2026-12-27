package moe.shizuku.manager.toolbox.activities

import android.Manifest
import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.core.content.edit
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.log.ActivitiesEvent
import moe.shizuku.manager.log.ActivitiesWhat
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.users.InstalledPackages
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.utils.Shell
import moe.shizuku.manager.utils.ShizukuShell
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.shellQuote
import org.lsposed.hiddenapibypass.HiddenApiBypass

/**
 * Every activity an app declares. Exported ones start normally; the rest are started by the system through the
 * assistant: `assistant` is pointed at the component, `voice_interaction_service` blanked, and `KEYCODE_ASSIST` pressed
 * (via the shell, or SearchManager's hidden entry points without Shizuku). The originals are saved to disk first, so
 * [restorePending] repairs a process that died mid-swap.
 */
object Activities {

    /** `KeyEvent.KEYCODE_ASSIST`. */
    private const val ASSIST_KEYCODE = 219

    private const val ASSIST_WINDOW_MS = 2000L

    private const val KEY_ASSISTANT = "assistant"
    private const val KEY_VOICE_INTERACTION = "voice_interaction_service"

    internal const val PREF_BACKUP = "activities_assistant_backup"

    /** Between the two saved values, and standing in for "there was nothing here". */
    private const val FIELD = "\u001F"
    private const val NOTHING = "\u0000"

    data class Activity(
        val packageName: String,
        val name: String,
        /** Null when it just uses the app's name. */
        val label: String?,
        val exported: Boolean,
        val launcher: Boolean,
    ) {
        val component: ComponentName
            get() = ComponentName(packageName, name)

        val key: String
            get() = packageName + "/" + name

        val shortName: String
            get() = name.substringAfterLast('.')

        val title: String
            get() = label ?: shortName
    }

    enum class Outcome {
        STARTED,
        ELEVATED,
        NO_SHELL,
        REFUSED,
    }

    /** [info] must have been read with `GET_ACTIVITIES`; this app's launcher lookup answers for its own user only. */
    private fun of(packageManager: PackageManager, info: PackageInfo, user: UserId): List<Activity> {
        val launcher =
            runCatching {
                    packageManager.getLaunchIntentForPackage(info.packageName)?.component?.className
                }
                .getOrNull()
                ?.takeIf { user.isSelf() }

        // An inherited app label says nothing inside the app's own list; the class name heads the row instead.
        val appLabel =
            runCatching {
                    info.applicationInfo?.let { packageManager.getApplicationLabel(it).toString() }
                }
                .getOrNull()

        return order(
            info.activities.orEmpty().map { declared ->
                activity(packageManager, declared, launcher, appLabel)
            }
        )
    }

    /** Launcher entry, then exported, then the rest. */
    internal fun order(activities: List<Activity>): List<Activity> =
        activities.sortedWith(
            compareByDescending<Activity> { it.launcher }
                .thenByDescending { it.exported }
                .thenBy { it.name.lowercase() }
        )

    /** Read as the shell where possible: packages this app cannot see have unreadable manifests too. */
    fun of(context: Context, app: UserPackage): List<Activity> {
        val info = InstalledPackages.one(context, app, PackageManager.GET_ACTIVITIES) ?: return emptyList()
        return ActivitiesInUser.offered(of(context.packageManager, info, app.user), app.user)
    }

    /** Null when the app no longer declares it. Saved activities are this user's. */
    fun one(context: Context, packageName: String, name: String): Activity? =
        of(context, UserPackage.own(packageName)).firstOrNull { it.name == name }

    private fun activity(
        packageManager: PackageManager,
        declared: ActivityInfo,
        launcher: String?,
        appLabel: String?,
    ): Activity =
        Activity(
            packageName = declared.packageName ?: "",
            name = declared.name ?: "",
            // A label repeating the class or app name is no label.
            label =
                runCatching { declared.loadLabel(packageManager).toString() }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() && it != declared.name && it != appLabel },
            exported = declared.exported,
            launcher = declared.name == launcher,
        )

    /** In [user]: this user's activities here, another user's through the shell. */
    fun launch(
        context: Context,
        activity: Activity,
        user: UserId = UserId.self(),
        shell: Shell = ShizukuShell,
    ): Outcome {
        if (!user.isSelf()) {
            val outcome = ActivitiesInUser.start(activity, user, shell)
            note(if (outcome == STARTED) STARTED_IN_USER else REFUSED_IN_USER, activity.key)
            return outcome
        }
        val intent = Intent().setComponent(activity.component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // A signature permission does not show in the export flag, so a refusal falls through to the elevated route.
        val started =
            (activity.exported || activity.launcher) && runCatching { context.startActivity(intent) }.isSuccess
        return if (started) {
            note(STARTED, activity.component.flattenToShortString())
            STARTED
        } else {
            launchElevated(activity.component, shell)
        }
    }

    private fun launchElevated(component: ComponentName, shell: Shell): Outcome =
        when {
            !holdsWriteSecureSettings() -> REFUSED
            elevate(component, shell) -> ELEVATED
            ShizukuStateMachine.isRunning() -> REFUSED
            else -> NO_SHELL
        }

    /** A refused start falls through to the assistant swap, as for an activity row. */
    fun launch(context: Context, intent: Intent, shell: Shell = ShizukuShell): Outcome {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        if (runCatching { context.startActivity(intent) }.isSuccess) {
            note(INTENT_STARTED, target(intent))
            return STARTED
        }

        return intent.component?.let { launchElevated(it, shell) } ?: REFUSED
    }

    /** The shell first: unexported receivers, the usual target, are unreachable from an app. */
    fun broadcast(context: Context, intent: Intent, shell: Shell = ShizukuShell): Outcome {
        if (ShizukuStateMachine.isRunning() && broadcastAsShell(intent, shell)) {
            note(BROADCAST_AS_SHELL, target(intent))
            return STARTED
        }

        return if (runCatching { context.sendBroadcast(intent) }.isSuccess) {
            note(BROADCAST_FROM_APP, target(intent))
            STARTED
        } else {
            REFUSED
        }
    }

    /** The action or the component; never the extras, which can carry anything. */
    private fun target(intent: Intent): String? = intent.action ?: intent.component?.flattenToShortString()

    private fun note(what: ActivitiesWhat, target: String? = null, error: Throwable? = null) =
        Log.event(ActivitiesEvent(what, target, error?.let(ErrorClass::of)))

    /** A marker follows: the command prints nothing, and empty output means the shell did not run. */
    private fun broadcastAsShell(intent: Intent, shell: Shell): Boolean {
        val arguments = intentArguments(intent).joinToString(" ") { it }
        return shell.output("am broadcast $arguments; echo broadcast") != null
    }

    private fun intentArguments(intent: Intent): List<String> = buildList {
        fun pair(flag: String, value: String) {
            add(flag)
            add(shellQuote(value))
        }

        fun triple(flag: String, key: String, value: String) {
            add(flag)
            add(shellQuote(key))
            add(shellQuote(value))
        }

        intent.action?.takeIf { it.isNotEmpty() }?.let { pair("-a", it) }
        intent.dataString?.let { pair("-d", it) }
        intent.type?.let { pair("-t", it) }
        intent.component?.let { pair("-n", it.flattenToString()) }
        intent.categories?.forEach { pair("-c", it) }
        if (intent.flags != 0) pair("-f", intent.flags.toString())

        intent.extras?.let { extras ->
            extras.keySet().forEach { key ->
                // Only the untyped getter tells the type.
                @Suppress("DEPRECATION") val value = extras.get(key)
                when (value) {
                    is String -> triple("--es", key, value)
                    is Boolean -> triple("--ez", key, value.toString())
                    is Int -> triple("--ei", key, value.toString())
                    is Long -> triple("--el", key, value.toString())
                    is Float -> triple("--ef", key, value.toString())
                    is Double -> triple("--ed", key, value.toString())
                }
            }
        }
    }

    data class Target(val label: String, val packageName: String)

    /** Empty means the intent will vanish, which a broadcast sender is otherwise never told. */
    fun targets(context: Context, intent: Intent, broadcast: Boolean): List<Target> =
        runCatching {
                val pm = context.packageManager
                val infos =
                    if (broadcast) {
                        pm.queryBroadcastReceivers(intent, 0).mapNotNull { it.activityInfo }
                    } else {
                        pm.queryIntentActivities(intent, 0).mapNotNull { it.activityInfo }
                    }

                infos
                    .map { info ->
                        Target(
                            label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(info.name),
                            packageName = info.packageName,
                        )
                    }
                    .distinctBy { it.packageName + "/" + it.label }
            }
            .getOrDefault(emptyList())

    private fun holdsWriteSecureSettings(): Boolean =
        runCatching {
                ShizukuApplication.application.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
                    PackageManager.PERMISSION_GRANTED
            }
            .getOrDefault(false)

    /** Save, swap, press, wait, restore (in a `finally`). */
    // The settings provider can throw anything across the binder; a launch button needs an answer either way.
    @Suppress("TooGenericExceptionCaught")
    private fun elevate(component: ComponentName, shell: Shell): Boolean {
        val resolver = ShizukuApplication.application.contentResolver
        val assistant = Settings.Secure.getString(resolver, KEY_ASSISTANT)
        val voice = Settings.Secure.getString(resolver, KEY_VOICE_INTERACTION)

        // Committed, not applied: it must be on disk before the setting changes.
        val written =
            ShizukuSettings.getPreferences().edit().putString(PREF_BACKUP, backupLine(assistant, voice)).commit()
        if (!written) {
            note(ASSISTANT_NOT_SAVED)
            return false
        }

        return try {
            Settings.Secure.putString(resolver, KEY_ASSISTANT, component.flattenToString())
            Settings.Secure.putString(resolver, KEY_VOICE_INTERACTION, "")

            // The shell first: the hidden in-process call can return having done nothing.
            val asked = pressAssistKey(shell) || askInProcess()
            if (asked) Thread.sleep(ASSIST_WINDOW_MS)

            note(
                if (asked) ELEVATED_ASKED else ELEVATED_NOT_ASKED,
                component.flattenToShortString(),
            )
            asked
        } catch (e: Exception) {
            note(ELEVATED_FAILED, component.flattenToShortString(), e)
            false
        } finally {
            restoreAssistant()
        }
    }

    /** SearchManager's hidden `launchAssist`/`startAssist`, as the Activity Launcher Shizuku plugin uses. */
    private fun askInProcess(): Boolean {
        val search =
            runCatching {
                    ShizukuApplication.application.getSystemService(Context.SEARCH_SERVICE) as? SearchManager
                }
                .getOrNull() ?: return false

        val launched =
            runCatching {
                    HiddenApiBypass.invoke(SearchManager::class.java, search, "launchAssist", Bundle())
                }
                .isSuccess
        if (launched) {
            note(ASSIST_IN_PROCESS)
            return true
        }

        val started =
            runCatching {
                    HiddenApiBypass.invoke(SearchManager::class.java, search, "startAssist", Bundle())
                }
                .isSuccess
        if (started) note(ASSIST_STARTED_IN_PROCESS)
        return started
    }

    private fun pressAssistKey(shell: Shell): Boolean {
        if (!ShizukuStateMachine.isRunning()) return false
        // The marker tells a silent success from a shell that did not run.
        val pressed = shell.output("input keyevent $ASSIST_KEYCODE; echo pressed") != null
        if (pressed) note(ASSIST_THROUGH_SHELL)
        return pressed
    }

    internal fun backupLine(assistant: String?, voice: String?): String =
        (assistant ?: NOTHING) + FIELD + (voice ?: NOTHING)

    /** An unset value comes back null, not "": writing "" is a different setting. */
    internal fun parseBackup(line: String?): Pair<String?, String?>? {
        if (line == null) return null
        val parts = line.split(FIELD)
        if (parts.size != 2) return null
        fun value(part: String) = part.takeIf { it != NOTHING }
        return value(parts[0]) to value(parts[1])
    }

    private fun backup(): Pair<String?, String?>? =
        parseBackup(ShizukuSettings.getPreferences().getString(PREF_BACKUP, null))

    /** The backup is forgotten only once the assistant is really back. */
    private fun restoreAssistant() {
        val backup = backup() ?: return
        if (!holdsWriteSecureSettings()) return

        val resolver = ShizukuApplication.application.contentResolver
        val restored =
            runCatching {
                    Settings.Secure.putString(resolver, KEY_ASSISTANT, backup.first)
                    Settings.Secure.putString(resolver, KEY_VOICE_INTERACTION, backup.second)
                }
                .onFailure { note(ASSISTANT_RESTORE_FAILED, error = it) }
                .isSuccess

        if (restored) {
            ShizukuSettings.getPreferences().edit { remove(PREF_BACKUP) }
            note(ASSISTANT_RESTORED)
        }
    }

    /** Called at app start, for a launch whose process died mid-swap. */
    fun restorePending() {
        if (backup() == null) return
        note(LAUNCH_UNFINISHED)
        restoreAssistant()
    }
}
