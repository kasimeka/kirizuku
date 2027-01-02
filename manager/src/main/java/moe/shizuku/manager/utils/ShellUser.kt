package moe.shizuku.manager.utils

import android.system.Os
import moe.shizuku.manager.BuildConfig

/**
 * Runs a command as the shell's user, also where Shizuku runs as root. Android remembers who suspended an app, and
 * nobody else can undo it, while Shizuku may be root today and the shell tomorrow.
 */
object ShellUser {
    private const val SHELL_ID = 2000
    private const val SH = "/system/bin/sh"
    const val IF_ROOT = "[ \"$(id -u)\" = 0 ]"

    /** [command] as the shell's user, or as it is when that is who runs it. */
    fun line(command: String): String {
        val apk = "$(pm path ${BuildConfig.APPLICATION_ID} | head -n 1 | cut -d : -f 2)"
        val main = ShellUser::class.java.name
        return "if $IF_ROOT; then CLASSPATH=\"$apk\" /system/bin/app_process /system/bin $main ${shellQuote(command)}; " +
            "else $command; fi"
    }

    @JvmStatic
    @Suppress("DEPRECATION") // They change one thread alone, and that is the one that goes on.
    fun main(args: Array<String>) {
        if (Os.getuid() == 0) {
            Os.setgid(SHELL_ID)
            Os.setuid(SHELL_ID)
        }
        Os.execv(SH, arrayOf(SH, "-c", args.single()))
    }
}
