package moe.shizuku.manager.profiles

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.IntentFilter
import android.content.IntentSender
import android.os.IBinder
import android.os.ServiceManager
import android.system.Os
import java.lang.reflect.InvocationTargetException
import kotlin.system.exitProcess
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.utils.Shell
import moe.shizuku.manager.utils.shellQuote

private const val SHELL_PACKAGE = "com.android.shell"
private const val SHELL_ID = 2000
private const val APP_PROCESS = "/system/bin/app_process"
private const val REFUSED = "refused: "

/** What the tool was asked and how it answered. */
sealed interface ToolAnswer {
    data class Said(val lines: List<String>) : ToolAnswer

    /** In Android's words, or null when the tool did not run. */
    data class Refused(val why: String?) : ToolAnswer

    companion object {
        fun parse(output: String?): ToolAnswer =
            output?.trim()?.lines()?.let { lines ->
                // The system may print something of its own before the answer.
                val last = lines.last()
                if (last.startsWith(REFUSED)) Refused(last.removePrefix(REFUSED)) else Said(lines)
            } ?: Refused(null)
    }
}

/**
 * Calls that Android takes only from the shell itself: a rule between two users belongs to the app that made it, and
 * the call has to come from that app's uid. So this runs out of the manager's own APK in a process of the shell's, and
 * a server that runs as root has to become the shell user first.
 */
@SuppressLint("PrivateApi") // app_process holds nothing back from what it runs.
@Suppress("DirectLogging") // Its output is its answer.
object ProfileTool {
    /** Blocking. */
    fun run(shell: Shell, args: List<String>): ToolAnswer {
        val apk = ShizukuApplication.appContext.applicationInfo.sourceDir
        val line = (listOf(ProfileTool::class.java.name) + args).joinToString(" ", transform = ::shellQuote)
        return ToolAnswer.parse(shell.output("CLASSPATH=${shellQuote(apk)} $APP_PROCESS /system/bin $line 2>/dev/null"))
    }

    @JvmStatic
    fun main(args: Array<String>) {
        if (Os.getuid() == 0) becomeShell(args)
        println(runCatching { answer(args.toList()) }.getOrElse { REFUSED + reasonOf(it) })
        exitProcess(0)
    }

    /** A process is known to Android by whom it was when it started, so it starts again. */
    @Suppress("DEPRECATION") // They change one thread alone, and that is the one that goes on.
    private fun becomeShell(args: Array<String>) {
        Os.setgid(SHELL_ID)
        Os.setuid(SHELL_ID)
        Os.execv(APP_PROCESS, arrayOf(APP_PROCESS, "/system/bin", ProfileTool::class.java.name) + args)
    }

    private fun answer(args: List<String>): String =
        when (args.first()) {
            RULES -> {
                setRules(UserId(args[1].toInt()), args.drop(2).map(CrossingRule::parse))
                DONE
            }
            QUIET -> setPaused(UserId(args[1].toInt()), args[2].toBooleanStrict()).toString()
            DESCRIBE -> args.drop(1).joinToString("\n") { describe(it.toInt()) }
            else -> error("no such call")
        }

    private fun setRules(source: UserId, rules: List<CrossingRule>) {
        val packages = service("package", "android.content.pm.IPackageManager")
        packages.call("clearCrossProfileIntentFilters", source.value, SHELL_PACKAGE)
        for (rule in rules) {
            check(rule.source == source) { "$rule does not start in user ${source.value}" }
            for (filter in rule.kind.filters()) {
                packages.call(
                    "addCrossProfileIntentFilter",
                    filter,
                    SHELL_PACKAGE,
                    source.value,
                    rule.target.value,
                    0,
                )
            }
        }
    }

    private fun Crossing.filters(): List<IntentFilter> = shapes.map { shape ->
        IntentFilter(shape.action).apply {
            addCategory("android.intent.category.DEFAULT")
            shape.categories.forEach(::addCategory)
            shape.types.forEach(::addDataType)
            shape.schemes.forEach(::addDataScheme)
        }
    }

    private fun setPaused(user: UserId, isPaused: Boolean): Boolean =
        Class.forName("android.os.IUserManager")
            .getMethod(
                "requestQuietModeEnabled",
                String::class.java,
                Boolean::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                IntentSender::class.java,
                Int::class.javaPrimitiveType,
            )
            .invoke(service("user", "android.os.IUserManager"), SHELL_PACKAGE, isPaused, user.value, null, 0) as Boolean

    private fun describe(user: Int): String {
        val policy = service("device_policy", "android.app.admin.IDevicePolicyManager")
        val owner =
            runCatching { policy.call("getProfileOwnerAsUser", user) }
                .recover { if (it is NoSuchMethodException) policy.call("getProfileOwner", user) else throw it }
                .getOrThrow() as ComponentName?
        val isBlocked =
            service("user", "android.os.IUserManager").call("hasUserRestriction", "no_debugging_features", user)
        return "$user\t${owner?.packageName.orEmpty()}\t$isBlocked"
    }

    private fun service(name: String, type: String): Any =
        checkNotNull(
            Class.forName("$type\$Stub")
                .getMethod("asInterface", IBinder::class.java)
                .invoke(null, ServiceManager.getService(name))
        )

    /** For arguments that are all there and of exactly the types that the call takes. */
    @Suppress("SpreadOperator") // Reflection takes them one by one.
    private fun Any.call(method: String, vararg args: Any): Any? {
        val types = args.map { it::class.javaPrimitiveType ?: it.javaClass }
        return javaClass.getMethod(method, *types.toTypedArray()).invoke(this, *args)
    }

    private fun reasonOf(error: Throwable): String {
        val cause = (error as? InvocationTargetException)?.targetException ?: error
        return (cause.message ?: cause.javaClass.simpleName).lineSequence().first()
    }

    /** What [RULES] answers. */
    const val DONE = "ok"

    const val RULES = "rules"
    const val QUIET = "quiet"
    const val DESCRIBE = "describe"
}
