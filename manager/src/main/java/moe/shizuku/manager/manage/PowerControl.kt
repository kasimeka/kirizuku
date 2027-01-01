package moe.shizuku.manager.manage

import moe.shizuku.manager.log.AppEvent
import moe.shizuku.manager.log.AppWhat
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.start.liveServerKind
import moe.shizuku.manager.utils.Shell
import moe.shizuku.manager.utils.ShizukuShell

/** A cluster of cores that share a clock; [maxKhz] is the limit in force. */
data class CpuCluster(
    val policy: Int,
    val cores: IntRange,
    val governor: String,
    val governors: List<String>,
    val maxKhz: Int,
    val frequenciesKhz: List<Int>,
)

/**
 * The charge limit and the limits of the cores, through the kernel's own files, which only root may write. A restart of
 * the phone takes all of it back. Blocking.
 *
 * A charge limit is set only where the kernel holds it by itself. A switch that stops the charging would need this app
 * to turn it back on, and a crash could leave the phone uncharged.
 */
object PowerControl {
    val LIMIT_PERCENT = 50..95
    private const val FULL_PERCENT = 100

    /** How far the battery falls below the limit before it is charged again. */
    private const val CHARGE_GAP_PERCENT = 5

    private const val CPUFREQ = "/sys/devices/system/cpu/cpufreq"

    /** What each file is to hold again, from before its first change of this boot, in a [record] only root reads. */
    private enum class Originals(val record: String) {
        CPU("/data/adb/kirizuku.cpu"),
        CHARGE("/data/adb/kirizuku.charge"),
    }

    private val THRESHOLDS =
        listOf(
            "/sys/devices/platform/google,charger/charge_start_level" to
                "/sys/devices/platform/google,charger/charge_stop_level",
            "/sys/class/power_supply/battery/charge_control_start_threshold" to
                "/sys/class/power_supply/battery/charge_control_end_threshold",
        )

    sealed interface Charging {
        data object Unsupported : Charging

        /** [percent] is null while the battery charges to full. */
        data class Limit(val percent: Int?) : Charging
    }

    private data class Thresholds(val start: String, val stop: String) {
        fun of(end: ChargeEnd) =
            when (end) {
                ChargeEnd.START -> start
                ChargeEnd.STOP -> stop
            }
    }

    private fun thresholds(shell: Shell): Thresholds? =
        THRESHOLDS.firstOrNull { (start, stop) -> shell.output("[ -w $start ] && [ -w $stop ] && echo yes") == "yes" }
            ?.let { (start, stop) -> Thresholds(start, stop) }

    fun charging(shell: Shell = ShizukuShell): Charging {
        val stop =
            thresholds(shell)?.stop?.let { shell.output("cat $it") }?.toIntOrNull() ?: return Charging.Unsupported
        return Charging.Limit(stop.takeIf { it < FULL_PERCENT })
    }

    /** Null [percent] charges to full. False when the kernel did not keep it, which then charges to full as well. */
    @Synchronized
    fun setChargeLimit(percent: Int?, shell: Shell = ShizukuShell): Boolean {
        require(percent == null || percent in LIMIT_PERCENT) { "a limit of $percent %" }
        val at = thresholds(shell) ?: return false
        val before = ChargeEnd.entries.map { end -> at.of(end) to (shell.output("cat ${at.of(end)}") ?: return false) }
        if (!remember(Originals.CHARGE, before, shell)) return false
        val isDone = shell.take(at, chargeSteps(percent))
        if (!isDone) chargeSteps(null).forEach { shell.keeps(at.of(it.end), it.percent) }
        return isDone
    }

    private fun Shell.take(at: Thresholds, steps: List<ChargeStep>) = steps.all { keeps(at.of(it.end), it.percent) }

    internal enum class ChargeEnd {
        START,
        STOP,
    }

    internal data class ChargeStep(val end: ChargeEnd, val percent: Int)

