package moe.shizuku.manager.manage

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import androidx.annotation.StringRes
import java.security.MessageDigest
import moe.shizuku.manager.R
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.ShellEvent
import moe.shizuku.manager.log.ShellWhat
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.ShizukuSystemApis
import moe.shizuku.manager.utils.UserHandleCompat
import moe.shizuku.manager.utils.runShellCommand

/** `PermissionInfo.PROTECTION_INTERNAL`, which the SDK only exposes from API 33. */
private const val PROTECTION_INTERNAL = 4

private const val SIGNATURE_DIGITS = 32

/** Protected enough that granting it hands the app real power over the device. */
private val DANGEROUS_GRANTS =
    setOf(
        "android.permission.INSTALL_PACKAGES",
        "android.permission.DELETE_PACKAGES",
        "android.permission.READ_LOGS",
        "android.permission.WRITE_SECURE_SETTINGS",
        "android.permission.CHANGE_COMPONENT_ENABLED_STATE",
        "android.permission.FORCE_STOP_PACKAGES",
        "android.permission.MANAGE_USB",
        "android.permission.DUMP",
        "android.permission.PACKAGE_USAGE_STATS",
    )

enum class PermissionKind {
    PRIVILEGED,
    RUNTIME,
}

/** adb can only change *development* or *dangerous* permissions; the rest are shown with the switch disabled. */
data class AppPermission(
    val name: String,
    val short: String,
    val kind: PermissionKind,
    val granted: Boolean,
    val changeable: Boolean,
    val protection: String,
    val dangerous: Boolean,
)

enum class OpMode(val id: String) {
    DEFAULT("default"),
    ALLOW("allow"),
    IGNORE("ignore"),
    DENY("deny");

    companion object {
        fun from(value: String?): OpMode = entries.firstOrNull { it.id == value?.lowercase() } ?: DEFAULT
    }
}

data class AppOp(
    val name: String,
    val label: String,
    val note: String?,
    val mode: OpMode,
)

data class AppOpChoice(
    val name: String,
    @param:StringRes val label: Int,
    @param:StringRes val note: Int,
)

/** Least to most restricted. "exempted" is only assigned by the system; `am set-standby-bucket` ignores it silently. */
enum class StandbyBucket(
    val id: String,
    @param:StringRes val label: Int,
    @param:StringRes val note: Int,
    val settable: Boolean = true,
) {
    EXEMPTED(
        "exempted",
        R.string.app_bucket_exempted,
        R.string.app_bucket_exempted_note,
        settable = false,
    ),
    ACTIVE("active", R.string.app_bucket_active, R.string.app_bucket_active_note),
    WORKING_SET("working_set", R.string.default_label, R.string.app_bucket_default_note),
    FREQUENT("frequent", R.string.app_bucket_frequent, R.string.app_bucket_frequent_note),
    RARE("rare", R.string.app_bucket_rare, R.string.app_bucket_rare_note),
    RESTRICTED("restricted", R.string.app_bucket_restricted, R.string.app_bucket_restricted_note),
    NEVER("never", R.string.app_bucket_never, R.string.app_bucket_never_note);

    companion object {
        /** Number or name: the answer has changed shape across releases. */
        fun from(raw: String?): StandbyBucket? =
            when (raw?.trim()?.lowercase()) {
                "5",
                "exempted" -> EXEMPTED
                "10",
                "active" -> ACTIVE
                "20",
                "working_set",
                "working",
                "default" -> WORKING_SET
                "30",
                "frequent" -> FREQUENT
                "40",
                "rare" -> RARE
                "45",
                "restricted" -> RESTRICTED
                "50",
                "never" -> NEVER
                else -> null
            }
    }
}

data class AppDetail(
    val packageName: String,
    val label: String,
    val versionName: String?,
    val versionCode: Long,
    val uid: Int,
    val targetSdk: Int,
    val minSdk: Int,
    val abi: String?,
    val dataDir: String?,
    val signature: String?,
    val installer: String?,
    val debuggable: Boolean,
    val backupAllowed: Boolean,
    val systemApp: Boolean,
    val uninstalled: Boolean,
    val suspended: Boolean,
    val enabled: Boolean,
    val firstInstall: Long,
    val lastUpdate: Long,
    val hasLauncher: Boolean,
    val permissions: List<AppPermission>,
    val ops: List<AppOp>,
    val bucket: StandbyBucket?,
    val batteryUnrestricted: Boolean,

    /** Null without a running server. */
    val networkBlocked: Boolean?,

    /** Null before the Android 16 rotation feature. */
    val rotationMode: RotationMode?,
)

