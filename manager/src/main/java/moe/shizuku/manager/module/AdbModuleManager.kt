package moe.shizuku.manager.module

import android.content.Context
import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.utils.newShellProcess

private const val READ_BUFFER_BYTES = 8 * 1024

private const val EXIT_POLL_MS = 100L

internal fun destroyProcess(process: Process?): Boolean = process != null && runCatching { process.destroy() }.isSuccess

/** Modules run as shell through Shizuku, exactly as a command typed into the terminal. */
object AdbModuleManager {

    private const val ROOT_DIR = "adb_modules"

    private const val UPDATE_MANIFEST = "update.json"

    private val actions = ConcurrentHashMap<String, Process>()

    /** External files: the shell cannot enter private storage, the fallback where scripts cannot run. */
    private fun modulesRoot(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, ROOT_DIR)

    suspend fun list(context: Context): List<AdbModule> =
        withContext(Dispatchers.IO) { installedModules(modulesRoot(context)) }

    /** Throws [ModuleInstallException] for a zip that is not a module this app will unpack. */
    suspend fun install(context: Context, uri: Uri): AdbModule =
        withContext(Dispatchers.IO) {
            val stream: InputStream =
                context.contentResolver.openInputStream(uri)
                    ?: throw ModuleInstallException(ModuleInstallProblem.NOT_A_MODULE)

            stream.use { ModulePackage.install(modulesRoot(context), it) }
        }

    suspend fun install(context: Context, bytes: ByteArray, source: String? = null): AdbModule =
        withContext(Dispatchers.IO) {
            ByteArrayInputStream(bytes)
                .use { ModulePackage.install(modulesRoot(context), it) }
                // Lets the catalogue show a repository as installed.
                .also { module -> source?.let { ModuleSettings.setSource(module.id, it) } }
        }

    /** `update.json` holds a URL to the update manifest, not the manifest itself. */
    private fun updateUrl(module: AdbModule): String? =
        File(module.directory, UPDATE_MANIFEST)
            .takeIf { it.isFile }
            .let { file -> file?.let { runCatching { it.readText().trim() }.getOrNull() } }
            ?.takeIf { it.startsWith("http") }

    /** Only a manifest naming a higher version code with a zip counts; anything else is no update. */
    suspend fun checkUpdate(module: AdbModule): ModuleUpdate? =
        updateUrl(module)?.let { ModuleCatalog.updateManifest(it) }?.takeIf { it.isNewerThan(module) }

    fun setEnabled(module: AdbModule, enabled: Boolean): Boolean =
        runCatching {
                val marker = File(module.directory, AdbModule.DISABLE_MARKER)

                if (enabled) {
                    !marker.exists() || marker.delete()
                } else {
                    marker.parentFile?.mkdirs()
                    marker.exists() || marker.createNewFile()
                }
            }
            .getOrDefault(false)

    /** [onOutput] is called one piece at a time, but from either stream's thread. */
    suspend fun runAction(
        module: AdbModule,
        approve: suspend (ModuleCommandRequest) -> Boolean,
        onOutput: (String) -> Unit,
    ): ModuleActionResult {
        val script = module.actionScript ?: return failure("This module has no action script.")
        if (!module.enabled) return failure("The module is switched off.")

        val command =
            moduleScriptCommand(
                module = module,
                script = script,
                mode = ModuleSettings.accessMode,
                trusted = ModuleSettings.isTrusted(module.id),
                background = false,
            )
        if (!approve(ModuleCommandRequest(module, command))) {
            return failure("The command was not approved.")
        }

        val result = runCommand(command, onOutput, moduleId = module.id)
        val _ = runCatching {
            module.lastActionLog.parentFile?.mkdirs()
            module.lastActionLog.writeText(result.combinedOutput)
        }
        return result
    }

    private fun failure(message: String) = ModuleActionResult(-1, "", message)

    /** Kills only the process the app started; the run returns its output so far. False when none is running. */
    fun stopAction(module: AdbModule): Boolean = destroyProcess(actions.remove(module.id))

