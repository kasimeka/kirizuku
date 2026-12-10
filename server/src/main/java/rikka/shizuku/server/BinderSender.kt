package rikka.shizuku.server

import android.app.ActivityManagerHidden
import android.content.pm.PackageManager
import kirizuku.log.Log
import kirizuku.log.ServerEvent
import rikka.hidden.compat.ActivityManagerApis
import rikka.hidden.compat.PackageManagerApis
import rikka.hidden.compat.adapter.ProcessObserverAdapter
import rikka.hidden.compat.adapter.UidObserverAdapter
import rikka.shizuku.server.util.Android17Compat

/** Hands the binder to apps as they start, which the start's pass over the installed apps could not reach. */
object BinderSender {

    private const val PERMISSION_MANAGER = "moe.shizuku.manager.permission.MANAGER"

    /** The pid [sendBinder] is given when only the uid is known. */
    private const val NO_PID = -1

    @Volatile private var handover: BinderHandover? = null

    private class ProcessObserver : ProcessObserverAdapter() {
        private val pids = HashSet<Int>()

        override fun onForegroundActivitiesChanged(pid: Int, uid: Int, foregroundActivities: Boolean) {
            if (foregroundActivities) firstSeen(pid, uid)
        }

        override fun onProcessDied(pid: Int, uid: Int) {
            synchronized(pids) {
                val _ = pids.remove(pid)
            }
        }

        override fun onProcessStateChanged(pid: Int, uid: Int, procState: Int) = firstSeen(pid, uid)

        private fun firstSeen(pid: Int, uid: Int) {
            if (synchronized(pids) { pids.add(pid) }) sendBinder(uid, pid)
        }
    }

    private class UidObserver : UidObserverAdapter() {
        private val uids = HashSet<Int>()

        override fun onUidActive(uid: Int) = uidStarts(uid)

        override fun onUidCachedChanged(uid: Int, cached: Boolean) {
            if (!cached) uidStarts(uid)
        }

        override fun onUidIdle(uid: Int, disabled: Boolean) = uidStarts(uid)

        override fun onUidGone(uid: Int, disabled: Boolean) {
            synchronized(uids) {
                val _ = uids.remove(uid)
            }
        }

        private fun uidStarts(uid: Int) {
            if (synchronized(uids) { uids.add(uid) }) sendBinder(uid, NO_PID)
        }
    }

    // Internal rather than private: the observers below call it, and a private one would need a synthetic accessor.
    internal fun sendBinder(uid: Int, pid: Int) {
        val handover = handover ?: return
        val userId = Uids.userId(uid)
        for (packageName in PackageManagerApis.getPackagesForUidNoThrow(uid)) {
            val requested =
                Android17Compat.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS.toLong(), userId)
                    ?.requestedPermissions ?: continue

            if (PERMISSION_MANAGER in requested) {
                if (holdsManagerPermission(uid, pid)) {
                    handover.toManager(userId, APP_STARTED)
                    return
                }
            } else if (ServerConstants.PERMISSION in requested) {
                if (handover.servesUser(userId)) {
                    val _ = handover.toApp(packageName, userId, APP, APP_STARTED, attempt = 1)
                }
                return
            }
        }
    }

    private fun holdsManagerPermission(uid: Int, pid: Int): Boolean {
        val result =
            if (pid == NO_PID) Android17Compat.checkPermission(PERMISSION_MANAGER, uid)
            else ActivityManagerApis.checkPermission(PERMISSION_MANAGER, pid, uid)
        return result == PackageManager.PERMISSION_GRANTED
    }

    fun register(handover: BinderHandover) {
        this.handover = handover

        try {
            ActivityManagerApis.registerProcessObserver(ProcessObserver())
        } catch (
            // Apps then get the binder only at the start.
            @Suppress("TooGenericExceptionCaught") tr: Throwable) {
            Log.event(ServerEvent.ProcessObserverFailed(tr))
        }

        try {
            ActivityManagerApis.registerUidObserver(
                UidObserver(),
                ActivityManagerHidden.UID_OBSERVER_GONE or
                    ActivityManagerHidden.UID_OBSERVER_IDLE or
                    ActivityManagerHidden.UID_OBSERVER_ACTIVE or
                    ActivityManagerHidden.UID_OBSERVER_CACHED,
                ActivityManagerHidden.PROCESS_STATE_UNKNOWN,
                null,
            )
        } catch (
            // Apps then get the binder only at the start.
            @Suppress("TooGenericExceptionCaught") tr: Throwable) {
            Log.event(ServerEvent.UidObserverFailed(tr))
        }
    }
}