/**
 * Curated, each measured changing through adb. Camera and microphone ops differ from their permissions: denying the op
 * leaves the permission granted and the data empty, so the app does not ask again.
 */
internal val APP_OPS =
    listOf(
        AppOpChoice("RUN_IN_BACKGROUND", R.string.app_op_background, R.string.app_op_background_note),
        // Denies background execution entirely, boot receivers included: what autostart managers use.
        AppOpChoice("RUN_ANY_IN_BACKGROUND", R.string.app_op_any_background, R.string.app_op_any_background_note),
        AppOpChoice("START_FOREGROUND", R.string.app_op_foreground, R.string.app_op_foreground_note),
        AppOpChoice("WAKE_LOCK", R.string.app_op_wake_lock, R.string.app_op_wake_lock_note),
        AppOpChoice("POST_NOTIFICATION", R.string.app_op_notifications, R.string.app_op_notifications_note),
        AppOpChoice("READ_CLIPBOARD", R.string.app_op_clipboard, R.string.app_op_clipboard_note),
        AppOpChoice("SYSTEM_ALERT_WINDOW", R.string.app_op_overlay, R.string.app_op_overlay_note),
        AppOpChoice("REQUEST_INSTALL_PACKAGES", R.string.app_op_install, R.string.app_op_install_note),
        AppOpChoice("TOAST_WINDOW", R.string.app_op_toast, R.string.app_op_toast_note),
        AppOpChoice("PROJECT_MEDIA", R.string.app_op_project_media, R.string.app_op_project_media_note),
        AppOpChoice("RECORD_AUDIO", R.string.app_op_record_audio, R.string.app_op_record_audio_note),
        AppOpChoice("CAMERA", R.string.app_op_camera, R.string.app_op_camera_note),
        AppOpChoice("VIBRATE", R.string.vibrate, R.string.app_op_vibrate_note),
        AppOpChoice("MOCK_LOCATION", R.string.app_op_mock_location, R.string.app_op_mock_location_note),
        AppOpChoice("PICTURE_IN_PICTURE", R.string.app_op_pip, R.string.app_op_pip_note),
    )

// Left out: adb's `appops set` exits 0 but changes nothing for SCHEDULE_EXACT_ALARM, WRITE_SETTINGS,
// MANAGE_EXTERNAL_STORAGE and GET_USAGE_STATS.

object PackageTools {

    /** Local calls where possible; ops, bucket and battery exemption need the shell and come back empty without it. */
    fun loadDetail(context: Context, packageName: String): AppDetail? {
        val pm = context.packageManager
        val flags =
            PackageManager.GET_PERMISSIONS or
                PackageManager.MATCH_UNINSTALLED_PACKAGES or
                PackageManager.GET_SIGNING_CERTIFICATES

        // The shell may have listed a package this app cannot look up.
        val info = InstalledPackages.one(context, packageName, flags) ?: return null

        val ai = info.applicationInfo
        val uninstalled = ai == null
        val label = runCatching { ai?.loadLabel(pm)?.toString() ?: packageName }.getOrDefault(packageName)

        val running = ShizukuStateMachine.isRunning()

        return AppDetail(
            packageName = packageName,
            label = label,
            versionName = info.versionName,
            versionCode = info.longVersionCode,
            uid = ai?.uid ?: 0,
            targetSdk = ai?.targetSdkVersion ?: 0,
            minSdk = ai?.minSdkVersion ?: 0,
            abi = abiOf(ai),
            dataDir = ai?.dataDir,
            signature = signatureOf(info),
            installer = installerOf(context, packageName),
            debuggable = ai.hasFlag(ApplicationInfo.FLAG_DEBUGGABLE),
            backupAllowed = ai.hasFlag(ApplicationInfo.FLAG_ALLOW_BACKUP),
            systemApp = ai.hasFlag(ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP),
            uninstalled = uninstalled,
            suspended = ai.hasFlag(ApplicationInfo.FLAG_SUSPENDED),
            enabled = ai?.enabled == true,
            firstInstall = info.firstInstallTime,
            lastUpdate = info.lastUpdateTime,
            hasLauncher = runCatching { pm.getLaunchIntentForPackage(packageName) != null }.getOrDefault(false),
            permissions = permissionsOf(pm, info),
            ops = if (running) AppOps.readOps(context, packageName) else emptyList(),
            bucket = if (running) readBucket(packageName) else null,
            batteryUnrestricted = running && isBatteryUnrestricted(packageName),
            networkBlocked = if (running) AppFirewall.readNetworkBlockedForDisplay(context, packageName) else null,
            rotationMode = if (RotationOverride.isSupported()) RotationOverride.modeFor(packageName) else null,
        )
    }