    /** A page can ask as often as it likes, so each command is shown to the user unless the module is trusted. */
    suspend fun runWebUiCommand(
        module: AdbModule,
        command: String,
        approve: suspend (ModuleCommandRequest) -> Boolean,
        timeoutSeconds: Int,
    ): ModuleActionResult {
        if (
            !ModuleWebUi.canUseShellBridge(
                module,
                ModuleSettings.accessMode,
                ModuleSettings.isTrusted(module.id),
            )
        ) {
            return failure("This module has no shell bridge.")
        }

        if (!ModuleSettings.isTrusted(module.id) && !approve(ModuleCommandRequest(module, command))) {
            return failure("The command was not approved.")
        }

        return runCommand(command, timeoutSeconds = timeoutSeconds)
    }

    /** Filed under [moduleId] while it lives, for [stopAction]; null when nobody is offered a stop. */
    private suspend fun runCommand(
        command: String,
        onOutput: (String) -> Unit = {},
        moduleId: String? = null,
        timeoutSeconds: Int = ModuleRunLimits.SCRIPT_TIMEOUT_SECONDS,
    ): ModuleActionResult =
        withContext(Dispatchers.IO) {
            val process = newShellProcess(command) ?: return@withContext failure("Shizuku is not running.")

            val stdout = StringBuilder()
            val stderr = StringBuilder()

            val reporting = Any()
            val report: (String) -> Unit = { text -> synchronized(reporting) { onOutput(text) } }

            if (moduleId != null) actions[moduleId] = process

            try {
                coroutineScope {
                    // Separately, or a full pipe on one blocks the process while the other is read.
                    val readers =
                        listOf(
                            launch { readCapped(process.inputStream, stdout, report) },
                            launch { readCapped(process.errorStream, stderr, report) },
                        )

                    val exitCode = awaitExit(process, timeoutSeconds * 1000L)
                    if (exitCode == null) {
                        // The format's own exit code for a timeout.
                        val _ = runCatching { process.destroy() }
                        readers.joinAll()
                        ModuleActionResult(ModuleRunLimits.TIMEOUT_EXIT_CODE, stdout.toString(), stderr.toString())
                    } else {
                        readers.joinAll()
                        ModuleActionResult(exitCode, stdout.toString(), stderr.toString())
                    }
                }
            } finally {
                if (moduleId != null) actions.remove(moduleId)
            }
        }

    private suspend fun awaitExit(process: Process, timeoutMillis: Long): Int? {
        val deadline = System.currentTimeMillis() + timeoutMillis

        while (System.currentTimeMillis() < deadline) {
            val exit = runCatching { process.exitValue() }.getOrNull()
            if (exit != null) return exit

            delay(EXIT_POLL_MS)
        }

        return null
    }
}

/**
 * Keeps the first [ModuleRunLimits.MAX_OUTPUT_BYTES] and reports exactly that. Past the cap the stream is drained, or
 * the script blocks on a full pipe. A streaming decoder, since a read can end mid-character.
 */
internal fun readCapped(
    stream: InputStream,
    sink: StringBuilder,
    onChunk: (String) -> Unit = {},
) {
    val bytes = ByteBuffer.allocate(READ_BUFFER_BYTES)
    val chars = CharBuffer.allocate(READ_BUFFER_BYTES)
    val decoder =
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)

    // compact() keeps an unfinished character for the next read; at the end it becomes a replacement character.
    fun emit(endOfInput: Boolean) {
        bytes.flip()
        chars.clear()
        decoder.decode(bytes, chars, endOfInput)
        if (endOfInput) decoder.flush(chars)
        bytes.compact()

        chars.flip()
        if (chars.hasRemaining()) {
            val text = chars.toString()
            sink.append(text)
            onChunk(text)
        }
    }

    val _ = runCatching {
        var total = 0
        val drained = ByteArray(READ_BUFFER_BYTES)

        while (true) {
            val keeping = total < ModuleRunLimits.MAX_OUTPUT_BYTES
            val read =
                if (keeping) {
                    val room = minOf(bytes.remaining(), ModuleRunLimits.MAX_OUTPUT_BYTES - total)
                    stream.read(bytes.array(), bytes.position(), room)
                } else {
                    stream.read(drained)
                }
            if (read <= 0) break

            if (keeping) {
                total += read
                bytes.position(bytes.position() + read)
                emit(endOfInput = false)
            }
        }

        emit(endOfInput = true)
    }
}
