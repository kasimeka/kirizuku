package moe.shizuku.manager.manage

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import androidx.annotation.StringRes
import java.security.MessageDigest
import moe.shizuku.manager.R
import moe.shizuku.manager.users.InstalledPackages
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.utils.Shell
import moe.shizuku.manager.utils.ShellUser
import moe.shizuku.manager.utils.ShizukuShell
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.ShizukuSystemApis

/** `PermissionInfo.PROTECTION_INTERNAL`, which the SDK only exposes from API 33. */
private const val PROTECTION_INTERNAL = 4

private const val SIGNATURE_DIGITS = 32

/** What `pm uninstall` prints once it is done. */
private const val UNINSTALLED = "Success"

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

/** What one user has of an app that Android knows. */
enum class Presence {
    INSTALLED,

    /** Gone for this user, and the phone still has the app: one of the system, or another user's. */
    RESTORABLE,

    /** Uninstalled with its data kept; only installing the app anew brings it back. */
    DATA_ONLY,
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
    val presence: Presence,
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

private val BATTERY_LISTS = setOf("system", "user")

/** How an app is kept from running, with its data, until it is unfrozen. */
enum class Freeze(val id: String) {
    /** The icon stays, greyed out. Android refuses it for a few apps, such as the home screen. */
    SUSPEND("suspend"),
    /** The icon goes too. */
    DISABLE("disable"),
}

/** Android names no APK in the record of an app that it has the data of alone. */
internal fun presenceOf(app: ApplicationInfo?): Presence =
    when {
        app?.sourceDir == null -> Presence.DATA_ONLY
        app.flags and ApplicationInfo.FLAG_INSTALLED == 0 -> Presence.RESTORABLE
        else -> Presence.INSTALLED
    }

object PackageTools {

