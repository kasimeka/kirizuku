package moe.shizuku.manager.authorization

import android.content.pm.PackageInfo
import android.os.Bundle
import android.os.Parcel
import moe.shizuku.manager.log.ClientEvent
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import rikka.parcelablelist.ParcelableListSlice
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuManager
import rikka.shizuku.server.AccessState
import rikka.shizuku.server.ServerConstants
import rikka.shizuku.server.UserKind

/** One process that attached to the Shizuku service. */
data class ClientProcessInfo(
    val uid: Int,
    val pid: Int,
    val packageName: String,
    val allowed: Boolean,
)

object AuthorizationManager {

    /** One call to the server's own transactions, with the reply's exception rethrown here. */
    private fun <T> transact(code: Int, write: Parcel.() -> Unit, read: (Parcel) -> T): T {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken("moe.shizuku.server.IShizukuService")
            data.write()
            checkNotNull(Shizuku.binder).transact(code, data, reply, 0)
            reply.readException()
            read(reply)
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun getApplications(userId: Int): List<PackageInfo> =
        transact(ServerConstants.BINDER_TRANSACTION_GET_APPLICATIONS, { writeInt(userId) }) { reply ->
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
            transact(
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
            transact(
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
            transact(ServerConstants.BINDER_TRANSACTION_GET_ACCESS, {}) { reply ->
                reply.readBundle(AccessState::class.java.classLoader)?.let(AccessState::from)
            }
        } catch (e: Exception) {
            Log.event(ClientEvent(ACCESS_UNREADABLE, error = ErrorClass.of(e)))
            null
        }
    }

    fun setAccessPaused(paused: Boolean): Boolean =
        changeAccess(ServerConstants.BINDER_TRANSACTION_SET_ACCESS_PAUSED) { writeInt(if (paused) 1 else 0) }

    fun setUserKindServed(kind: UserKind, served: Boolean): Boolean =
        changeAccess(ServerConstants.BINDER_TRANSACTION_SET_USER_KIND_SERVED) {
            writeString(kind.wire)
            writeInt(if (served) 1 else 0)
        }

    // A binder call rethrows whatever the server threw; false is the answer to any failure.
    @Suppress("TooGenericExceptionCaught")
    private fun changeAccess(code: Int, write: Parcel.() -> Unit): Boolean {
        if (Shizuku.binder == null) return false
        return try {
            transact(code, write) {}
            true
        } catch (e: Exception) {
            Log.event(ClientEvent(ACCESS_CHANGE_FAILED, error = ErrorClass.of(e)))
            false
        }
    }

    fun granted(uid: Int): Boolean = ShizukuManager.storedGrant(uid) == Allowed

    fun grant(uid: Int) = ShizukuManager.setStoredGrant(uid, Allowed)

    fun revoke(uid: Int) = ShizukuManager.setStoredGrant(uid, null)
}
