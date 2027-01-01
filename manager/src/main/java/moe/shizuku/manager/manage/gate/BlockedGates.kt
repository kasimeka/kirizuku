package moe.shizuku.manager.manage.gate

import androidx.core.content.edit
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.manage.AppFirewall
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.users.getUserPackages
import moe.shizuku.manager.users.putUserPackages
import moe.shizuku.manager.users.withoutUsers

/** The key of the firewall's gate, which is the feature's name. */
const val FIREWALL_GATE = "FIREWALL"

/**
 * The gate on the two lists that are about an app op: firewall and autostart.
 *
 * The hiding lists have one because their rule lives in this app - a signal is hidden while the app says so, and the
 * list of apps it is hidden for is kept either way. These two have no such rule: what they act on is what the platform
 * reports, so switching them off used to be impossible without emptying the list.
 *
 * So the gate keeps the list itself. Turning it off writes down what was on the list and puts every app on it back,
 * leaving the list in place; turning it on puts the same apps back. Nothing is guessed at in between, and a round trip
 * through off and on returns exactly the apps that were there before, which is what makes it safe to offer.
 *
 * Stored beside the rest of the settings, under a key per list: these are two settings somebody changes on this screen,
 * not state the platform owns.
 */
object BlockedGates {

    private const val ENABLED_PREFIX = "labs_gate_"
    private const val KEPT_PREFIX = "labs_kept_"
    private const val OWED_PREFIX = "labs_owed_"

    /** Whether the list is being applied. On until somebody says otherwise. */
    fun isEnabled(key: String): Boolean = ShizukuSettings.getPreferences().getBoolean(ENABLED_PREFIX + key, true)

    /** Whether [isEnabled] of [key] is what is stored under [name]. */
    internal fun isStoredUnder(key: String, name: String): Boolean = name == ENABLED_PREFIX + key

    fun setEnabled(key: String, enabled: Boolean) {
        ShizukuSettings.getPreferences().edit { putBoolean(ENABLED_PREFIX + key, enabled) }
    }

    /** What was on the list when the gate was last turned off. */
    fun kept(key: String): Set<UserPackage> = ShizukuSettings.getPreferences().getUserPackages(KEPT_PREFIX + key)

    /**
     * What belongs on the list while the gate is on, though the platform does not block it: the apps it refused when
     * the gate was armed, and those let go by a disarming that others kept from ending.
     */
    private fun owed(key: String): Set<UserPackage> =
        ShizukuSettings.getPreferences().getUserPackages(OWED_PREFIX + key)

    /**
     * Puts [apps] on or off the list kept under [key]; false while the gate is on, when the platform is to be told
     * instead. Called off the main thread: it waits for a [set] under way.
     */
    @Synchronized
    fun keepWhileOff(key: String, apps: Collection<UserPackage>, block: Boolean): Boolean {
        if (isEnabled(key)) return false
        setKept(key, if (block) kept(key) + apps else kept(key) - apps.toSet())
        return true
    }

    /**
     * Has [write] block or unblock [app] on the platform, by the user's own choice, which counts from there on. No
     * [set] comes in between. Called off the main thread.
     */
    @Synchronized
    fun settle(key: String, app: UserPackage, block: Boolean, write: () -> Boolean): Boolean {
        val isWritten = write()
        if (isWritten) {
            val _ = keepWhileOff(key, listOf(app), block)
        }
        val owed = owed(key)
        if (isWritten && app in owed) setOwed(key, owed - app)
        return isWritten
    }

    /** The user's own choice for [app]: on the kept list while the gate is off, else on the platform. */
    @Synchronized
    fun choose(key: String, app: UserPackage, block: Boolean, write: () -> Boolean): Boolean =
        keepWhileOff(key, listOf(app), block) || settle(key, app, block, write)

    fun setKept(key: String, apps: Set<UserPackage>) {
        ShizukuSettings.getPreferences().edit { putUserPackages(KEPT_PREFIX + key, apps) }
    }

    private fun setOwed(key: String, apps: Set<UserPackage>) {
        ShizukuSettings.getPreferences().edit { putUserPackages(OWED_PREFIX + key, apps) }
    }

    /** The stored names of every list of apps here. */
    private fun storedLists(): List<String> =
        ShizukuSettings.getPreferences().all.keys.filter { it.startsWith(KEPT_PREFIX) || it.startsWith(OWED_PREFIX) }

    /** What every gate kept, together. */
    fun allKept(): Set<UserPackage> =
        storedLists().flatMapTo(mutableSetOf()) { ShizukuSettings.getPreferences().getUserPackages(it) }

    /** Drops the copies of [gone] users from what every gate kept. */
    @Synchronized
    fun forgetUsers(gone: Set<UserId>) {
        storedLists().forEach { name ->
            val apps = ShizukuSettings.getPreferences().getUserPackages(name)
            val left = apps.withoutUsers(gone)
            if (left != apps) ShizukuSettings.getPreferences().edit { putUserPackages(name, left) }
        }
    }

    /** On while any app of [kept] is blocked again; an empty list has nothing to fail at. */
    fun onAfterArming(kept: Set<UserPackage>, failed: List<UserPackage>): Boolean =
        kept.isEmpty() || failed.size < kept.size

    /**
     * Arms or disarms the gate under [key], answering whether it ended up as asked. [blocked] reads what the platform
     * blocks now, null when it cannot be read, and [write] blocks or unblocks one app. Off only reads as off once every
     * app was actually let go (issue #101): one that stays blocked leaves the gate on. An app that [isGone] tells is
     * uninstalled is no longer looked after.
     *
     * Called off the main thread: every app is one platform call.
     */
    @Synchronized
    fun set(
        key: String,
        on: Boolean,
        blocked: () -> Set<UserPackage>?,
        isGone: (UserPackage) -> Boolean = AppFirewall::isUninstalled,
        write: (UserPackage, Boolean) -> Boolean,
    ): Boolean {
        if (on) {
            // While on, the platform's own list counts, and the kept one is of an earlier time.
            val wasOn = isEnabled(key)
            val kept = if (wasOn) owed(key) else kept(key)
            val failed = kept.filterNot { app -> write(app, true) || isGone(app) }
            // One that is on has apps blocked that are not looked at here.
            val isOn = wasOn || onAfterArming(kept, failed)
            if (isOn) setOwed(key, failed.toSet())
            setEnabled(key, isOn)
            return failed.isEmpty()
        }
        // Nothing is blocked any more, which is not what the list was.
        if (!isEnabled(key)) return true
        val current = blocked() ?: return false
        val list = owed(key) + current
        // Before the first one is let go, so that none is forgotten if this ends half-way.
        setOwed(key, list)
        val stayed = current.filterNot { app -> write(app, false) }
        if (stayed.isEmpty()) {
            setKept(key, list)
            setOwed(key, emptySet())
        } else {
            setOwed(key, list - stayed.toSet())
        }
        setEnabled(key, stayed.isNotEmpty())
        return stayed.isEmpty()
    }
}