    private fun ApplicationInfo?.hasFlag(flag: Int): Boolean = this != null && (flags and flag) != 0

    /**
     * Classified by [PermissionInfo]; the curated names only cover permissions the package manager will not describe.
     */
    private fun permissionsOf(pm: PackageManager, info: PackageInfo): List<AppPermission> {
        val declared = info.requestedPermissions ?: return emptyList()
        val flags = info.requestedPermissionsFlags ?: IntArray(0)

        return declared
            .mapIndexedNotNull { i, name ->
                name?.let {
                    permissionOf(pm, it, flags.getOrElse(i) { 0 } and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0)
                }
            }
            .sortedWith(compareBy({ it.kind != PermissionKind.PRIVILEGED }, { it.short }))
    }

    private fun permissionOf(pm: PackageManager, name: String, granted: Boolean): AppPermission? {
        val pi = runCatching { pm.getPermissionInfo(name, 0) }.getOrNull()
        val base = pi?.protection ?: 0
        val protectionFlags = pi?.protectionFlags ?: 0
        val development = protectionFlags and PermissionInfo.PROTECTION_FLAG_DEVELOPMENT != 0
        val privileged = protectionFlags and PermissionInfo.PROTECTION_FLAG_PRIVILEGED != 0
        val dangerous = base == PermissionInfo.PROTECTION_DANGEROUS
        val signature = base == PermissionInfo.PROTECTION_SIGNATURE
        val internal = base == PROTECTION_INTERNAL

        val known = name in DANGEROUS_GRANTS
        val kind =
            when {
                dangerous -> PermissionKind.RUNTIME
                signature || privileged || internal || development -> PermissionKind.PRIVILEGED
                known -> PermissionKind.PRIVILEGED
                else -> null
            }

        return kind?.let {
            AppPermission(
                name = name,
                short = name.substringAfterLast('.'),
                kind = it,
                granted = granted,
                changeable = development || (dangerous && pi != null),
                protection = protectionLabel(base, development, privileged, dangerous, pi),
                dangerous = dangerous || known,
            )
        }
    }

    private fun protectionLabel(
        base: Int,
        development: Boolean,
        privileged: Boolean,
        dangerous: Boolean,
        pi: PermissionInfo?,
    ): String {
        if (pi == null) return "unknown"
        val parts = ArrayList<String>(3)
        parts.add(
            when {
                dangerous -> "dangerous"
                base == PermissionInfo.PROTECTION_SIGNATURE -> "signature"
                base == PROTECTION_INTERNAL -> "internal"
                else -> "normal"
            }
        )
        if (privileged) parts.add("privileged")
        if (development) parts.add("development")
        return parts.joinToString("|")
    }

    private fun readBucket(packageName: String): StandbyBucket? =
        StandbyBucket.from(runShellCommand("am get-standby-bucket $packageName"))

    private fun isBatteryUnrestricted(packageName: String): Boolean {
        val output = runShellCommand("dumpsys deviceidle whitelist") ?: return false
        // Lines are "<list>,<package>", where the list is "system" or "user".
        return output.lineSequence().any {
            it.trim().substringAfter(',', "").trim() == packageName
        }
    }

    /** From the native library dir (`.../lib/arm64`): `primaryCpuAbi` is not public SDK. Null without native code. */
    private fun abiOf(ai: ApplicationInfo?): String? =
        ai?.nativeLibraryDir?.substringAfterLast('/')?.takeIf { it.isNotBlank() }

    private fun signatureOf(info: PackageInfo): String? =
        runCatching {
                val bytes = info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray() ?: return null

                MessageDigest.getInstance("SHA-256")
                    .digest(bytes)
                    .joinToString("") { "%02x".format(it) }
                    .take(SIGNATURE_DIGITS) + "…"
            }
            .getOrNull()