    internal fun chargeSteps(percent: Int?): List<ChargeStep> =
        if (percent == null) chargeSteps(start = 0, FULL_PERCENT)
        else chargeSteps(percent - CHARGE_GAP_PERCENT, percent)

    /** The start goes down first and up last, as the kernel refuses one that is not below the stop. */
    private fun chargeSteps(start: Int, stop: Int): List<ChargeStep> =
        listOf(ChargeStep(START, 0), ChargeStep(STOP, stop), ChargeStep(START, start)).distinct()

    /** The limit that the phone had before the first change. True when nothing was changed since it started. */
    private fun restoreCharge(shell: Shell): Boolean {
        val originals = originals(Originals.CHARGE, shell)
        if (originals.isEmpty()) return true
        val at = thresholds(shell) ?: return false
        fun was(end: ChargeEnd) = originals[at.of(end)]?.toIntOrNull()
        val steps = chargeSteps(was(START) ?: 0, was(STOP) ?: FULL_PERCENT)
        return shell.take(at, steps) && forget(Originals.CHARGE, shell)
    }

    fun clusters(shell: Shell = ShizukuShell): List<CpuCluster> =
        shell
            .output(
                "cd $CPUFREQ && for p in policy*; do echo \"\$p|$(cat \$p/related_cpus)|$(cat \$p/scaling_governor)|" +
                    "$(cat \$p/scaling_available_governors)|$(cat \$p/scaling_max_freq)|" +
                    "$(cat \$p/scaling_available_frequencies 2>/dev/null)|$(cat \$p/cpuinfo_min_freq)|" +
                    "$(cat \$p/cpuinfo_max_freq)\"; done 2>/dev/null"
            )
            ?.lines()
            .orEmpty()
            .mapNotNull(::clusterOf)

    /** Null for a line of a cluster that says too little to be changed. */
    internal fun clusterOf(line: String): CpuCluster? {
        val fields = line.split('|').map { it.trim().split(Regex("\\s+")).filter(String::isNotEmpty) }
        if (fields.size != ClusterField.entries.size) return null
        fun of(field: ClusterField) = fields[field.ordinal]
        val cores =
            of(ClusterField.CORES).mapNotNull(String::toIntOrNull).ifEmpty {
                return null
            }
        // Without a list of its steps, the ends are all that is known to be taken.
        val frequencies = of(ClusterField.STEPS) + of(ClusterField.LOWEST) + of(ClusterField.HIGHEST)
        return CpuCluster(
            policy = of(ClusterField.NAME).singleOrNull()?.removePrefix("policy")?.toIntOrNull() ?: return null,
            cores = cores.min()..cores.max(),
            governor = of(ClusterField.GOVERNOR).singleOrNull() ?: return null,
            governors = of(ClusterField.GOVERNORS),
            maxKhz = of(ClusterField.MAX).singleOrNull()?.toIntOrNull() ?: return null,
            frequenciesKhz = frequencies.mapNotNull(String::toIntOrNull).distinct().sorted(),
        )
    }

    /** What [clusters] prints of each, in this order. */
    private enum class ClusterField {
        NAME,
        CORES,
        GOVERNOR,
        GOVERNORS,
        MAX,
        STEPS,
        LOWEST,
        HIGHEST,
    }

    /**
     * Null leaves that one alone. False when the kernel, or the phone's own power service, did not keep it; what was
     * changed by then goes back at [resetCpu].
     */
    @Synchronized
    fun setCluster(cluster: CpuCluster, maxKhz: Int?, governor: String?, shell: Shell = ShizukuShell): Boolean {
        require(maxKhz == null || maxKhz in cluster.frequenciesKhz) { "no such clock: $maxKhz" }
        require(governor == null || governor in cluster.governors) { "no such governor: $governor" }
        val at = "$CPUFREQ/policy${cluster.policy}"
        val before =
            listOfNotNull(
                governor?.let { "$at/$GOVERNOR" to cluster.governor },
                // The highest, not the limit in force: that one may be a hot phone's, and would outlast the heat.
                maxKhz?.let { "$at/$MAX_CLOCK" to cluster.frequenciesKhz.last().toString() },
            )
        return before.isEmpty() ||
            remember(Originals.CPU, before, shell) &&
                (governor == null || shell.keeps("$at/$GOVERNOR", governor)) &&
                (maxKhz == null || shell.limits("$at/$MAX_CLOCK", maxKhz))
    }

