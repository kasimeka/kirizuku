package moe.shizuku.manager.toolbox.install

import android.os.Build
import android.os.ParcelFileDescriptor
import java.io.InputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.files.FileOperations
import moe.shizuku.manager.files.PrivilegedFiles
import moe.shizuku.manager.files.SHELL_TEMPORARY
import moe.shizuku.manager.files.SHELL_USER
import moe.shizuku.manager.files.UserStoragePath
import moe.shizuku.manager.files.leadsThrough
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.InstallEvent
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.utils.shellQuote

/**
 * Installs through `pm` as the shell, for the flags a phone cannot otherwise reach. Splits run `install-create`,
 * `install-write` per split and `install-commit` as one script, so the session id never leaves the shell. The scripts
 * change nothing in the shell's folder, where on a root server a link could lead them out of it: [PrivilegedFiles]
 * does.
 */
object AppInstall {

    private const val ShellWorkspace = SHELL_WORKSPACE
    private const val LEFTOVER_MS_MIN = 24 * 60 * 60 * 1000L

    /** What [stage] and [install] name what they make. */
    private val OWN_LEFTOVERS = Regex("""stage-\d+-.*|install-\d+""")

    private const val CODE = "code="

    /** What a shell takes as it is written. */
    private val PLAIN = Regex("[A-Za-z0-9_.:/=-]+")

    /** Zip entries read before an unnamed file is treated as a plain apk. */
    private const val MAX_PROBE_ENTRIES = 256

    /** Defaults: replace only. */
    data class Options(
        val replace: Boolean = true,
        val grantAll: Boolean = false,
        val allowTest: Boolean = false,
        val keepRunning: Boolean = false,
        val skipVerification: Boolean = false,
        val bypassLowTargetSdk: Boolean = false,
        val user: InstallUser = InstallUser.Current,
        val location: InstallLocation = InstallLocation.Auto,
        val installerPackage: String? = null,
        /** An ephemeral install: no icon in the launcher, gone with the session. */
        val instant: Boolean = false,
        val rollback: Boolean = false,
        val ignoreDexoptProfile: Boolean = false,
        val dexoptFilter: String? = null,
        val referrer: String? = null,
    )

    sealed interface Outcome {
        /** The flags actually used, not the ones ticked: some do not exist on older releases. */
        val flags: List<String>

        data class Done(override val flags: List<String>) : Outcome

        data class Failed(val message: String, override val flags: List<String> = emptyList()) : Outcome
    }

    /** [target] is an apk, or an apks/apkm/xapk. */
    @Suppress("TooGenericExceptionCaught") // Binder calls to the shell can fail any way; a failure is an outcome.
    suspend fun install(
        target: String,
        options: Options,
        onOutput: (String) -> Unit = {},
    ): Outcome =
        withContext(Dispatchers.IO) {
            val work = "$ShellWorkspace/install-${System.currentTimeMillis()}"
            try {
                // The commands below cannot read what only that user's provider hands out.
                val isOther = UserStoragePath.ofOther(target, SHELL_USER) != null
                val source = if (isOther) inShellFolder(target, "$work/source") else target
                val apks =
                    if (isContainer(source)) {
                        unpackInto(source, work, onOutput)
                    } else {
                        listOf(source)
                    }
                if (apks.isEmpty()) return@withContext Outcome.Failed("no apk in ${name(target)}")

                // The platform's refusal ("failed to extract native libraries") names the symptom, not the cause.
                apks.forEach { apk ->
                    damage(apk)?.let { reason ->
                        val message = "${name(apk)} cannot be read: $reason"
                        Log.event(InstallEvent(UNREADABLE))
                        return@withContext Outcome.Failed(message)
                    }
                }

                Log.event(InstallEvent(INSTALLING))

                val script =
                    if (apks.size == 1) {
                        single(inShellFolder(apks.first(), work), options)
                    } else {
                        onOutput("installing ${apks.size} apks as one package\n")
                        session(apks.map { it to sizeOf(it) }, options)
                    }

                val output = PrivilegedFiles.exec(script)
                onOutput(output)
                // Some releases print "Failure..." and still exit zero.
                val refusal = output.lineSequence().firstOrNull { it.trimStart().startsWith("Failure") }
                if (refusal != null) {
                    Log.event(InstallEvent(REFUSED))
                    Outcome.Failed(refusal.trim().removePrefix("Failure").trim().trim('[', ']'), flags(options))
                } else {
                    Log.event(InstallEvent(INSTALLED))
                    Outcome.Done(flags(options))
                }
            } catch (t: Exception) {
                Log.event(InstallEvent(FAILED, error = ErrorClass.of(t)))
                Outcome.Failed(t.message ?: "the install failed")
            } finally {
                val _ = runCatching { PrivilegedFiles.delete(work) }
            }
        }

