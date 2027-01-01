package moe.shizuku.manager.authorization

import android.content.pm.PackageInfo
import android.os.Bundle
import android.os.Parcel
import java.io.IOException
import moe.shizuku.manager.log.ClientEvent
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.start.liveServerKind
import rikka.parcelablelist.ParcelableListSlice
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuManager
import rikka.shizuku.protocol.PermissionFlags
import rikka.shizuku.server.AccessState
import rikka.shizuku.server.PowerLevel
import rikka.shizuku.server.ServerConstants
import rikka.shizuku.server.UserKind

/** One process that attached to the Shizuku service. */
data class ClientProcessInfo(
    val uid: Int,
    val pid: Int,
    val packageName: String,
    val allowed: Boolean,
)

/** A server from before an update of the app does not know each call of this one. */
internal class UnknownToServerException(code: Int) : IOException("the server does not know call $code")

/**
 * One call to the server's own transactions, with the reply's exception rethrown here.
 *
 * @throws UnknownToServerException when the server is too old for it
 */
internal fun <T> serverTransact(code: Int, write: Parcel.() -> Unit, read: (Parcel) -> T): T {
    val data = Parcel.obtain()
    val reply = Parcel.obtain()
    return try {
        data.writeInterfaceToken("moe.shizuku.server.IShizukuService")
        data.write()
        if (!checkNotNull(Shizuku.binder).transact(code, data, reply, 0)) throw UnknownToServerException(code)
        reply.readException()
        read(reply)
    } finally {
        reply.recycle()
        data.recycle()
    }
}

object AuthorizationManager {

    private fun getApplications(userId: Int): List<PackageInfo> =
        serverTransact(ServerConstants.BINDER_TRANSACTION_GET_APPLICATIONS, { writeInt(userId) }) { reply ->
            @Suppress("UNCHECKED_CAST")
            (ParcelableListSlice.CREATOR.createFromParcel(reply) as ParcelableListSlice<PackageInfo>).list!!
        }

    fun getPackages(exclude: List<String>): List<PackageInfo> =
        getApplications(-1).filter { it.packageName !in exclude }

    /**
     * The processes of [uids] that are attached to the service right now.
     *
     * This is the list behind the expandable rows in the Apps screen. It is not a list of every process the app has
     * running, and it does not persist anything.
     */
    // A binder call rethrows whatever the server threw; an empty list is the answer to any failure.
    @Suppress("TooGenericExceptionCaught")
    fun getClientProcesses(uids: IntArray): List<ClientProcessInfo> {
        if (uids.isEmpty() || Shizuku.binder == null) return emptyList()

        return try {
            serverTransact(
                ServerConstants.BINDER_TRANSACTION_GET_CLIENT_PROCESSES,
                {
                    writeInt(uids.size)
                    writeIntArray(uids)
                },
            ) { reply ->
                @Suppress("UNCHECKED_CAST")
                val slice = ParcelableListSlice.CREATOR.createFromParcel(reply) as ParcelableListSlice<Bundle>
                slice.list.orEmpty().mapNotNull(::clientProcess)
            }
        } catch (e: Exception) {
            Log.event(ClientEvent(PROCESSES_FAILED, error = ErrorClass.of(e)))
            emptyList()
        }
    }

    private fun clientProcess(bundle: Bundle): ClientProcessInfo? {
        val pid = bundle.getInt(ServerConstants.KEY_CLIENT_PROCESS_PID, 0)
        if (pid <= 0) return null
        return ClientProcessInfo(
            uid = bundle.getInt(ServerConstants.KEY_CLIENT_PROCESS_UID, 0),
            pid = pid,
            packageName = bundle.getString(ServerConstants.KEY_CLIENT_PROCESS_PACKAGE) ?: "",
            allowed = bundle.getBoolean(ServerConstants.KEY_CLIENT_PROCESS_ALLOWED, false),
        )
    }

    /** Stops one attached client process. The app itself is not force-stopped. */
    // A binder call rethrows whatever the server threw; false is the answer to any failure.
    @Suppress("TooGenericExceptionCaught")
    fun stopClientProcess(uid: Int, pid: Int): Boolean {
        if (pid <= 0 || Shizuku.binder == null) return false

        return try {
            serverTransact(
                ServerConstants.BINDER_TRANSACTION_STOP_CLIENT_PROCESS,
                {
                    writeInt(uid)
                    writeInt(pid)
                },
            ) { reply ->
                reply.readInt() == 1
            }
        } catch (e: Exception) {
            Log.event(ClientEvent(STOP_FAILED, error = ErrorClass.of(e)))
            false
        }
    }

    /** Whether apps are paused and which users are served; null without Shizuku or on any failure. */
    // A binder call rethrows whatever the server threw; null is the answer to any failure.
    @Suppress("TooGenericExceptionCaught")
    fun accessState(): AccessState? {
        if (Shizuku.binder == null) return null
        return try {
            serverTransact(ServerConstants.BINDER_TRANSACTION_GET_ACCESS, {}) { reply ->
                reply.readBundle(AccessState::class.java.classLoader)?.let(AccessState::from)
            }
        } catch (e: Exception) {
            Log.event(ClientEvent(ACCESS_UNREADABLE, error = ErrorClass.of(e)))
            null
        }
    }

