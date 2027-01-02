package moe.shizuku.manager.lockdown

import moe.shizuku.manager.ext.foreground.FrontApp
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.users.UserPackage

/** What stays usable while the phone is in somebody else's hands. */
internal sealed interface LockdownScope {
    /** Everything but these. */
    data class AllBut(val apps: Set<UserPackage>) : LockdownScope

    /** Nothing but this one, which was in front. */
    data class Only(val app: UserPackage) : LockdownScope
}

/** [suspended] are the apps that this lockdown suspended, and that its end brings back: no other was usable before. */
internal data class Lockdown(
    val owner: ExtensionId,
    val scope: LockdownScope,
    val suspended: Set<UserPackage>,
)

/** What is on the phone as a lockdown starts. */
internal data class PhoneApps(
    val launchable: Set<UserPackage>,
    /** Suspended by something else, which has to lift that itself. */
    val suspended: Set<UserPackage>,
    /** Packages without which the phone, its calls or kirizuku would not work. */
    val needed: Set<String>,
    /** This app under the phone's other users, where no lockdown is known of and every app could be unlocked. */
    val otherCopies: Set<UserPackage>,
)

/**
 * Where an app store is open, what is locked can be installed anew, so [stores] are locked with what the user chose.
 */
internal fun LockdownScope.appsToSuspend(phone: PhoneApps, stores: Set<String>): Set<UserPackage> {
    val wanted =
        when (this) {
            is LockdownScope.AllBut -> apps + phone.launchable.filter { it.packageName in stores }
            is LockdownScope.Only -> phone.launchable - app
        }
    return (wanted.filter { it in phone.launchable && it.packageName !in phone.needed } + phone.otherCopies).filterTo(
        mutableSetOf()
    ) {
        it !in phone.suspended
    }
}

/** What was chosen and stays open all the same, as the phone needs it. */
internal fun LockdownScope.keptOpen(phone: PhoneApps): Set<UserPackage> =
    when (this) {
        is LockdownScope.AllBut ->
            apps.filterTo(mutableSetOf()) { it in phone.launchable && it.packageName in phone.needed }
        is LockdownScope.Only -> emptySet()
    }

/** Whether [app] may be the only one that stays usable: with Android's settings, the lockdown could be undone. */
internal fun PhoneApps.canBeLeftWith(app: UserPackage, others: Unsuspendable): Boolean =
    app in launchable && app.packageName !in needed && app.packageName !in others.guarded

internal enum class Reaction {
    LEAVE,
    GO_HOME,
    BRING_BACK,
}

/** Packages that Android will not suspend, by what a lockdown does about them. */
internal data class Unsuspendable(
    /** Android's settings and its installer, which could undo the lockdown. */
    val guarded: Set<String>,
    /** Calls, permission questions and the system's own windows. */
    val harmless: Set<String>,
)

/** What to do about [front]. Nothing is in front on the lock screen, which is left alone. */
internal fun LockdownScope.reactionTo(front: FrontApp?, others: Unsuspendable): Reaction {
    val app = front?.app ?: return Reaction.LEAVE
    return when (this) {
        is LockdownScope.AllBut -> if (app.packageName in others.guarded) Reaction.GO_HOME else Reaction.LEAVE
        is LockdownScope.Only ->
            if (app == this.app || app.packageName in others.harmless) Reaction.LEAVE else Reaction.BRING_BACK
    }
}
