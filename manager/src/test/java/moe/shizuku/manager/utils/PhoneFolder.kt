package moe.shizuku.manager.utils

import java.io.Closeable
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertTrue

/** Runs commands in the shell of this machine, where the paths of a phone lead to files of its own. */
class PhoneFolder(private val commands: String = "") : Shell, Closeable {
    private val root: File = createTempDirectory("phone").toFile()

    fun file(path: String): File = root.resolve(path.trimStart('/')).also { it.parentFile?.mkdirs() }

    fun run(command: String): Pair<Int, String> {
        val here = command.replace(PATH) { root.path + it.value }
        val process = ProcessBuilder("sh", "-c", "cd '$root'\n$commands\n$here").redirectErrorStream(true).start()
        val printed = process.inputStream.bufferedReader().readText().replace(root.path, "").trim()
        assertTrue(process.waitFor(TIMEOUT_S, TimeUnit.SECONDS))
        return process.exitValue() to printed
    }

    override fun output(command: String): String? = run(command).second.ifEmpty { null }

    /** Put together as [ShizukuShell] does it, which takes no command that is empty or ends half-way. */
    override fun ok(command: String): Boolean = run("{ $command ; } > /dev/null 2>&1").first == 0

    override fun close() {
        val _ = root.deleteRecursively()
    }

    private companion object {
        const val TIMEOUT_S = 10L
        val PATH = Regex("/(sys|data|proc)/")
    }
}
