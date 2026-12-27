package rikka.shizuku.server.util

import android.content.pm.UserInfo
import android.os.Build
import android.os.IUserManager
import android.os.ServiceManager
import java.lang.reflect.Field
import kirizuku.log.Log
import kirizuku.log.ServerEvent
import rikka.shizuku.server.util.ShapedCalls.Invocation

private const val API_ANDROID_17 = 37

/** Android < 11 and Android 17+ expose the single-boolean `IUserManager#getUsers(excludeDying)` overload first. */
fun preferSingleArgGetUsers(apiLevel: Int): Boolean = apiLevel < Build.VERSION_CODES.R || apiLevel >= API_ANDROID_17

fun isCompleteUser(partial: Boolean, preCreated: Boolean): Boolean = !partial && !preCreated

/**
 * `IUserManager#getUsers` in both shapes (one boolean to Android 10 and on Android 17+, three on Android 11–16): the
 * compat library tries only one per release, and its `getUserIdsNoThrow` silently answers `{0}` on a mismatch, hiding
 * work profiles.
 */
object UsersCompat {

    private val THREE_BOOLEANS = arrayOf<Any>(true, true, true)
    private val ONE_BOOLEAN = arrayOf<Any>(true)

    private val partialField: Field? by lazy { findBooleanField("partial") }
    private val preCreatedField: Field? by lazy { findBooleanField("preCreated") }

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
        val users = userManager.get()?.let(::readUsers)
        if (users == null) Log.event(ServerEvent.UsersUnreadable)
        return users
    }

    /** From any process that may ask [um], such as the app through Shizuku; null when none could be read. */
    fun readUsers(um: IUserManager): List<UserInfo>? {
        val singleFirst = preferSingleArgGetUsers(Build.VERSION.SDK_INT)
        val overloads =
            ShapedCalls.overloads(IUserManager::class.java, "getUsers").sortedBy { method ->
                val preferredParams = if (singleFirst) 1 else THREE_BOOLEANS.size
                if (method.parameterCount == preferredParams) 0 else 1
            }
        return overloads.firstNotNullOfOrNull { method ->
            (ShapedCalls.invokeFirst(method, um, THREE_BOOLEANS, ONE_BOOLEAN) as? Invocation.Ran)?.let { ran ->
                val raw = (ran.result as? List<*>).orEmpty().filterIsInstance<UserInfo>()
                val filtered = if (method.parameterCount == 1) raw.filter(::isUserComplete) else raw
                filtered.takeIf { it.isNotEmpty() }
            }
        }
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

    private fun isUserComplete(info: UserInfo): Boolean =
        isCompleteUser(
            partial = readBooleanField(partialField, info),
            preCreated = readBooleanField(preCreatedField, info),
        )

    private fun findBooleanField(name: String): Field? =
        runCatching { UserInfo::class.java.getField(name).apply { isAccessible = true } }.getOrNull()

    private fun readBooleanField(field: Field?, info: UserInfo): Boolean =
        if (field == null) false else runCatching { field.getBoolean(info) }.getOrDefault(false)
}
