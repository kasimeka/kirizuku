package rikka.shizuku.server.util

import android.content.pm.UserInfo
import android.os.IUserManager
import android.os.ServiceManager
import kirizuku.log.Log
import kirizuku.log.ServerEvent
import rikka.shizuku.server.util.ShapedCalls.Invocation

/**
 * `IUserManager#getUsers` in both shapes (one boolean to Android 10, three since): the compat library tries only one
 * per release, and its `getUserIdsNoThrow` silently answers `{0}` on a mismatch, hiding work profiles.
 */
object UsersCompat {

    private val THREE_BOOLEANS = arrayOf<Any>(true, true, true)
    private val ONE_BOOLEAN = arrayOf<Any>(true)

    private val userManager =
        CachedService(
            { IUserManager.Stub.asInterface(ServiceManager.getService("user")) },
            ServerEvent::UserManagerMissing,
        )

    /** As the library's `getUserIdsNoThrow`: never throws, never empty (user 0 when nothing is read). */
    fun getUserIdsNoThrow(): Collection<Int> =
        getUsersNoThrow()?.map { it.id }?.toCollection(LinkedHashSet()) ?: listOf(0)

    /** The users, or null with a record when none could be read. */
    fun getUsersNoThrow(): List<UserInfo>? {
        val um = userManager.get() ?: return null
        val users =
            ShapedCalls.overloads(IUserManager::class.java, "getUsers").firstNotNullOfOrNull { method ->
                (ShapedCalls.invokeFirst(method, um, THREE_BOOLEANS, ONE_BOOLEAN) as? Invocation.Ran)?.let { ran ->
                    (ran.result as? List<*>).orEmpty().filterIsInstance<UserInfo>().takeIf { it.isNotEmpty() }
                }
            }
        if (users == null) Log.event(ServerEvent.UsersUnreadable)
        return users
    }

    /**
     * Null when unknown. Before the unlock the package manager lists only direct-boot aware apps. Writes no record:
     * every record asks this.
     */
    fun isUserUnlocked(userId: Int): Boolean? {
        val um = userManager.get() ?: return null
        return try {
            um.isUserUnlocked(userId)
        } catch (
            // Any failure of the platform call: not known.
            @Suppress("TooGenericExceptionCaught") ignored: Throwable) {
            null
        }
    }
}
