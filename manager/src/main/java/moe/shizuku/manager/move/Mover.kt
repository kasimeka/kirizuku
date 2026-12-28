package moe.shizuku.manager.move

import android.app.Activity
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Process
import android.provider.Settings
import androidx.core.content.edit
import androidx.core.content.pm.PermissionInfoCompat
import java.io.File
import java.security.MessageDigest
import kotlin.coroutines.resume
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.UpdateEvent
import moe.shizuku.manager.settings.AppBackup
import moe.shizuku.manager.settings.RestoreActivity
import moe.shizuku.manager.settings.RestoreAnswer
import moe.shizuku.manager.settings.askToUninstall
import moe.shizuku.manager.settings.hasSameSigner
import moe.shizuku.manager.settings.isSignedLike
import moe.shizuku.manager.storage.Area
import moe.shizuku.manager.storage.Destination
import moe.shizuku.manager.storage.Keeping
import moe.shizuku.manager.storage.KeyRule
import moe.shizuku.manager.storage.StoredPreferences
import moe.shizuku.manager.storage.open
import moe.shizuku.manager.utils.SettingsHelper
import moe.shizuku.manager.utils.ShizukuShell
import moe.shizuku.manager.utils.UpdateHelper
import moe.shizuku.manager.utils.UserHandleCompat
import moe.shizuku.manager.utils.guardedScope
import moe.shizuku.manager.utils.installPackage
import rikka.shizuku.Shizuku

internal val STORED_MOVE = StoredPreferences("move", Area.CREDENTIAL, listOf(KeyRule.Every(Keeping.MOMENTARY)))

private const val KEY_MOVE = "move"

/** Every special access of this app that is an app op rather than a permission. */
private val OPS =
    mapOf(
        "REQUEST_INSTALL_PACKAGES" to "android:request_install_packages",
        "SCHEDULE_EXACT_ALARM" to "android:schedule_exact_alarm",
        "GET_USAGE_STATS" to AppOpsManager.OPSTR_GET_USAGE_STATS,
    )

/** Does the work of each [MoveStep], and is the only one that changes the saved [Move]. */
internal object Mover {
    private val context: Context
        get() = ShizukuApplication.appContext

    private val preferences by lazy { STORED_MOVE.open(context) }
    private val scope = guardedScope()
    private val steps = OneStep(scope, lock = this, onEnd = ::send)

    private val _move by lazy { MutableStateFlow(saved()) }
    val move: StateFlow<Move?>
        get() = _move.asStateFlow()

    private fun saved(): Move? =
        preferences.getString(KEY_MOVE, null)?.let {
            try {
                Json.decodeFromString<Move>(it)
            } catch (_: SerializationException) {
                null
            }
        }

    @Synchronized
    fun offer(app: NewApp) {
        _move.value = moveFor(_move.value, app)
    }

    @Synchronized
    fun send(event: MoveEvent) {
        val now = _move.value ?: return
        val next = now.stage.after(event) ?: return
        val moved = now.copy(stage = next)
        // Saved before anything acts on it, so that a restart goes on from here.
        preferences.edit(commit = true) { putString(KEY_MOVE, Json.encodeToString(moved)) }
        _move.value = moved
        Log.event(UpdateEvent(if (next is MoveStage.Failed) MOVE_STEP_FAILED else MOVE_STEP_BEGUN, move = next.step))
    }

    /** Starts what the present step needs, unless it is under way. The step of handing over is the activity's. */
    @Synchronized
    fun work() {
        val now = _move.value ?: return
        if (now.stage !is MoveStage.Doing) return
        val step =
            when (now.stage.step) {
                DOWNLOADING -> suspend { download(now.app) }
                INSTALLING -> suspend { install(now.app) }
                SETTING_UP -> suspend { setUp(now.app) }
                OFFERED,
                HANDING_OVER,
                CONFIRMED,
                REMOVING -> return
            }
        steps.begin(step)
    }

    private suspend fun download(app: NewApp): MoveEvent =
        if (UpdateHelper.fetch(app.release()) == null) MoveEvent.Stopped(MoveProblem.NotDownloaded)
        else MoveEvent.Downloaded

    private suspend fun install(app: NewApp): MoveEvent {
        val apk = File(context.cacheDir, app.apkName)
        return when {
            isInstalled(app) -> MoveEvent.Installed
            !apk.isFile -> MoveEvent.ApkGone
            !isTheOne(apk, app) -> {
                apk.delete()
                MoveEvent.Stopped(MoveProblem.WrongApk)
            }
            UpdateHelper.installWithShizuku(apk) -> MoveEvent.Installed
            else -> {
                val message = askToInstall(apk)
                if (isInstalled(app)) MoveEvent.Installed else MoveEvent.Stopped(MoveProblem.NotInstalled(message))
            }
        }
    }

    private fun isInstalled(app: NewApp): Boolean =
        context.hasSameSigner(app.packageName) &&
            context.packageManager.getPackageInfo(app.packageName, 0).versionName == app.versionName

