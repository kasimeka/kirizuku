package moe.shizuku.manager.manage

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.IntentSender
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.VersionedPackage
import android.os.Build
import android.os.IBinder
import android.os.ServiceManager
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import java.lang.reflect.InvocationTargetException
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import moe.shizuku.manager.users.InstalledPackages
import moe.shizuku.manager.users.UserPackage
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.ShizukuBinderWrapper

/** From `Failure [DELETE_FAILED_DEVICE_POLICY_MANAGER]`. */
internal fun refusalIn(output: String?): String? =
    output?.substringAfter("Failure [", "")?.substringBeforeLast(']', "")?.ifBlank { null }

/**
 * Since Android 17 `pm uninstall` leaves system apps to root. The package installer, which `pm` itself asks, still
 * takes the request from the shell when it says that a system app is meant. [refusal] is the reason `pm` gave, which is
 * the answer where the installer cannot be asked or gives none.
 */
internal fun removeThroughInstaller(
    context: Context,
    app: UserPackage,
    keepsData: Boolean,
    refusal: String?,
): AppChange =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) askInstaller(context, app, keepsData).orBecause(refusal)
    else AppChange.Refused(refusal)

/** [refusal] is the reason where there is none of its own. */
internal fun AppChange.orBecause(refusal: String?): AppChange =
    if (this is AppChange.Refused && reason == null) AppChange.Refused(refusal) else this

/** Where the answer does not come, the app's absence is one. */
internal fun unanswered(found: Result<PackageInfo?>): AppChange =
    if (found.isSuccess && found.getOrNull() == null) AppChange.Done else AppChange.Refused(reason = null)

/** `PackageManager.DELETE_KEEP_DATA` and `DELETE_SYSTEM_APP`, which the SDK hides. */
private const val KEEP_DATA = 1
private const val SYSTEM_APP = 4

private const val SHELL_PACKAGE = "com.android.shell"

private const val ANSWER_MS_MAX = 30_000L

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Suppress("TooGenericExceptionCaught") // A binder call rethrows whatever Android threw, and reflection adds its own.
private fun askInstaller(context: Context, app: UserPackage, keepsData: Boolean): AppChange {
    val answers = ArrayBlockingQueue<AppChange>(1)
    val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val _ = answers.offer(intent.uninstallResult())
            }
        }
    val action = "${context.packageName}.UNINSTALLED.${UUID.randomUUID()}"
    val _ = ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
    return try {
        // Mutable, as Android puts its answer into it.
        val intent = Intent(action).setPackage(context.packageName)
        val flags = PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_ONE_SHOT
        val answer = PendingIntent.getBroadcast(context, 0, intent, flags).intentSender
        val _ =
            HiddenApiBypass.getDeclaredMethod(
                    Class.forName("android.content.pm.IPackageInstaller"),
                    "uninstall",
                    VersionedPackage::class.java,
                    String::class.java,
                    Int::class.java,
                    IntentSender::class.java,
                    Int::class.java,
                )
                .invoke(
                    installerAsServer(),
                    VersionedPackage(app.packageName, PackageManager.VERSION_CODE_HIGHEST),
                    SHELL_PACKAGE,
                    if (keepsData) SYSTEM_APP or KEEP_DATA else SYSTEM_APP,
                    answer,
                    app.user.value,
                )
        answers.poll(ANSWER_MS_MAX, TimeUnit.MILLISECONDS)
            ?: unanswered(InstalledPackages.query(context, app, flags = 0))
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw e
    } catch (e: InvocationTargetException) {
        AppChange.Refused(e.cause?.message)
    } catch (_: ReflectiveOperationException) {
        // This Android has no such call, which says nothing of the app.
        AppChange.Refused(reason = null)
    } catch (e: Exception) {
        AppChange.Refused((e.cause ?: e).message)
    } finally {
        context.unregisterReceiver(receiver)
    }
}

private fun installerAsServer(): Any {
    val packages = ShizukuBinderWrapper(ServiceManager.getService("package"))
    val service = asInterface("android.content.pm.IPackageManager", packages)
    val installer =
        HiddenApiBypass.invoke(Class.forName("android.content.pm.IPackageManager"), service, "getPackageInstaller")
    val binder = HiddenApiBypass.invoke(Class.forName("android.os.IInterface"), installer, "asBinder") as IBinder
    return asInterface("android.content.pm.IPackageInstaller", ShizukuBinderWrapper(binder))
}

private fun asInterface(name: String, binder: IBinder): Any =
    requireNotNull(HiddenApiBypass.invoke(Class.forName("$name\$Stub"), null, "asInterface", binder)) { "no $name" }

internal fun Intent.uninstallResult(): AppChange =
    if (
        getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE) == PackageInstaller.STATUS_SUCCESS
    ) {
        AppChange.Done
    } else {
        AppChange.Refused(getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
    }
