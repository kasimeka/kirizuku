package moe.shizuku.manager.toolbox.powerthermal

import java.io.File
import java.io.IOException
import moe.shizuku.manager.utils.Shell

internal sealed interface ModeOutcome {
    data object Applied : ModeOutcome

    /** The commands ran, yet the flags read back as [active]: a ROM without the HAL hint, or one that overrode it. */
    data class NotConfirmed(val active: PowerMode) : ModeOutcome

    data object Unreadable : ModeOutcome
}

internal sealed interface SconfigOutcome {
    data object Applied : SconfigOutcome

    data class NotConfirmed(val read: Int?) : SconfigOutcome

    data object WriteFailed : SconfigOutcome
}

internal fun modeOutcome(requested: PowerMode, read: Telemetry?): ModeOutcome =
    when {
        read == null -> ModeOutcome.Unreadable
        read.activeMode == requested -> ModeOutcome.Applied
        else -> ModeOutcome.NotConfirmed(read.activeMode)
    }

internal fun sconfigOutcome(requested: Int, written: Boolean, read: Telemetry?): SconfigOutcome =
    when {
        !written -> SconfigOutcome.WriteFailed
        read?.sconfig == requested -> SconfigOutcome.Applied
        else -> SconfigOutcome.NotConfirmed(read?.sconfig)
    }

/** The power flags and the thermal readings, through the shell user. Blocking; call off the main thread. */
internal object PowerSystem {

    /** [cpuLines] are the app's own cpufreq reads; without them the shell reads cpufreq too. Null when it can't run. */
    fun read(shell: Shell, cpuLines: String?): Telemetry? =
        shell.output(statusScript(withCpu = cpuLines == null))?.let {
            parseTelemetry(if (cpuLines == null) it else "$it\n$cpuLines")
        }

    /** Each command on its own, ignoring failures as power.sh does; the read-back after says what took. */
    fun applyMode(shell: Shell, mode: PowerMode) {
        mode.commands.forEach { shell.ok(it) }
    }

    fun writeSconfig(shell: Shell, value: Int): Boolean = shell.ok(sconfigWriteCommand(value))
}

private const val CPU_ROOT = "/sys/devices/system/cpu"

private val CpuDirectory = Regex("cpu(\\d+)")

/** No phone has this many cores; bounds the directory walk. */
private const val CPU_DIRS_MAX = 64

/**
 * cpufreq read by the app itself, which most devices allow and which spares a shell round trip each refresh. Null when
 * no core's hardware maximum could be read, so the shell reads them instead.
 */
internal fun readCpufreqLines(): String? {
    val cores =
        File(CPU_ROOT)
            .listFiles()
            .orEmpty()
            .mapNotNull { dir -> CpuDirectory.matchEntire(dir.name)?.groupValues?.get(1)?.toIntOrNull()?.to(dir) }
            .sortedBy { it.first }
            .take(CPU_DIRS_MAX)
            .filter { (_, dir) -> File(dir, "cpufreq").isDirectory }
    val text =
        cores.joinToString("\n") { (index, dir) ->
            fun read(name: String) = readTrimmed(File(dir, "cpufreq/$name"))
            cpuLine(
                index,
                read("scaling_cur_freq"),
                read("scaling_max_freq"),
                read("cpuinfo_max_freq"),
                read("scaling_governor"),
            )
        }
    return text.takeIf { parseCores(it).any { core -> core.hwMaxKhz != null } }
}

private fun readTrimmed(file: File): String? =
    try {
        file.readText().trim().ifEmpty { null }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
