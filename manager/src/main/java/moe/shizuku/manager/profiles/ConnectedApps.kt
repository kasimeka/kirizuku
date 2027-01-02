package moe.shizuku.manager.profiles

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ShizukuSettings.Keys
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.store.mayKeep
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.guardedScope

/**
 * Connects the two copies of an app, which Android's own settings do only where a profile's manager agrees. Android
 * keeps it for good, so what could not be ended while Shizuku was stopped ends at its next start.
 */
object ConnectedApps {
    /** One change at a time, as each reads what the last one wrote. */
    private val turn = Dispatchers.IO.limitedParallelism(1)
    private val scope = guardedScope()
    private val phone = ConnectionShell()

    /** False when the phone did not take it. */
    suspend fun connect(context: Context, one: AskedConnection): Boolean =
        withContext(turn) {
            // The extension may have been turned off while this waited for its turn.
            if (!mayKeep(context, one.extension, Capability.PROFILES_CROSSING)) return@withContext false
            val copies = one.copies.map { it.app }
            val before = read()
            val next = before.with(one, phone.allowed(copies) ?: return@withContext false)
            write(next)
            val isTaken = phone.allow(copies)
            // Only what this has allowed is taken back.
            if (!isTaken) write(phone.settle(next.refused(before), ::isThere))
            isTaken
        }

    /** Also what something else had connected. What has not ended yet does at the next start. */
    suspend fun disconnect(one: AskedConnection): Disconnected =
        withContext(turn) {
            val next = read().without(one)
            write(next)
            val after = phone.settle(next, ::isThere)
            write(after)
            after.stateOf(one)
        }

    /** Ends those of extensions that are off, gone, or no longer allowed it, and those of profiles that are gone. */
    fun refresh(context: Context) {
        if (!context.isUserUnlockedCompat()) return
        change { all ->
            all.only {
                isThere(it.work.side) && mayKeep(context, it.extension, Capability.PROFILES_CROSSING)
            }
        }
    }

    fun unset(id: ExtensionId) = change { all -> all.only { it.extension != id } }

    /** With its copy gone, the personal side would be left connected. */
    fun unsetApp(profile: UserId, packageName: String) = change { all ->
        all.only { it.work.app != UserPackage(profile, packageName) }
    }

    /** Android goes on naming a deleted profile for a while. */
    fun unsetDeleted(profile: UserId) = change { all -> all.only { it.work.side.id != profile } }

    private fun change(next: (AppConnections) -> AppConnections) {
        if (UserId.self() != PERSONAL) return
        val _ =
            scope.launch(turn) {
                val before = read()
                if (before == AppConnections()) return@launch
                val after = next(before)
                // Should this app end before Android answers, the next start has to end them.
                write(after)
                if (ShizukuStateMachine.isRunning()) {
                    val installed = phone.installed(after.asked.mapTo(mutableSetOf()) { it.work.side.id })
                    write(phone.settle(after.withoutUninstalled(installed), ::isThere))
                }
            }
    }

    private fun isThere(profile: NumberedUser): Boolean = serialOf(profile.id) == profile.serial

    private fun read(): AppConnections {
        fun stored(key: String) = ShizukuSettings.getPreferences().getStringSet(key, null).orEmpty()
        return AppConnections(
            stored(Keys.KEY_CONNECTED_APPS).mapNotNullTo(mutableSetOf(), AskedConnection::parse),
            stored(Keys.KEY_CONNECTED_APPS_APPLIED).mapNotNullTo(mutableSetOf(), SideCopy::parse),
        )
    }

    private fun write(all: AppConnections) =
        // On disk before the phone changes, or an app that ends in between would leave a connection behind.
        ShizukuSettings.getPreferences().edit(commit = true) {
            putStringSet(Keys.KEY_CONNECTED_APPS, all.asked.mapTo(mutableSetOf()) { it.toString() })
            putStringSet(Keys.KEY_CONNECTED_APPS_APPLIED, all.applied.mapTo(mutableSetOf()) { it.toString() })
        }
}