    private fun installerOf(context: Context, packageName: String): String? =
        runCatching { context.packageManager.getInstallSourceInfo(packageName).installingPackageName }.getOrNull()

    private fun granted(context: Context, packageName: String, permission: String): Boolean? =
        runCatching {
                // As the shell: for a package this app cannot see, null would read as "not granted".
                val info =
                    InstalledPackages.one(context, packageName, PackageManager.GET_PERMISSIONS)
                        ?: return@runCatching null
                val declared = info.requestedPermissions ?: return@runCatching null
                val flags = info.requestedPermissionsFlags ?: return@runCatching null
                val index = declared.indexOf(permission)
                if (index < 0) return@runCatching null
                flags[index] and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0
            }
            .getOrNull()

    /** IPC first (what `pm` calls), then the shell; some releases refuse silently, so the read-back decides. */
    fun setPermission(context: Context, packageName: String, permission: String, grant: Boolean): Boolean {
        if (!ShizukuStateMachine.isRunning()) return false
        val userId = UserHandleCompat.myUserId()

        val _ = runCatching {
            if (grant) ShizukuSystemApis.grantRuntimePermission(packageName, permission, userId)
            else ShizukuSystemApis.revokeRuntimePermission(packageName, permission, userId)
        }
        if (granted(context, packageName, permission) == grant) return true

        val verb = if (grant) "grant" else "revoke"
        shellOk("pm $verb --user $userId $packageName $permission")
        return granted(context, packageName, permission) == grant
    }

    fun setBucket(packageName: String, bucket: StandbyBucket): Boolean {
        shellOk("am set-standby-bucket $packageName ${bucket.id}")
        return readBucket(packageName) == bucket
    }

    fun setBatteryUnrestricted(packageName: String, unrestricted: Boolean): Boolean {
        val sign = if (unrestricted) "+" else "-"
        val ran =
            shellOk("dumpsys deviceidle whitelist $sign$packageName") ||
                shellOk("cmd deviceidle whitelist $sign$packageName")
        return ran && isBatteryUnrestricted(packageName) == unrestricted
    }

    fun forceStop(packageName: String): Boolean = shellOk("am force-stop $packageName")

    fun clearData(packageName: String): Boolean = shellOk("pm clear --user ${UserHandleCompat.myUserId()} $packageName")

    fun setSuspended(packageName: String, suspended: Boolean): Boolean {
        val verb = if (suspended) "suspend" else "unsuspend"
        return shellOk("pm $verb --user ${UserHandleCompat.myUserId()} $packageName")
    }

    /** Checked against the package manager's state, not only the exit code. */
    fun setDisabled(context: Context, packageName: String, disabled: Boolean): Boolean {
        val userId = UserHandleCompat.myUserId()
        val verb = if (disabled) "disable-user" else "enable"
        shellOk("pm $verb --user $userId $packageName")
        val now =
            runCatching {
                    context.packageManager.getApplicationInfo(packageName, 0).enabled
                }
                .getOrNull() ?: return false
        return now != disabled
    }

    fun uninstallForUser(context: Context, packageName: String): Boolean {
        val userId = UserHandleCompat.myUserId()
        shellOk("pm uninstall --user $userId $packageName")
        return runCatching {
                context.packageManager.getApplicationInfo(packageName, 0)
                false
            }
            .getOrDefault(true)
    }

    fun restoreSystemApp(context: Context, packageName: String): Boolean {
        val userId = UserHandleCompat.myUserId()
        shellOk("pm install-existing --user $userId $packageName")
        return runCatching {
                context.packageManager.getApplicationInfo(packageName, 0)
                true
            }
            .getOrDefault(false)
    }
}

/** Commands like `am force-stop` print nothing either way, so the exit code is the only answer. */
private fun shellExit(cmd: String): Int? =
    runShellCommand("{ $cmd ; } > /dev/null 2>&1; echo \$?")
        ?.lineSequence()
        ?.lastOrNull { it.isNotBlank() }
        ?.trim()
        ?.toIntOrNull()

internal fun shellOk(cmd: String): Boolean {
    val code = shellExit(cmd)
    if (code != 0) Log.event(ShellEvent(ShellWhat.COMMAND_FAILED, exitCode = code))
    return code == 0
}