    fun setAccessPaused(paused: Boolean): Boolean = setAccess(AccessSwitch.Pause, paused)

    fun setUserKindServed(kind: UserKind, served: Boolean): Boolean = setAccess(AccessSwitch.Serve(kind), served)

    private fun setAccess(switch: AccessSwitch, isOn: Boolean): Boolean {
        val isTaken = tellAccess(switch, isOn)
        if (isTaken) RootGrants.accessChosen(switch, isOn)
        return isTaken
    }

    internal fun tellAccess(switch: AccessSwitch, isOn: Boolean): Boolean =
        when (switch) {
            AccessSwitch.Pause ->
                changeAccess(ServerConstants.BINDER_TRANSACTION_SET_ACCESS_PAUSED) { writeInt(if (isOn) 1 else 0) }
            is AccessSwitch.Serve ->
                changeAccess(ServerConstants.BINDER_TRANSACTION_SET_USER_KIND_SERVED) {
                    writeString(switch.kind.wire)
                    writeInt(if (isOn) 1 else 0)
                }
        }

    // A binder call rethrows whatever the server threw; false is the answer to any failure.
    @Suppress("TooGenericExceptionCaught")
    private fun changeAccess(code: Int, write: Parcel.() -> Unit): Boolean {
        if (Shizuku.binder == null) return false
        return try {
            serverTransact(code, write) {}
            true
        } catch (e: Exception) {
            Log.event(ClientEvent(ACCESS_CHANGE_FAILED, error = ErrorClass.of(e)))
            false
        }
    }

    /** Blocking. Those of [apps] that are allowed for good at [level], whatever the server runs as. */
    fun allowedAt(level: PowerLevel, apps: List<PackageInfo>): Set<Int> =
        when (level) {
            PowerLevel.ADB -> grantedAt(PowerLevel.ADB).orEmpty()
            PowerLevel.ROOT -> RootGrants.allowed(apps)
        }

    /** Blocking. Allows [uid], which is [packages], for good at [level], or takes it away. */
    fun setAllowedAt(level: PowerLevel, uid: Int, packages: Set<String>, allowed: Boolean) {
        when (level) {
            PowerLevel.ROOT -> RootGrants.set(uid, packages, allowed)
            PowerLevel.ADB -> {
                // A server that is just going may still count as root's, and never took it.
                val isTaken = setGrantedAt(PowerLevel.ADB, uid, allowed)
                if (allowed || (isTaken && RootGrants.hasRootServer())) RootGrants.sync()
                else RootGrants.adbRevoked(uid)
            }
        }
    }

    fun granted(uid: Int): Boolean = ShizukuManager.storedGrant(uid) == Allowed

    fun grant(uid: Int) {
        ShizukuManager.setStoredGrant(uid, Allowed)
        if (liveServerKind() == ROOT) RootGrants.sync()
    }

    fun revoke(uid: Int) {
        ShizukuManager.setStoredGrant(uid, null)
        if (RootGrants.hasRootServer()) RootGrants.sync() else RootGrants.adbRevoked(uid)
    }

    /**
     * Who is allowed for good at [level], whatever the server runs as; null when it does not know or did not answer.
     */
    // A binder call rethrows whatever the server threw; null is the answer to any failure.
    @Suppress("TooGenericExceptionCaught")
    fun grantedAt(level: PowerLevel): Set<Int>? {
        if (Shizuku.binder == null) return null
        return try {
            serverTransact(ServerConstants.BINDER_TRANSACTION_GET_LEVEL_GRANTS, { writeString(level.wire) }) { reply ->
                val uids = reply.createIntArray()
                val flags = reply.createIntArray()
                if (uids == null || flags == null) null
                else uids.zip(flags).filter { PermissionFlags.grantOf(it.second) == Allowed }.map { it.first }.toSet()
            }
        } catch (e: Exception) {
            Log.event(ClientEvent(ACCESS_UNREADABLE, error = ErrorClass.of(e)))
            null
        }
    }

    /** Allows [uid] for good at [level], or forgets that it was; false when the server did not do so. */
    // A binder call rethrows whatever the server threw; false is the answer to any failure.
    @Suppress("TooGenericExceptionCaught")
    fun setGrantedAt(level: PowerLevel, uid: Int, granted: Boolean): Boolean {
        if (Shizuku.binder == null) return false
        return try {
            serverTransact(
                ServerConstants.BINDER_TRANSACTION_SET_LEVEL_GRANT,
                {
                    writeString(level.wire)
                    writeInt(uid)
                    writeInt(PermissionFlags.flagsOf(if (granted) Allowed else null))
                },
            ) { reply ->
                reply.readInt() == 1
            }
        } catch (e: Exception) {
            Log.event(ClientEvent(ACCESS_CHANGE_FAILED, error = ErrorClass.of(e)))
            false
        }
    }
}