    /** Local calls where possible; ops, bucket and battery exemption need the shell and come back empty without it. */
    fun loadDetail(context: Context, app: UserPackage, shell: Shell = ShizukuShell): AppDetail? {
        val pm = context.packageManager
        val packageName = app.packageName
        val flags =
            PackageManager.GET_PERMISSIONS or
                PackageManager.MATCH_UNINSTALLED_PACKAGES or
                PackageManager.GET_SIGNING_CERTIFICATES

        // The shell may have listed a package this app cannot look up.
        val info = InstalledPackages.one(context, app, flags) ?: return null

        val ai = info.applicationInfo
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
            installer = installerOf(context, app),
            debuggable = ai.hasFlag(ApplicationInfo.FLAG_DEBUGGABLE),
            backupAllowed = ai.hasFlag(ApplicationInfo.FLAG_ALLOW_BACKUP),
            systemApp = ai.hasFlag(ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP),
            presence = presenceOf(ai),
            suspended = ai.hasFlag(ApplicationInfo.FLAG_SUSPENDED),
            enabled = ai?.enabled == true,
            firstInstall = info.firstInstallTime,
            lastUpdate = info.lastUpdateTime,
            hasLauncher = hasLauncher(context, app),
            permissions = permissionsOf(pm, info),
            ops = if (running) AppOps.readOps(context, app, shell) else emptyList(),
            bucket = if (running) readBucket(app, shell) else null,
            batteryUnrestricted = running && isBatteryUnrestricted(packageName, shell),
            networkBlocked = if (running) AppFirewall.readNetworkBlockedForDisplay(context, app, shell) else null,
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
            .sortedWith(compareBy({ it.kind != PRIVILEGED }, { it.short }))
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

    /** Every app's limit in [user]; empty without an answer. */
    fun readBuckets(user: UserId, shell: Shell = ShizukuShell): Map<String, StandbyBucket> =
        shell
            .output("am get-standby-bucket ${user.shellArg()}")
            .orEmpty()
            .lineSequence()
            .mapNotNull { line ->
                StandbyBucket.from(line.substringAfterLast(':'))?.let { line.substringBeforeLast(':').trim() to it }
            }
            .toMap()

    private fun readBucket(app: UserPackage, shell: Shell): StandbyBucket? =
        StandbyBucket.from(shell.output("am get-standby-bucket ${app.shellArgs()}"))

    private fun isBatteryUnrestricted(packageName: String, shell: Shell): Boolean =
        packageName in readBatteryUnrestricted(shell)

    /**
     * The packages that battery optimisation leaves alone, in every user. Lines are "<list>,<package>,<app id>", the
     * last part only on newer releases. "system-excidle" is not a full exemption.
     */
    fun readBatteryUnrestricted(shell: Shell = ShizukuShell): Set<String> =
        shell
            .output("dumpsys deviceidle whitelist")
            .orEmpty()
            .lineSequence()
            .map { it.trim().split(',') }
            .filter { it.size > 1 && it[0] in BATTERY_LISTS }
            .mapTo(mutableSetOf()) { it[1] }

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

    /** This app's package manager answers for its own user only; another user's copy has no installer here. */
    private fun installerOf(context: Context, app: UserPackage): String? =
        if (app.isOwn()) {
            runCatching { context.packageManager.getInstallSourceInfo(app.packageName).installingPackageName }
                .getOrNull()
        } else {
            null
        }

    private fun hasLauncher(context: Context, app: UserPackage): Boolean =
        if (app.isOwn()) {
            runCatching { context.packageManager.getLaunchIntentForPackage(app.packageName) != null }
                .getOrDefault(false)
        } else {
            InstalledPackages.launchableByUser(setOf(app.user))[app.user]?.contains(app.packageName) == true
        }

    private fun granted(context: Context, app: UserPackage, permission: String): Boolean? =
        runCatching {
                // As the shell: for a package this app cannot see, null would read as "not granted".
                val info =
                    InstalledPackages.one(context, app, PackageManager.GET_PERMISSIONS) ?: return@runCatching null
                val declared = info.requestedPermissions ?: return@runCatching null
                val flags = info.requestedPermissionsFlags ?: return@runCatching null
                val index = declared.indexOf(permission)
                if (index < 0) return@runCatching null
                flags[index] and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0
            }
            .getOrNull()

    /** IPC first (what `pm` calls), then the shell; some releases refuse silently, so the read-back decides. */
    fun setPermission(
        context: Context,
        app: UserPackage,
        permission: String,
        grant: Boolean,
        shell: Shell = ShizukuShell,
    ): Boolean {
        if (!ShizukuStateMachine.isRunning()) return false

        val _ = runCatching {
            if (grant) ShizukuSystemApis.grantRuntimePermission(app.packageName, permission, app.user.value)
            else ShizukuSystemApis.revokeRuntimePermission(app.packageName, permission, app.user.value)
        }
        if (granted(context, app, permission) == grant) return true

        val verb = if (grant) "grant" else "revoke"
        shell.ok("pm $verb ${app.shellArgs()} $permission")
        return granted(context, app, permission) == grant
    }

    fun setBucket(app: UserPackage, bucket: StandbyBucket, shell: Shell = ShizukuShell): Boolean {
        shell.ok("am set-standby-bucket ${app.shellArgs()} ${bucket.id}")
        return readBucket(app, shell) == bucket
    }

    fun setBatteryUnrestricted(packageName: String, unrestricted: Boolean, shell: Shell = ShizukuShell): Boolean {
        val sign = if (unrestricted) "+" else "-"
        val ran =
            shell.ok("dumpsys deviceidle whitelist $sign$packageName") ||
                shell.ok("cmd deviceidle whitelist $sign$packageName")
        return ran && isBatteryUnrestricted(packageName, shell) == unrestricted
    }

    /** `am force-stop` without `--user` stops the app in every user, work profile included. */
    fun forceStop(app: UserPackage, shell: Shell = ShizukuShell): Boolean = shell.ok("am force-stop ${app.shellArgs()}")

    fun clearData(app: UserPackage, shell: Shell = ShizukuShell): Boolean = shell.ok("pm clear ${app.shellArgs()}")

    fun setSuspended(app: UserPackage, suspended: Boolean, shell: Shell = ShizukuShell): Boolean =
        setSuspended(setOf(app), suspended, shell).isNotEmpty()

    /**
     * Answers with those that are so now. `pm suspend` exits 0 when Android refuses, so what it prints decides. It is
     * done as the shell, and what an earlier version did as root is undone as root first.
     */
    fun setSuspended(
        apps: Set<UserPackage>,
        suspended: Boolean,
        shell: Shell = ShizukuShell,
    ): Set<UserPackage> {
        val verb = if (suspended) "suspend" else "unsuspend"
        return apps.chunked(SUSPENDED_AT_ONCE).flatMapTo(mutableSetOf()) { some ->
            val commands =
                some.withIndex().joinToString("; ") { (i, app) -> "echo $SUSPEND_MARK$i; pm $verb ${app.shellArgs()}" }
            val asRoot = if (suspended) "" else "${ShellUser.IF_ROOT} && { $commands; } >/dev/null 2>&1; "
            suspendedIn(shell.output(asRoot + ShellUser.line(commands)).orEmpty(), suspended).map(some::get)
        }
    }

    /** The numbers of those whose command said that they are as they were to be. */
    internal fun suspendedIn(output: String, suspended: Boolean): List<Int> =
        output
            .split(SUSPEND_MARK)
            .drop(1)
            .filter { it.trim().endsWith("new suspended state: $suspended") }
            .map { it.lineSequence().first().trim().toInt() }

    private const val SUSPENDED_AT_ONCE = 50
    private const val SUSPEND_MARK = "==app "

    /** A suspended app goes on running and starts again at boot, until it is stopped as well. */
    fun freeze(context: Context, app: UserPackage, how: Freeze, shell: Shell = ShizukuShell): Boolean =
        when (how) {
            SUSPEND -> setSuspended(app, true, shell) && forceStop(app, shell)
            DISABLE -> setDisabled(context, app, true, shell)
        }

    /** Undoes both ways of freezing. The app stays stopped until it is opened. */
    fun unfreeze(context: Context, app: UserPackage, shell: Shell = ShizukuShell): Boolean {
        val isUnsuspended = setSuspended(app, false, shell)
        val isEnabled = InstalledPackages.one(context, app, 0)?.applicationInfo?.enabled ?: return false
        return isUnsuspended && (isEnabled || setDisabled(context, app, false, shell))
    }

    /** Checked against the package manager's state in the copy's user, not only the exit code. */
    fun setDisabled(context: Context, app: UserPackage, disabled: Boolean, shell: Shell = ShizukuShell): Boolean {
        val verb = if (disabled) "disable-user" else "enable"
        shell.ok("pm $verb ${app.shellArgs()}")
        val now = InstalledPackages.one(context, app, 0)?.applicationInfo?.enabled ?: return false
        return now != disabled
    }

    /** That user's copy only; the others stay installed. */
    fun uninstallForUser(
        context: Context,
        app: UserPackage,
        keepsData: Boolean,
        shell: Shell = ShizukuShell,
        find: (UserPackage) -> Result<PackageInfo?> = { InstalledPackages.query(context, it, 0) },
    ): AppChange {
        val keep = if (keepsData) "-k " else ""
        val said = shell.output("pm uninstall $keep${app.shellArgs()}")
        val refusal = refusalIn(said)
        val left =
            find(app).getOrElse {
                // The server may have gone after it did this.
                return if (said?.trim() == UNINSTALLED) Done else AppChange.Refused(refusal)
            } ?: return Done
        val isSystemApp = (left.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM != 0
        return if (isSystemApp) removeThroughInstaller(context, app, keepsData, refusal) else AppChange.Refused(refusal)
    }

    /** Not asked for where only data is left: some Androids mark such an app as installed, without its code. */
    fun restoreSystemApp(context: Context, app: UserPackage, shell: Shell = ShizukuShell): Boolean {
        val record = InstalledPackages.one(context, app, PackageManager.MATCH_UNINSTALLED_PACKAGES)
        if (presenceOf(record?.applicationInfo) == Presence.DATA_ONLY) return false
        shell.ok("pm install-existing ${app.shellArgs()}")
        return InstalledPackages.one(context, app, 0) != null
    }
}
