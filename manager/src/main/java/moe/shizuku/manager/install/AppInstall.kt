package moe.shizuku.manager.install

import android.os.Build
import android.os.ParcelFileDescriptor
import java.io.InputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.files.FileOperations
import moe.shizuku.manager.files.PrivilegedFiles
import moe.shizuku.manager.module.shellQuote
import moe.shizuku.manager.utils.Diag

/**
 * Installs through `pm` as the shell, for the flags a phone cannot otherwise reach. Splits run `install-create`,
 * `install-write` per split and `install-commit` as one script, so the session id never leaves the shell.
 */
object AppInstall {

    private const val TAG = "AppInstall"

    private const val ShellWorkspace = "/data/local/tmp"

    private const val CODE = "code="

    /** Zip entries read before an unnamed file is treated as a plain apk. */
    private const val MAX_PROBE_ENTRIES = 256

    private const val MAX_HEADLINE_CHARS = 200

    /** Defaults: replace only. */
    data class Options(
        val replace: Boolean = true,
        val downgrade: Boolean = false,
        val grantAll: Boolean = false,
        val allowTest: Boolean = false,
        val keepRunning: Boolean = false,
        val skipVerification: Boolean = false,
        val bypassLowTargetSdk: Boolean = false,
        /** `current`, `all`, or a user id. */
        val user: String = "current",
        /** 0 auto, 1 internal, 2 the shared storage. */
        val location: Int = 0,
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
            try {
                val work = "$ShellWorkspace/install-${System.currentTimeMillis()}"
                val apks =
                    if (isContainer(target)) {
                        unpackInto(target, work, onOutput)
                    } else {
                        listOf(target)
                    }
                if (apks.isEmpty()) return@withContext Outcome.Failed("no apk in ${name(target)}")

                // The platform's refusal ("failed to extract native libraries") names the symptom, not the cause.
                apks.forEach { apk ->
                    damage(apk)?.let { reason ->
                        val message = "${name(apk)} cannot be read: $reason"
                        Diag.warn(TAG, message)
                        return@withContext Outcome.Failed(message)
                    }
                }

                Diag.info(TAG, "installing ${name(target)}: ${flags(options).joinToString(" ")}")

                val script =
                    if (apks.size == 1) {
                        single(apks.first(), options, work)
                    } else {
                        session(apks, options, work, onOutput)
                    }

                val output = PrivilegedFiles.exec(script)
                onOutput(output)
                // Some releases print "Failure..." and still exit zero.
                val refusal = output.lineSequence().firstOrNull { it.trimStart().startsWith("Failure") }
                if (refusal != null) {
                    Diag.warn(TAG, "${name(target)} was refused: ${refusal.trim()}")
                    Outcome.Failed(refusal.trim().removePrefix("Failure").trim().trim('[', ']'), flags(options))
                } else {
                    Diag.info(TAG, "installed ${name(target)}: ${headline(output)}")
                    Outcome.Done(flags(options))
                }
            } catch (t: Exception) {
                Diag.warn(TAG, "installing ${name(target)} failed", t)
                Outcome.Failed(t.message ?: "the install failed")
            }
        }

    private fun headline(output: String): String =
        output.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.take(MAX_HEADLINE_CHARS) ?: "no output"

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
     * Copied into the shell's directory first: from shared storage the install is refused or its native libraries fail
     * to extract. No `-S`: with a path `pm` reads the size itself.
     */
    private fun single(apk: String, options: Options, work: String): String {
        // Already staged: not copied onto itself, and its caller removes it.
        val staged = apk.startsWith("$ShellWorkspace/")
        val source = if (staged) apk else "$work/${name(apk)}"

        return buildString {
            appendLine("W=${shellQuote(work)}")
            appendLine("rm -rf \"\$W\"")
            appendLine("mkdir -p \"\$W\" || { echo 'Failure: no working directory under $ShellWorkspace'; exit 1; }")
            if (!staged) {
                appendLine(
                    "cp ${shellQuote(apk)} \"\$W\"/ || { echo 'Failure: could not copy the package'; rm -rf \"\$W\"; exit 1; }"
                )
            }
            appendLine("pm install ${flags(options).joinToString(" ")} ${shellQuote(source)}")
            appendLine("rc=\$?")
            appendLine("rm -rf \"\$W\"")
            appendLine("exit \$rc")
        }
    }

    /** One script, `sed` for the session id; an uncommitted session is cleaned up by the platform. */
    private fun session(
        apks: List<String>,
        options: Options,
        work: String,
        onOutput: (String) -> Unit,
    ): String {
        val sizes = apks.map { it to sizeOf(it) }
        val total = sizes.sumOf { it.second }
        val flagLine = flags(options).joinToString(" ")

        return buildString {
                appendLine("W=${shellQuote(work)}")
                appendLine("S=\$(pm install-create $flagLine -S $total | sed -n 's/.*\\[\\([0-9]*\\)\\].*/\\1/p')")
                appendLine(
                    "if [ -z \"\$S\" ]; then echo 'Failure: could not open an install session'; rm -rf \"\$W\"; exit 1; fi"
                )
                sizes.forEach { (path, size) ->
                    appendLine("pm install-write -S $size \$S ${shellQuote(name(path))} ${shellQuote(path)}")
                }
                appendLine("pm install-commit \$S")
                appendLine("rc=\$?")
                appendLine("rm -rf \"\$W\"")
                appendLine("exit \$rc")
            }
            .also { onOutput("installing ${apks.size} apks as one package\n") }
    }

    private fun flags(options: Options): List<String> =
        switches(
            options.replace to "-r",
            options.downgrade to "-d",
            options.grantAll to "-g",
            options.allowTest to "-t",
            options.keepRunning to "--dont-kill",
            options.skipVerification to "--skip-verification",
            // An unknown flag makes `pm` refuse the whole install.
            (options.bypassLowTargetSdk && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) to
                "--bypass-low-target-sdk-block",
        ) +
            listOf("--user", options.user) +
            valued("--install-location", options.location.takeIf { it in 1..2 }?.toString()) +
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
        value?.takeIf { it.isNotEmpty() }?.let { listOf(flag, it) }.orEmpty()

    /** Written through [PrivilegedFiles], so it has the shell's permissions; the caller removes it. */
    suspend fun stage(source: InputStream, name: String): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                    val target = "$ShellWorkspace/${name.ifBlank { "package.apk" }}"

                    ParcelFileDescriptor.AutoCloseOutputStream(PrivilegedFiles.openWrite(target)).use { sink ->
                        source.copyTo(sink)
                    }

                    target
                }
                .getOrNull()
        }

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
