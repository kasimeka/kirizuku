// app_process runs this class by name (proguard-rules.pro keeps it), so the class is `kish`.
// A command-line tool: its stderr, stack traces included, is what the person at the terminal reads, not a log.
@file:JvmName("kish")
@file:Suppress("DirectLogging", "PrintStackTrace")

import android.app.ActivityOptions
import android.app.BroadcastOptions
import android.app.IActivityManager
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ServiceManager
import android.system.Os
import java.io.File
import java.io.IOException
import java.util.Locale
import kirizuku.kish.Kish
import kirizuku.kish.KishLibrary
import kotlin.system.exitProcess
import rikka.hidden.compat.PackageManagerApis
import rikka.shizuku.Delivery
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuPermission
import stub.dalvik.system.VMRuntimeHidden

/*
 * kish, run out of the manager's own APK by app_process as the terminal app's uid: started by kish.dex (the
 * kish-loader module), which found the APK, or straight from the APK on the class path where pm path works (adb). It
 * asks the manager for the server's binder, makes sure the terminal app may use it, and runs the remote shell.
 */

/** How long the manager has to answer the broadcast before the activity is asked as well. */
private const val ACTIVITY_FALLBACK_MILLIS = 1_500L

/** How long the manager has to answer at all. */
private const val ANSWER_TIMEOUT_MILLIS = 5_000L

private const val REQUEST_BINDER = "rikka.shizuku.intent.action.REQUEST_BINDER"
private const val ANSWER = 1
private const val PERMISSION_REQUEST_CODE = 0
private const val PER_USER_RANGE = 100_000

// app_process gives no main looper, and the client library posts its callbacks to it.
@Suppress("DEPRECATION")
fun main(args: Array<String>) {
    val callingPackage = callingPackage()
    if (Looper.getMainLooper() == null) Looper.prepareMainLooper()
    KishClient(args, callingPackage, Handler(Looper.getMainLooper())).run()
}

/**
 * One kish run, from asking the manager for the binder to the shell's exit. Its members, and the file's functions they
 * call, are not private: the binder and the callbacks call them, which private ones would need synthetic accessors for.
 */