    /**
     * Why the archive itself is broken, or null (also without `unzip`). `unzip -v` checks the entry headers without
     * decompressing: ~50 ms even for 200 MB.
     */
    private fun damage(path: String): String? {
        val probe =
            runCatching {
                    PrivilegedFiles.exec(
                        "if command -v unzip >/dev/null 2>&1; then " +
                            "unzip -v ${shellQuote(path)} >/dev/null 2>&1; echo code=\$?; else echo code=none; fi"
                    )
                }
                .getOrNull()
                ?.lineSequence()
                ?.lastOrNull { it.startsWith(CODE) }
                ?.removePrefix(CODE)
                ?.trim()

        if (probe == null || probe == "none" || probe == "0") return null

        // Again, keeping only stderr: the complaint.
        val detail =
            runCatching {
                    PrivilegedFiles.exec("unzip -v ${shellQuote(path)} >/dev/null; exit 0")
                }
                .getOrNull()
                ?.lineSequence()
                ?.firstOrNull { it.startsWith("unzip:") || it.contains("Invalid", ignoreCase = true) }
                ?.trim()

        return detail ?: "the archive could not be read (unzip exited with $probe)"
    }

    /**
     * Where `pm` can take [apk] from, a copy in [work] when it is not there yet: from shared storage the install is
     * refused or its native libraries fail to extract.
     */
    private fun inShellFolder(apk: String, work: String): String {
        if (leadsThrough(apk, SHELL_TEMPORARY)) return apk
        val copy = "$work/${name(apk)}"
        ParcelFileDescriptor.AutoCloseInputStream(PrivilegedFiles.openRead(apk)).use { source ->
            ParcelFileDescriptor.AutoCloseOutputStream(PrivilegedFiles.openWrite(copy)).use { sink ->
                source.copyTo(sink)
            }
        }
        return copy
    }

    /** No `-S`: with a path `pm` reads the size itself. */
    internal fun single(apk: String, options: Options): String =
        "pm install ${flags(options).joinToString(" ")} ${shellQuote(apk)}"

    /** One script, `sed` for the session id. [sizes] is in bytes, by the path of each part. */
    internal fun session(sizes: List<Pair<String, Long>>, options: Options): String {
        val total = sizes.sumOf { it.second }
        val flagLine = flags(options).joinToString(" ")

        return buildString {
            appendLine("S=\$(pm install-create $flagLine -S $total | sed -n 's/.*\\[\\([0-9]*\\)\\].*/\\1/p')")
            appendLine("if [ -z \"\$S\" ]; then echo 'Failure: could not open an install session'; exit 1; fi")
            sizes.forEach { (path, size) ->
                appendLine("pm install-write -S $size \$S ${shellQuote(name(path))} ${shellQuote(path)} || {")
                // Android may accept the rest, and the app would then miss a part.
                appendLine("echo 'Failure: a part of the package could not be written'")
                appendLine("pm install-abandon \$S; exit 1; }")
            }
            appendLine("pm install-commit \$S")
        }
    }

