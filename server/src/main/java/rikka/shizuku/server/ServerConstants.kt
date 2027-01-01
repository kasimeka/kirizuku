package rikka.shizuku.server

object ServerConstants {

    const val MANAGER_APP_NOT_FOUND = 50

    const val PERMISSION = "moe.shizuku.manager.permission.API_V23"

    /** Where the server links the manager's starter, so a start over USB is adb shell /data/local/tmp/kirizuku. */
    const val STARTER_LINK = "/data/local/tmp/kirizuku"

    /**
     * The action the manager's permission prompt answers, as [managerPackage] is installed.
     *
     * Not the package the manager was *built* with, which is the same string only while the app runs under its original
     * name. Stealth mode renames the package, and the manifest rewrite covers the activity's action along with
     * everything else - so a hidden copy declares its own name + ".intent.action.REQUEST_PERMISSION", and an intent
     * with the original spelling would reach nobody: the app asking for permission would be left waiting with no prompt
     * to answer it.
     *
     * The server knows the manager's package as it is now - it reads it off the APK it was started from, see
     * [managerPackageOf] - so the request is built from that.
     */
    fun requestPermissionAction(managerPackage: String): String = "$managerPackage.intent.action.REQUEST_PERMISSION"

    /** Call on the manager's provider: the manager of another user had the server stopped. */
    const val METHOD_STOPPED_ELSEWHERE = "stoppedElsewhere"

    /** With [METHOD_STOPPED_ELSEWHERE]: a restart of the phone does not end that stop. */
    const val EXTRA_IS_UNTIL_START = "isUntilStart"

    const val BINDER_TRANSACTION_GET_APPLICATIONS = 10001
    const val BINDER_TRANSACTION_GET_CLIENT_PROCESSES = 10002
    const val BINDER_TRANSACTION_STOP_CLIENT_PROCESS = 10003

    /** Manager only: replies with an [AccessState] bundle. */
    const val BINDER_TRANSACTION_GET_ACCESS = 10004

    /** Manager only: an int, 1 to pause every app's access and 0 to resume it. */
    const val BINDER_TRANSACTION_SET_ACCESS_PAUSED = 10005

    /** Manager only: a [UserKind.wire] and an int, 1 to serve that kind of user and 0 not to. */
    const val BINDER_TRANSACTION_SET_USER_KIND_SERVED = 10006

    /** Manager only: uid, pid (<= 0 when not answering a prompt), requestCode, durationMs; replies 1 on success. */
    const val BINDER_TRANSACTION_SET_TEMPORARY_GRANT = 10007

    /** Manager only: replies with active temporary grants as (IntArray uids, LongArray expiresAtWallMs). */
    const val BINDER_TRANSACTION_GET_TEMPORARY_GRANTS = 10008

    /** Manager only: a width and a height in px; replies 1 when screenshots show the layer, and the layer. */
    const val BINDER_TRANSACTION_CREATE_LIGHT_LAYER = 10009

    /**
     * Manager only: exits. Three ints, 1 to do so first: force-stop the manager of the caller's user, turn USB
     * debugging off, turn wireless debugging off. Android may refuse the manager the last two. No reply.
     */
    const val BINDER_TRANSACTION_EXIT_AND_END = 10010

    /**
     * Manager only: a [PowerLevel.wire]; replies with (IntArray uids, IntArray flags) of the apps decided on at that
     * level, both null when this server has none for it.
     */
    const val BINDER_TRANSACTION_GET_LEVEL_GRANTS = 10011

    /** Manager only: a [PowerLevel.wire], a uid and permission flags; replies 1 when they were saved. */
    const val BINDER_TRANSACTION_SET_LEVEL_GRANT = 10012

    /**
     * Manager only, and only as root: replies 1 when a protected window is in the picture, and a pipe with the PNG of
     * the main display.
     */
    const val BINDER_TRANSACTION_SECURE_CAPTURE = 10013

    const val KEY_CLIENT_PROCESS_UID = "client_process_uid"
    const val KEY_CLIENT_PROCESS_PID = "client_process_pid"
    const val KEY_CLIENT_PROCESS_PACKAGE = "client_process_package"
    const val KEY_CLIENT_PROCESS_ALLOWED = "client_process_allowed"
}

/**
 * The package whose installed APK [apkPath] is (`/data/app/.../<package>-<suffix>/base.apk`), which a hidden copy is
 * renamed to as well; null when the path names no folder.
 */
fun managerPackageOf(apkPath: String?): String? {
    val folder = apkPath?.substringBeforeLast('/', "")?.takeIf { it.isNotEmpty() }?.substringAfterLast('/')
    return folder?.takeIf { it.isNotEmpty() }?.let { if (it.indexOf('-') > 0) it.substringBefore('-') else it }
}
