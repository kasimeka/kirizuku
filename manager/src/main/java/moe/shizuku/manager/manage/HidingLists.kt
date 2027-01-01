package moe.shizuku.manager.manage

import androidx.core.content.edit
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.users.getUserPackages
import moe.shizuku.manager.users.putUserPackages
import moe.shizuku.manager.users.withoutUsers

/**
 * The hiding lists as settings: which apps each signal is hidden for, and whether hiding is suspended. A signal is
 * hidden for exactly the apps on its list; an empty list hides nothing. [Hiding] is what applies them.
 */
object HidingLists {

    private const val PREF_PREFIX_APPS = "hiding_apps_"

    private const val PREF_PAUSED = "hiding_paused"

    /**
     * Each signal once had its own switch; a list kept behind one switched off is emptied, so nothing starts hiding.
     */
    private const val PREF_SWITCHED_OFF = "hiding_disabled_signals"

    init {
        val prefs = ShizukuSettings.getPreferences()
        if (prefs.contains(PREF_SWITCHED_OFF)) {
            val off = prefs.getStringSet(PREF_SWITCHED_OFF, emptySet()).orEmpty()
            prefs.edit {
                Signal.entries.filter { it.name in off }.forEach { remove(appsPref(it)) }
                remove(PREF_SWITCHED_OFF)
            }
        }
    }

    /** Whether [isActive] depends on what is stored under [key]. */
    internal fun isStoredUnder(key: String): Boolean = key == PREF_PAUSED || Signal.entries.any { key == appsPref(it) }

    private fun appsPref(signal: Signal) = "$PREF_PREFIX_APPS${signal.name}"

    /** The copies this signal is hidden for; a bare package is the running user's copy. */
    fun appsFor(signal: Signal): Set<UserPackage> = ShizukuSettings.getPreferences().getUserPackages(appsPref(signal))

    /** Whether any list has an app on it, which is when there is something for the watch to do at all. */
    fun hasWorkToDo(): Boolean = Signal.entries.any { appsFor(it).isNotEmpty() }

    /**
     * Whether hiding is doing anything: a list names an app, and nobody has suspended it.
     *
     * Asked of the rule rather than of the process: the watch also runs for force dark, which hides nothing. The home
     * screen's notice is about this question and not that one.
     */
    fun isActive(): Boolean = hasWorkToDo() && !isPaused()

    /**
     * Whether hiding is suspended.
     *
     * This is what the notification's Restore leaves behind, and it exists because the list is a rule about an app and
     * not about this moment: a user who asks for their settings back while the app is still open means now, and a watch
     * that put them back within the second would be obeying the rule and ignoring the person.
     */
    fun isPaused(): Boolean = ShizukuSettings.getPreferences().getBoolean(PREF_PAUSED, false)

    fun setPaused(paused: Boolean) {
        ShizukuSettings.getPreferences().edit { putBoolean(PREF_PAUSED, paused) }
    }

    /**
     * Puts one app on or off a signal's list.
     *
     * Membership is a rule, so it is written down whether or not the setting is hidden at this moment: whether it
     * should be hidden is a question only the foreground can answer.
     */
    @Synchronized
    fun setOnList(signal: Signal, app: UserPackage, listed: Boolean): Boolean {
        val apps = if (listed) appsFor(signal) + app else appsFor(signal) - app
        ShizukuSettings.getPreferences().edit { putUserPackages(appsPref(signal), apps) }
        // An override outlives no list: a later listing starts from the default again. It is the package's, so it
        // goes only with the last copy listed.
        if (packagesOnLists().none { it == app.packageName }) HidingGraceSettings.setOverride(app.packageName, null)
        // Changing a list is asking for the rule to run, so it also ends a suspension.
        setPaused(false)
        return appsFor(signal).contains(app) == listed
    }

    /** Drops the copies of [gone] users from every list; [UserRecords] decides who is gone. */
    @Synchronized
    fun forgetUsers(gone: Set<UserId>) {
        Signal.entries.forEach { signal ->
            val apps = appsFor(signal)
            val kept = apps.withoutUsers(gone)
            if (kept != apps) ShizukuSettings.getPreferences().edit { putUserPackages(appsPref(signal), kept) }
        }
    }

    /** Copies on any list, whether or not that list can apply now. */
    fun appsOnLists(): Set<UserPackage> = Signal.entries.flatMapTo(mutableSetOf()) { appsFor(it) }

    /** The packages a grace can be set for: one per package, whichever users' copies are listed. */
    fun packagesOnLists(): Set<String> = appsOnLists().mapTo(sortedSetOf()) { it.packageName }
}

/** The grace settings, kept with the lists (so they travel with them in a settings export). */
object HidingGraceSettings {

    private const val PREF_DEFAULT = "hiding_grace_default"

    private const val PREF_APPS = "hiding_grace_apps"

    private const val PREF_NOTIFICATION = "hiding_hold_notification"

    fun default(): Grace = Grace.parse(ShizukuSettings.getPreferences().getString(PREF_DEFAULT, null)) ?: Grace.DEFAULT

    fun setDefault(grace: Grace) {
        ShizukuSettings.getPreferences().edit { putString(PREF_DEFAULT, Grace.render(grace)) }
    }

    fun overrides(): Map<String, Grace> =
        Grace.parseOverrides(ShizukuSettings.getPreferences().getStringSet(PREF_APPS, emptySet()).orEmpty())

    /** Null goes back to the default. */
    fun setOverride(packageName: String, grace: Grace?) {
        val others = overrides() - packageName
        val next = if (grace == null) others else others + (packageName to grace)
        ShizukuSettings.getPreferences().edit { putStringSet(PREF_APPS, Grace.renderOverrides(next)) }
    }

    fun isNotificationOn(): Boolean = ShizukuSettings.getPreferences().getBoolean(PREF_NOTIFICATION, true)

    fun setNotification(on: Boolean) {
        ShizukuSettings.getPreferences().edit { putBoolean(PREF_NOTIFICATION, on) }
    }
}