private class KishClient(
    private val args: Array<String>,
    private val callingPackage: String,
    private val handler: Handler,
) {
    /**
     * How far the run got. Only read and written on the main looper, where the answer, the fallback and the binder
     * listener all run.
     */
    enum class Phase {
        WAITING,
        ANSWERED,
        STARTED,
    }

    var phase: Phase = WAITING

    private val answer =
        object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (code != ANSWER) return false
                val binder =
                    data.readStrongBinder() ?: abort("kish: the manager answered, but its server is not running")
                val _ = handler.post { onBinderReceived(binder) }
                return true
            }
        }

    fun run() {
        try {
            requestBinder()
        } catch (
            // Whatever asking throws, the person at the terminal is told.
            @Suppress("TooGenericExceptionCaught") tr: Throwable) {
            tr.printStackTrace(System.err)
            abort("kish: could not ask ${managerPackage()} for the server")
        }
        // Cleared once the shell starts or the user is asked: every step before either waits on another process.
        val _ =
            handler.postDelayed(
                {
                    abort(
                        String.format(
                            Locale.ROOT,
                            "kish: %s did not answer in %d s. It may not be installed under that name (set " +
                                "KISH_MANAGER_ID for a hidden copy), or the system is holding back its " +
                                "broadcasts to it: allow both it and %s to run in the background.",
                            managerPackage(),
                            ANSWER_TIMEOUT_MILLIS / 1_000,
                            callingPackage,
                        )
                    )
                },
                ANSWER_TIMEOUT_MILLIS,
            )
        Looper.loop()
    }

    fun requestBinder() {
        val data = Bundle().apply { putBinder("binder", answer) }
        val intent =
            Intent(REQUEST_BINDER)
                .setPackage(managerPackage())
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                .putExtra("data", data)

        val am = IActivityManager.Stub.asInterface(ServiceManager.getService("activity"))
        val userId = Os.getuid() / PER_USER_RANGE
        val broadcastOptions =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle()
            } else {
                null
            }

        val _ =
            am.broadcastIntent(
                null,
                intent,
                null,
                null,
                0,
                null,
                null,
                null,
                -1,
                broadcastOptions,
                true,
                false,
                0,
            )

        // Some OEMs' Android 16 drop a broadcast from app_process to another app without a word; the manager's
        // activity answers the same request when the broadcast went unanswered.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            val _ =
                handler.postDelayed(
                    { if (phase == WAITING) startActivity(am, intent, userId) },
                    ACTIVITY_FALLBACK_MILLIS,
                )
        }
    }

    fun startActivity(am: IActivityManager, request: Intent, userId: Int) {
        try {
            val activity = Intent(request).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
            val activityOptions =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ActivityOptions.makeBasic().setShareIdentityEnabled(true).toBundle()
                } else {
                    null
                }
            val _ =
                am.startActivityAsUser(
                    null,
                    callingPackage,
                    activity,
                    null,
                    null,
                    null,
                    0,
                    0,
                    null,
                    activityOptions,
                    userId,
                )
        } catch (
            // The broadcast may still be answered; the person at the terminal sees why the fallback failed.
            @Suppress("TooGenericExceptionCaught") tr: Throwable) {
            tr.printStackTrace(System.err)
        }
    }

    fun onBinderReceived(binder: IBinder) {
        // The broadcast and the fallback can both be answered when the first is merely slow: the first answer is the
        // one that counts, or the shell would start twice.
        if (phase != WAITING) return
        phase = ANSWERED

        try {
            val libraries =
                System.getProperty("kish.libs")?.let(::File)
                    ?: File(apk().parentFile, "lib/" + VMRuntimeHidden.getRuntime().vmInstructionSet())
            KishLibrary.load(libraries.path)
        } catch (
            // Whatever loading throws, the person at the terminal is told.
            @Suppress("TooGenericExceptionCaught") tr: Throwable) {
            tr.printStackTrace(System.err)
            abort("kish: could not load libkish from ${apk().parent}")
        }

        // Added before the attach: the server answers it on another thread, and an answer that came between the two
        // would be missed.
        Shizuku.addBinderReceivedListener({ withPermission { startShell(binder) } }, Delivery.FutureOnly, handler)
        Shizuku.onBinderReceived(binder, callingPackage)
    }

    /** On the main looper; the shell runs on a thread of its own, since the server's answers come here. */
    fun startShell(binder: IBinder) {
        if (phase == STARTED) return
        phase = STARTED
        handler.removeCallbacksAndMessages(null)
        Thread(
                {
                    try {
                        exitProcess(Kish.run(args, binder))
                    } catch (
                        // Whatever the shell throws, the person at the terminal is told.
                        @Suppress("TooGenericExceptionCaught") tr: Throwable) {
                        tr.printStackTrace(System.err)
                        abort("kish: the shell failed")
                    }
                },
                "kish",
            )
            .start()
    }

    fun withPermission(granted: () -> Unit) {
        when {
            ShizukuPermission.check() == Allowed -> granted()
            ShizukuPermission.shouldShowRationale() ->
                abort("kish: $callingPackage was denied; allow it in the manager's app list")
            else -> {
                // The user answers in their own time: the timeout is for the processes, not for them.
                handler.removeCallbacksAndMessages(null)
                ShizukuPermission.addResultListener(
                    { _, grant -> if (grant == Allowed) granted() else abort("kish: permission denied") },
                    handler,
                )
                ShizukuPermission.request(PERMISSION_REQUEST_CODE)
            }
        }
    }
}

/** The terminal app this runs as: the uid's only package, or the one KISH_APPLICATION_ID names. */
private fun callingPackage(): String {
    val packages = PackageManagerApis.getPackagesForUidNoThrow(Os.getuid())
    if (packages.isEmpty()) abort("kish: uid ${Os.getuid()} is no app's; run kish from a terminal app")
    if (packages.size == 1) return packages[0]
    val named = firstNonEmpty(System.getenv("KISH_APPLICATION_ID"), System.getenv("RISH_APPLICATION_ID"))
    if (named == null || named !in packages) {
        abort("kish: uid ${Os.getuid()} has several packages $packages; set KISH_APPLICATION_ID to the terminal app's")
    }
    return named
}

/**
 * The manager to ask: KISH_MANAGER_ID (or rish's MANAGER_APPLICATION_ID), else the package whose APK this runs from
 * (its /data/app/.../<package>-<suffix>/base.apk folder), which a hidden copy is renamed to as well.
 */
internal fun managerPackage(): String =
    firstNonEmpty(System.getenv("KISH_MANAGER_ID"), System.getenv("MANAGER_APPLICATION_ID"))
        ?: apk().parentFile?.name.orEmpty().let { if (it.indexOf('-') > 0) it.substringBefore('-') else it }

/** The installed APK: as kish.dex found it, or the one on the class path, with any links resolved. */
internal fun apk(): File {
    val first =
        System.getProperty("kish.apk")?.let(::File)
            ?: File(System.getProperty("java.class.path").orEmpty().split(File.pathSeparator, limit = 2)[0])
    return try {
        first.canonicalFile
    } catch (_: IOException) {
        first
    }
}

private fun firstNonEmpty(first: String?, second: String?): String? =
    first?.takeIf { it.isNotEmpty() } ?: second?.takeIf { it.isNotEmpty() }

internal fun abort(message: String): Nothing {
    System.err.println(message)
    System.err.flush()
    exitProcess(1)
}