    private fun isTheOne(apk: File, app: NewApp): Boolean {
        val info = context.packageManager.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES)
        return info?.packageName == app.packageName && context.isSignedLike(info) && apk.sha256() == app.sha256
    }

    private suspend fun askToInstall(apk: File): String? = suspendCancellableCoroutine { waiting ->
        context.installPackage(apk) { _, message -> if (waiting.isActive) waiting.resume(message) }
    }

    /**
     * The question to the new app, which reads the backup from this one and answers with what it restored. Null when it
     * is gone, and the move goes on from there.
     */
    fun handover(): Intent? {
        val app = _move.value?.app?.takeIf(::isStillThere) ?: return null
        return Intent()
            .setClassName(app.packageName, RestoreActivity::class.java.name)
            .setDataAndType(HandoverProvider.uri(context), AppBackup.MIME_TYPE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun isStillThere(app: NewApp): Boolean =
        context.hasSameSigner(app.packageName).also { if (!it) send(MoveEvent.AppGone) }

    fun answered(answer: RestoreAnswer?) {
        val move = _move.value ?: return
        // It died before answering, or was never opened.
        val event =
            when (answer) {
                null -> MoveEvent.Stopped(MoveProblem.NoAnswer)
                is RestoreAnswer.Refused -> MoveEvent.Stopped(MoveProblem.Refused(answer.why))
                is RestoreAnswer.Restored ->
                    MoveEvent.Restored(
                        AppBackup.carried(context, Destination.SAME_SIGNER) -
                            (answer.receipt.restored - answer.receipt.failed)
                    )
            }
        if (move.stage.step == HANDING_OVER) send(event)
    }

    /** What it cannot do, the new app asks for by itself. */
    private fun setUp(app: NewApp): MoveEvent {
        if (Shizuku.pingBinder()) {
            setUpCommands(context.packageName, app.packageName, UserHandleCompat.myUserId(), ownAccess())
                .filterNot(ShizukuShell::ok)
                .forEach { _ -> Log.event(UpdateEvent(MOVE_ACCESS_NOT_GIVEN)) }
        }
        return MoveEvent.SetUp
    }

    private fun ownAccess(): OwnAccess {
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        return OwnAccess(
            permissions = info.grantedOnRequest(),
            ops =
                OPS.filterValues { op ->
                        appOps.checkOpNoThrow(op, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
                    }
                    .keys
                    .toList(),
            runsInBackground = SettingsHelper.isIgnoringBatteryOptimizations(context),
            accessibilityServices =
                Settings.Secure.getString(
                        context.contentResolver,
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    )
                    .orEmpty(),
        )
    }

    /** Those that Android gives when the user or the shell says so, rather than with the installation. */
    private fun PackageInfo.grantedOnRequest(): List<String> {
        val flags = requestedPermissionsFlags ?: return emptyList()
        return requestedPermissions.orEmpty().filterIndexed { index, name ->
            flags[index] and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0 && isGivenOnRequest(name)
        }
    }

    private fun isGivenOnRequest(permission: String): Boolean =
        try {
            val info = context.packageManager.getPermissionInfo(permission, 0)
            // Shizuku's own is declared by this app, and goes with it.
            info.packageName != context.packageName &&
                (PermissionInfoCompat.getProtection(info) == PermissionInfo.PROTECTION_DANGEROUS ||
                    PermissionInfoCompat.getProtectionFlags(info) and PermissionInfo.PROTECTION_FLAG_DEVELOPMENT != 0)
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }

    /** The new app is opened first, so that its screen is there when this one goes. */
    fun finishIn(activity: Activity) {
        if (_move.value?.app?.let(::isStillThere) != true) return
        send(MoveEvent.RemovalStarted)
        val app = beingFinished() ?: return
        activity.startActivity(
            Intent(Intent.ACTION_MAIN)
                .setClassName(app.packageName, MainActivity::class.java.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        scope.launch {
            val _ = removeThisApp(activity, app)
        }
    }

    /** The user asks for it, so without Shizuku Android asks them. */
    fun remove(activity: Activity) {
        val app = beingFinished()?.takeIf(::isStillThere) ?: return
        scope.launch {
            if (!removeThisApp(activity, app)) activity.askToUninstall(activity.packageName)
        }
    }

    private fun beingFinished(): NewApp? = _move.value?.takeIf { it.stage == MoveStage.Doing(REMOVING) }?.app

    private fun removeThisApp(context: Context, app: NewApp): Boolean =
        ShizukuShell.ok(
            removalCommand(
                context.packageName,
                app.packageName,
                UserHandleCompat.myUserId(),
                MainActivity::class.java.name,
            )
        )
}

internal fun NewApp.release(): UpdateHelper.Release =
    UpdateHelper.Release(
        version = requireNotNull(UpdateHelper.Version.parse(versionName)),
        filename = apkName,
        url = url,
        digest = "sha256:$sha256",
        pageUrl = "",
        changes = emptyList(),
        sizeBytes = sizeBytes,
    )

internal fun File.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        generateSequence { input.read(buffer).takeIf { it >= 0 } }.forEach { digest.update(buffer, 0, it) }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
