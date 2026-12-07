package moe.shizuku.manager.manage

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
import moe.shizuku.manager.module.shellQuote
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.runShellCommand
import org.lsposed.hiddenapibypass.HiddenApiBypass

/**
 * Every activity an app declares. Exported ones start normally; the rest are started by the system through the
 * assistant: `assistant` is pointed at the component, `voice_interaction_service` blanked, and `KEYCODE_ASSIST` pressed
 * (via the shell, or SearchManager's hidden entry points without Shizuku). The originals are saved to disk first, so
 * [restorePending] repairs a process that died mid-swap.
 */
object Activities {

    private const val TAG = "Activities"

    /** `KeyEvent.KEYCODE_ASSIST`. */
    private const val ASSIST_KEYCODE = 219

    private const val ASSIST_WINDOW_MS = 2000L

    private const val KEY_ASSISTANT = "assistant"
    private const val KEY_VOICE_INTERACTION = "voice_interaction_service"

    private const val PREF_BACKUP = "activities_assistant_backup"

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

    /** [info] must have been read with `GET_ACTIVITIES`. */
    private fun of(packageManager: PackageManager, info: PackageInfo): List<Activity> {
        val launcher =
            runCatching {
                    packageManager.getLaunchIntentForPackage(info.packageName)?.component?.className
                }
                .getOrNull()

        // An inherited app label says nothing inside the app's own list; the class name heads the row instead.
        val appLabel =
            runCatching {
                    info.applicationInfo?.let { packageManager.getApplicationLabel(it)?.toString() }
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
    fun of(context: Context, packageName: String): List<Activity> {
        val packageManager = context.packageManager
        val info = InstalledPackages.one(context, packageName, PackageManager.GET_ACTIVITIES) ?: return emptyList()
        return of(packageManager, info)
    }

    /** Null when the app no longer declares it. */
    fun one(context: Context, packageName: String, name: String): Activity? =
        of(context, packageName).firstOrNull { it.name == name }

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
                runCatching { declared.loadLabel(packageManager)?.toString() }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() && it != declared.name && it != appLabel },
            exported = declared.exported,
            launcher = declared.name == launcher,
        )

    fun launch(context: Context, activity: Activity): Outcome {
        val intent = Intent().setComponent(activity.component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // A signature permission does not show in the export flag, so a refusal falls through to the elevated route.
        val started =
            (activity.exported || activity.launcher) && runCatching { context.startActivity(intent) }.isSuccess
        return if (started) {
            Diag.info(TAG, "started ${activity.component}")
            Outcome.STARTED
        } else {
            launchElevated(activity.component)
        }
    }

    private fun launchElevated(component: ComponentName): Outcome =
        when {
            !holdsWriteSecureSettings() -> Outcome.REFUSED
            elevate(component) -> Outcome.ELEVATED
            ShizukuStateMachine.isRunning() -> Outcome.REFUSED
            else -> Outcome.NO_SHELL
        }

    /** A refused start falls through to the assistant swap, as for an activity row. */
    fun launch(context: Context, intent: Intent): Outcome {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        if (runCatching { context.startActivity(intent) }.isSuccess) {
            Diag.info(TAG, "started an intent for ${intent.component ?: intent.action}")
            return Outcome.STARTED
        }

        return intent.component?.let(::launchElevated) ?: Outcome.REFUSED
    }

    /** The shell first: unexported receivers, the usual target, are unreachable from an app. */
    fun broadcast(context: Context, intent: Intent): Outcome {
        if (ShizukuStateMachine.isRunning() && broadcastAsShell(intent)) {
            Diag.info(TAG, "broadcast as the shell: ${intent.action ?: intent.component}")
            return Outcome.STARTED
        }

        return if (runCatching { context.sendBroadcast(intent) }.isSuccess) {
            Diag.info(TAG, "broadcast from the app: ${intent.action ?: intent.component}")
            Outcome.STARTED
        } else {
            Outcome.REFUSED
        }
    }

    /** A marker follows: the command prints nothing, and empty output means the shell did not run. */
    private fun broadcastAsShell(intent: Intent): Boolean {
        val arguments = intentArguments(intent).joinToString(" ") { it }
        // A broadcast that does not arrive leaves no other record of what was sent.
        Diag.info(TAG, "am broadcast $arguments")
        return runShellCommand("am broadcast $arguments; echo broadcast") != null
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
    private fun elevate(component: ComponentName): Boolean {
        val resolver = ShizukuApplication.application.contentResolver
        val assistant = Settings.Secure.getString(resolver, KEY_ASSISTANT)
        val voice = Settings.Secure.getString(resolver, KEY_VOICE_INTERACTION)

        // Committed, not applied: it must be on disk before the setting changes.
        val written =
            ShizukuSettings.getPreferences().edit().putString(PREF_BACKUP, backupLine(assistant, voice)).commit()
        if (!written) {
            Diag.warn(TAG, "the assistant could not be written down, so it will not be swapped")
            return false
        }

        return try {
            Settings.Secure.putString(resolver, KEY_ASSISTANT, component.flattenToString())
            Settings.Secure.putString(resolver, KEY_VOICE_INTERACTION, "")

            // The shell first: the hidden in-process call can return having done nothing.
            val asked = pressAssistKey() || askInProcess()
            if (asked) Thread.sleep(ASSIST_WINDOW_MS)

            Diag.info(
                TAG,
                if (asked) "asked the system to start $component" else "the assist request could not be made",
            )
            asked
        } catch (e: Exception) {
            Diag.warn(TAG, "the elevated launch failed", e)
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
            Diag.info(TAG, "asked the system for an assist in-process")
            return true
        }

        val started =
            runCatching {
                    HiddenApiBypass.invoke(SearchManager::class.java, search, "startAssist", Bundle())
                }
                .isSuccess
        if (started) Diag.info(TAG, "started an assist in-process")
        return started
    }

    private fun pressAssistKey(): Boolean {
        if (!ShizukuStateMachine.isRunning()) return false
        // The marker tells a silent success from a shell that did not run.
        val pressed = runShellCommand("input keyevent $ASSIST_KEYCODE; echo pressed") != null
        if (pressed) Diag.info(TAG, "asked the system for an assist through the shell")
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
                .onFailure { Diag.warn(TAG, "putting the assistant back failed", it) }
                .isSuccess

        if (restored) {
            ShizukuSettings.getPreferences().edit { remove(PREF_BACKUP) }
            Diag.info(TAG, "the assistant is back where it was")
        }
    }

    /** Called at app start, for a launch whose process died mid-swap. */
    fun restorePending() {
        if (backup() == null) return
        Diag.warn(TAG, "an activity launch did not finish: putting the assistant back")
        restoreAssistant()
    }
}