    private fun flags(options: Options): List<String> =
        switches(
            options.replace to "-r",
            options.grantAll to "-g",
            options.allowTest to "-t",
            options.keepRunning to "--dont-kill",
            options.skipVerification to "--skip-verification",
            // An unknown flag makes `pm` refuse the whole install.
            (options.bypassLowTargetSdk && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) to
                "--bypass-low-target-sdk-block",
        ) +
            listOf("--user", options.user.pmValue()) +
            valued("--install-location", options.location.pmValue()) +
            valued("-i", options.installerPackage?.trim()) +
            // In the order `pm help` lists them.
            switches(
                options.instant to "--instant",
                options.rollback to "--enable-rollback",
                options.ignoreDexoptProfile to "--ignore-dexopt-profile",
            ) +
            valued("--dexopt-compiler-filter", options.dexoptFilter?.takeIf { it.isNotBlank() }) +
            valued("--referrer", options.referrer?.trim())

    private fun switches(vararg flags: Pair<Boolean, String>): List<String> =
        flags.filter { it.first }.map { it.second }

    private fun valued(flag: String, value: String?): List<String> =
        value?.takeIf { it.isNotEmpty() }?.let { listOf(flag, if (PLAIN.matches(it)) it else shellQuote(it)) }.orEmpty()

    /** Written through [PrivilegedFiles], so it has the shell's permissions. The next one after a day removes it. */
    suspend fun stage(source: InputStream, name: String): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                    val safe = name.substringAfterLast('/').ifBlank { "package.apk" }
                    val target = "$ShellWorkspace/stage-${System.nanoTime()}-$safe"
                    removeLeftovers()

                    ParcelFileDescriptor.AutoCloseOutputStream(PrivilegedFiles.openWrite(target)).use { sink ->
                        source.copyTo(sink)
                    }

                    target
                }
                .getOrNull()
        }

    fun unstage(path: String) {
        val _ = runCatching { PrivilegedFiles.delete(path) }
    }

    /** What the app had no time to remove before it was ended. */
    private fun removeLeftovers() {
        PrivilegedFiles.list(ShellWorkspace)
            .filter { isLeftover(it, System.currentTimeMillis()) }
            .forEach {
                val _ = runCatching { PrivilegedFiles.delete("$ShellWorkspace/${it.name}") }
            }
    }

    internal fun isLeftover(entry: PrivilegedFiles.Entry, nowMs: Long): Boolean =
        OWN_LEFTOVERS.matches(entry.name) && nowMs - entry.modified > LEFTOVER_MS_MIN

    /** APKS, APKM and XAPK are all zips of apks, which `pm` cannot read. */
    private fun isContainer(target: String): Boolean {
        if (listOf(".apks", ".apkm", ".xapk").any { target.endsWith(it, ignoreCase = true) }) {
            return true
        }
        // A picked file's display name may have lost its extension, so anything else is probed.
        if (target.endsWith(".apk", ignoreCase = true)) return false

        return runCatching {
                PrivilegedFiles.openRead(target).use { descriptor ->
                    ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                        ZipInputStream(input).use { zip ->
                            generateSequence { zip.nextEntry }
                                .take(MAX_PROBE_ENTRIES)
                                .any { !it.isDirectory && it.name.endsWith(".apk", ignoreCase = true) }
                        }
                    }
                }
            }
            .getOrDefault(false)
    }

    private suspend fun unpackInto(target: String, into: String, onOutput: (String) -> Unit): List<String> {
        onOutput("unpacking ${name(target)}...\n")
        val unpacked = FileOperations.extract(target, into, onProgress = {}, cancelled = { false })
        if (unpacked is FileOperations.Outcome.Failed) error(unpacked.message)

        val found = ArrayList<String>()
        collectApks(into, found)
        onOutput("found ${found.size} apks\n")
        return found
    }

    private fun collectApks(path: String, into: MutableList<String>) {
        val entries = runCatching { PrivilegedFiles.list(path) }.getOrNull() ?: return
        for (entry in entries) {
            val child = "$path/${entry.name}"
            if (entry.directory) collectApks(child, into)
            else if (entry.name.endsWith(".apk", ignoreCase = true)) into.add(child)
        }
    }

    private fun sizeOf(path: String): Long {
        val parent = path.substringBeforeLast('/', "/")
        return runCatching {
                PrivilegedFiles.list(parent).firstOrNull { it.name == name(path) }?.size ?: 0L
            }
            .getOrDefault(0L)
    }

    private fun name(path: String): String = path.substringAfterLast('/')
}