    /** Written once per boot for each file: a later change must not pass for how the phone came. */
    private fun remember(originals: Originals, values: List<Pair<String, String>>, shell: Shell): Boolean =
        with(originals) {
            val lines =
                values.joinToString("; ") { (file, value) ->
                    "grep -q '^$file:' $record || echo '$file:$value' >> $record || exit 1"
                }
            shell.ok(
                "umask 077; boot=$(cat /proc/sys/kernel/random/boot_id); " +
                    "[ \"$(head -n 1 $record 2>/dev/null)\" = \"\$boot\" ] || echo \"\$boot\" > $record || exit 1; $lines"
            )
        }

    /** By its path, what each file is to hold again; empty when nothing was changed since the phone started. */
    private fun originals(originals: Originals, shell: Shell): Map<String, String> =
        originalsOf(
            shell
                .output("[ -e ${originals.record} ] && cat /proc/sys/kernel/random/boot_id ${originals.record}")
                .orEmpty()
        )

    private fun forget(originals: Originals, shell: Shell): Boolean = shell.ok("rm -f ${originals.record}")

    /** Nothing to do, and true, when nothing was changed since the phone started. */
    @Synchronized
    fun resetCpu(shell: Shell = ShizukuShell): Boolean {
        val values = originals(Originals.CPU, shell)
        return values.isEmpty() || values.map { takesBack(it.key, it.value, shell) }.all { it } && forget(CPU, shell)
    }

    private fun takesBack(file: String, value: String, shell: Shell): Boolean =
        value.toIntOrNull()?.let { shell.limits(file, it) } ?: shell.keeps(file, value)

    /** What each file held, from this boot's id, the id that was written down, and lines of `file:value`. */
    internal fun originalsOf(text: String): Map<String, String> {
        val lines = text.lines().filter { it.isNotBlank() }
        if (lines.size < 2 || lines[0] != lines[1]) return emptyMap()
        return lines
            .drop(2)
            .mapNotNull { line -> line.split(':', limit = 2).takeIf { it.size == 2 && isOriginal(it[0]) } }
            .associate { (file, value) -> file to value }
    }

    private const val GOVERNOR = "scaling_governor"
    private const val MAX_CLOCK = "scaling_max_freq"
    private val CPU_FILE = Regex("$CPUFREQ/policy\\d+/($GOVERNOR|$MAX_CLOCK)")

    private fun isOriginal(file: String) =
        CPU_FILE.matches(file) || THRESHOLDS.any { file == it.first || file == it.second }

    /** Whether the phone is as it came. Nothing here outlives the server that could take it back. */
    @Synchronized
    fun restore(shell: Shell = ShizukuShell): Boolean {
        val isCharging = restoreCharge(shell)
        return resetCpu(shell) && isCharging
    }

    /** [restore], for a server that runs as root and is about to go, or whose last extension for this did. */
    @Synchronized
    fun restoreUnderRoot() {
        if (liveServerKind() == ROOT && !restore()) Log.event(AppEvent(AppWhat.POWER_NOT_RESTORED))
    }

    private fun Shell.keeps(file: String, value: Any): Boolean =
        ok("echo $value > $file") && output("cat $file") == value.toString()

    /** A limit, which reads as lower while heat protection holds the speed down further. */
    private fun Shell.limits(file: String, value: Int): Boolean =
        ok("echo $value > $file") && output("cat $file")?.toIntOrNull()?.let { it <= value } == true
}
