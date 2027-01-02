package moe.shizuku.manager.profiles

import android.content.Context
import android.os.UserManager
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ShizukuSettings.Keys
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.store.mayKeep
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.Users
import moe.shizuku.manager.utils.Shell
import moe.shizuku.manager.utils.ShizukuShell
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.guardedScope
import rikka.shizuku.server.UserKind

/**
 * Keeps the phone's rules at what extensions want of them. The rules are Android's and outlive the server and a
 * restart, so what could not be taken back meanwhile is taken back at the next start.
 */
object ProfileCrossings {
    /** One change at a time, as each reads what the last one wrote. */
    private val turn = Dispatchers.IO.limitedParallelism(1)
    private val scope = guardedScope()

    fun allowedBy(id: ExtensionId): List<CrossingRule> = read().asked.filter { it.extension == id }.map { it.rule }

    /** False when the phone did not take it. */
    suspend fun set(context: Context, one: AskedCrossing, isAllowed: Boolean, shell: Shell = ShizukuShell): Boolean =
        withContext(turn) {
            // The extension may have been turned off while this waited for its turn.
            if (isAllowed && !mayKeep(context, one.extension, Capability.PROFILES_CROSSING)) return@withContext false
            val stored = read()
            val before = stored.without(Users.deletedAmong(stored.profiles, shell))
            // Should this app end before Android answers, the next start has to look at those users again.
            write(before.copy(unsure = before.unsure + before.with(one, isAllowed).due().keys))
            val changed = before.changed(one, isAllowed, giving(shell))
            // What a running server could not take back still works, so it goes on being listed.
            val isKept = !isAllowed && !changed.has(one, isAllowed) && ShizukuStateMachine.isRunning()
            val after = if (isKept) changed.copy(asked = before.asked) else changed
            write(after)
            after.has(one, isAllowed)
        }

    /** Ends what extensions asked for that are off, gone, or no longer allowed it. */
    fun refresh(context: Context) {
        if (!context.isUserUnlockedCompat()) return
        change { crossings -> crossings.only { mayKeep(context, it.extension, Capability.PROFILES_CROSSING) } }
    }

    fun unset(id: ExtensionId) = change { crossings -> crossings.only { it.extension != id } }

    private fun change(next: (Crossings) -> Crossings) {
        // The rules are of the whole phone, and another user's copy of this app knows nothing of them.
        if (UserId.self() != PERSONAL) return
        val _ =
            scope.launch(turn) {
                // Without a server it waits for the next one's start, which comes here too.
                val isWaiting = !ShizukuStateMachine.isRunning()
                val before = (if (isWaiting || wasWritten()) read() else unknown()) ?: return@launch
                if (isWaiting && before == Crossings()) return@launch
                val after = next(before)
                write(
                    if (isWaiting) after
                    else after.without(Users.deletedAmong(after.profiles)).settled(giving(ShizukuShell))
                )
            }
    }

    private fun giving(shell: Shell): (UserId, Set<CrossingRule>) -> Boolean = { source, rules ->
        val args = listOf(ProfileTool.RULES, source.value.toString()) + rules.map { it.toString() }
        (ProfileTool.run(shell, args) as? ToolAnswer.Said)?.lines?.last() == ProfileTool.DONE
    }

    private fun wasWritten(): Boolean = ShizukuSettings.getPreferences().contains(Keys.KEY_PROFILE_CROSSINGS)

    /**
     * Android keeps the rules when this app's data is cleared, and the phone may have some of an earlier install. Null
     * when the users cannot be read.
     */
    private fun unknown(): Crossings? {
        val profiles = Users.allOrNull()?.filter { it.kind == UserKind.WORK_PROFILE }?.map { it.id } ?: return null
        return if (profiles.isEmpty()) Crossings() else Crossings(unsure = profiles.toSet() + PERSONAL)
    }

    private fun read(): Crossings {
        fun stored(key: String) = ShizukuSettings.getPreferences().getStringSet(key, null).orEmpty()
        return Crossings(
                asked = stored(Keys.KEY_PROFILE_CROSSINGS).mapNotNullTo(mutableSetOf(), AskedCrossing::parse),
                applied =
                    stored(Keys.KEY_PROFILE_CROSSINGS_APPLIED).mapNotNullTo(mutableSetOf(), CrossingRule::parseOrNull),
                unsure =
                    stored(Keys.KEY_PROFILE_CROSSINGS_UNSURE).mapNotNullTo(mutableSetOf()) {
                        it.toIntOrNull()?.let(::UserId)
                    },
            )
            .without(
                replacedUsers(stored(Keys.KEY_PROFILE_CROSSINGS_SERIALS).mapNotNull(NumberedUser::parse), ::serialOf)
            )
    }

    private fun write(crossings: Crossings) =
        // On disk before the phone changes, or an app that ends in between would leave a rule behind.
        ShizukuSettings.getPreferences().edit(commit = true) {
            putStringSet(Keys.KEY_PROFILE_CROSSINGS, crossings.asked.mapTo(mutableSetOf()) { it.toString() })
            putStringSet(Keys.KEY_PROFILE_CROSSINGS_APPLIED, crossings.applied.mapTo(mutableSetOf()) { it.toString() })
            putStringSet(
                Keys.KEY_PROFILE_CROSSINGS_UNSURE,
                crossings.unsure.mapTo(mutableSetOf()) { it.value.toString() },
            )
            putStringSet(
                Keys.KEY_PROFILE_CROSSINGS_SERIALS,
                crossings.profiles.mapNotNullTo(mutableSetOf()) { user ->
                    serialOf(user)?.let { NumberedUser(user, it).toString() }
                },
            )
        }
}

/** Null for a user that the phone does not have. */
internal fun serialOf(user: UserId): Long? =
    ShizukuApplication.appContext
        .getSystemService(UserManager::class.java)
        .getSerialNumberForUser(user.handle())
        .takeIf {
            it >= 0
        }
