package moe.shizuku.manager.toolbox.powerthermal

import java.util.Locale
import kotlin.math.roundToInt

/** power.sh's four modes; [commands] are its `apply_mode`, command for command and in its order. */
internal enum class PowerMode(val commands: List<String>) {
    SAVER(
        listOf(
            "cmd power set-fixed-performance-mode-enabled false",
            "cmd power set-mode 1",
            "settings put system POWER_PERFORMANCE_MODE_OPEN 0",
            "settings put system speed_mode 0",
            "settings put secure speed_mode_enable 0",
        )
    ),
    BALANCED(
        listOf(
            "cmd power set-fixed-performance-mode-enabled false",
            "cmd power set-mode 0",
            "settings put system POWER_PERFORMANCE_MODE_OPEN 0",
            "settings put system speed_mode 0",
            "settings put secure speed_mode_enable 0",
        )
    ),
    PERFORMANCE(
        listOf(
            "cmd power set-mode 0",
            "cmd power set-fixed-performance-mode-enabled false",
            "settings put system POWER_PERFORMANCE_MODE_OPEN 1",
            "settings put system speed_mode 1",
            "settings put secure speed_mode_enable 1",
        )
    ),
    FIXED(
        listOf(
            "cmd power set-mode 0",
            "cmd power set-fixed-performance-mode-enabled true",
            "settings put system POWER_PERFORMANCE_MODE_OPEN 1",
            "settings put system speed_mode 1",
            "settings put secure speed_mode_enable 1",
        )
    ),
}

/** Fixed performance wins over low power, which wins over the MIUI performance flag: core.ts's precedence. */
internal fun resolveActiveMode(lowPower: Boolean, perfMode: Boolean, fixedPerf: Boolean): PowerMode =
    when {
        fixedPerf -> PowerMode.FIXED
        lowPower -> PowerMode.SAVER
        perfMode -> PowerMode.PERFORMANCE
        else -> PowerMode.BALANCED
    }

internal data class CpuCore(
    val index: Int,
    val curKhz: Long?,
    val maxKhz: Long?,
    val hwMaxKhz: Long?,
    val governor: String?,
)

/** What a cluster is called depends on how many there are, as in core.ts. */
internal sealed interface ClusterLabel {
    data object Whole : ClusterLabel

    data object Little : ClusterLabel

    data object Big : ClusterLabel

    data object Prime : ClusterLabel

    data class Numbered(val index: Int) : ClusterLabel
}

internal data class CpuCluster(
    val label: ClusterLabel,
    val cores: List<Int>,
    val curKhz: Long?,
    val maxKhz: Long?,
    val hwMaxKhz: Long,
    val capPercent: Int?,
    val governor: String?,
)

internal sealed interface ThrottleVerdict {
    data object None : ThrottleVerdict

    /** A cluster held under its hardware maximum while Android's thermal status says nothing is wrong. */
    data class MiThermald(val worstCapPercent: Int, val sconfig: Int?) : ThrottleVerdict

    data class AndroidHal(val thermalStatus: Int, val worstCapPercent: Int?) : ThrottleVerdict
}

internal data class Telemetry(
    val uid: Int?,
    val activeMode: PowerMode,
    val lowPower: Boolean,
    val perfMode: Boolean,
    val speedMode: Boolean,
    val fixedPerf: Boolean,
    val thermalStatus: Int?,
    val sconfig: Int?,
    val boardTempC: Double?,
    val batteryTempC: Double?,
    val batteryLevel: Int?,
    val charging: Boolean,
    val clusters: List<CpuCluster>,
    val throttle: ThrottleVerdict,
) {
    /** `sconfig` and `scaling_max_freq` are `system:system 0664`: the shell user (2000) can only read them. */
    val canWriteSysfs: Boolean
        get() = uid == ROOT_UID
}

private const val ROOT_UID = 0
private const val PERCENT = 100

/** Under this, a cluster counts as capped. */
internal const val CAP_THRESHOLD_PERCENT = 95

/** Bounds the cpu lines read, whatever the text holds; no phone has this many cores. */
private const val CORES_MAX = 64

private const val CPU_PREFIX = "cpu."
private const val KHZ_PER_GHZ = 1_000_000.0
private const val MILLI_PER_TENTH = 100.0
private const val TENTHS = 10.0

internal fun groupClusters(cores: List<CpuCore>): List<CpuCluster> {
    val byHwMax =
        cores
            .mapNotNull { core -> core.hwMaxKhz?.takeIf { it > 0 }?.let { it to core } }
            .groupBy({ it.first }, { it.second })
            .toSortedMap()
    val labels = clusterLabels(byHwMax.size)
    return byHwMax.entries.mapIndexed { index, (hwMaxKhz, members) ->
        val maxKhz = members.mapNotNull { it.maxKhz }.minOrNull()
        CpuCluster(
            label = labels[index],
            cores = members.map { it.index }.sorted(),
            curKhz = members.mapNotNull { it.curKhz }.maxOrNull(),
            maxKhz = maxKhz,
            hwMaxKhz = hwMaxKhz,
            capPercent = maxKhz?.let { minOf(PERCENT, (it.toDouble() / hwMaxKhz * PERCENT).roundToInt()) },
            governor = members.firstNotNullOfOrNull { it.governor },
        )
    }
}

private fun clusterLabels(count: Int): List<ClusterLabel> =
    when (count) {
        1 -> listOf(ClusterLabel.Whole)
        2 -> listOf(ClusterLabel.Little, ClusterLabel.Big)
        ClusterNames.size -> ClusterNames
        else -> List(count) { ClusterLabel.Numbered(it) }
    }

private val ClusterNames = listOf(ClusterLabel.Little, ClusterLabel.Big, ClusterLabel.Prime)

/** Android's own thermal status first; otherwise a cap with nothing reported is Xiaomi's mi_thermald. */
internal fun detectThrottling(clusters: List<CpuCluster>, thermalStatus: Int?, sconfig: Int?): ThrottleVerdict {
    val worstCap = clusters.mapNotNull { it.capPercent }.minOrNull()
    return when {
        thermalStatus != null && thermalStatus > 0 -> ThrottleVerdict.AndroidHal(thermalStatus, worstCap)
        worstCap != null && worstCap < CAP_THRESHOLD_PERCENT -> ThrottleVerdict.MiThermald(worstCap, sconfig)
        else -> ThrottleVerdict.None
    }
}

/** power.sh's `status` lines; a missing or garbled value is unknown rather than zero. */
internal fun parseTelemetry(text: String): Telemetry {
    val values =
        text
            .lineSequence()
            .map { it.trim() }
            .filter { it.indexOf('=') > 0 && !it.startsWith(CPU_PREFIX) }
            .associate { it.substringBefore('=') to it.substringAfter('=') }
    fun int(key: String) = values[key]?.trim()?.toIntOrNull()
    fun flag(key: String) = values[key]?.trim()?.lowercase() in setOf("1", "true")

    val lowPower = flag("low_power")
    val perfMode = flag("perf_mode")
    val fixedPerf = flag("fixed_perf")
    val thermalStatus = int("thermal_status")
    val sconfig = int("sconfig")
    val clusters = groupClusters(parseCores(text))
    return Telemetry(
        uid = int("uid"),
        activeMode = resolveActiveMode(lowPower, perfMode, fixedPerf),
        lowPower = lowPower,
        perfMode = perfMode,
        speedMode = flag("speed_mode"),
        fixedPerf = fixedPerf,
        thermalStatus = thermalStatus,
        sconfig = sconfig,
        boardTempC = int("board_temp_mc")?.let { (it / MILLI_PER_TENTH).roundToInt() / TENTHS },
        batteryTempC = int("battery_temp_dc")?.let { it / TENTHS },
        batteryLevel = int("battery_level"),
        charging = flag("ac_powered") || flag("usb_powered") || flag("usb_online"),
        clusters = clusters,
        throttle = detectThrottling(clusters, thermalStatus, sconfig),
    )
}

/** `cpu.N=cur:max:hwmax:governor`, any part possibly empty. */
internal fun parseCores(text: String): List<CpuCore> =
    text
        .lineSequence()
        .map { it.trim() }
        .filter { it.startsWith(CPU_PREFIX) && '=' in it }
        .mapNotNull { line ->
            val index = line.substringBefore('=').removePrefix(CPU_PREFIX).toIntOrNull() ?: return@mapNotNull null
            val parts = line.substringAfter('=').split(':')
            fun khz(at: Int) = parts.getOrNull(at)?.trim()?.toLongOrNull()
            CpuCore(index, khz(0), khz(1), khz(2), parts.getOrNull(GOVERNOR_PART)?.trim()?.ifEmpty { null })
        }
        .take(CORES_MAX)
        .toList()

private const val GOVERNOR_PART = 3

internal fun cpuLine(index: Int, cur: String?, max: String?, hwMax: String?, governor: String?): String =
    "$CPU_PREFIX$index=${cur.orEmpty()}:${max.orEmpty()}:${hwMax.orEmpty()}:${governor.orEmpty()}"

internal fun formatGhz(khz: Long?): String =
    khz?.let { String.format(Locale.ROOT, "%.2f GHz", it / KHZ_PER_GHZ) } ?: "—"

/** Bounded to what an int sysfs node holds; digits only, as power.sh checks. */
private const val SCONFIG_DIGITS_MAX = 9

internal fun parseSconfig(text: String): Int? =
    text.trim().takeIf { it.isNotEmpty() && it.length <= SCONFIG_DIGITS_MAX && it.all(Char::isDigit) }?.toInt()

internal const val SCONFIG_PATH = "/sys/class/thermal/thermal_message/sconfig"

internal fun sconfigWriteCommand(value: Int): String {
    require(value >= 0) { "sconfig $value" }
    return "printf '%s' $value > $SCONFIG_PATH"
}

/**
 * power.sh's `status`, less the uid check and with the cpufreq loop only when the app could not read cpufreq itself.
 */
internal fun statusScript(withCpu: Boolean): String = buildString {
    appendLine(
        """
        read_file() { [ -r "$1" ] && cat "$1" 2>/dev/null | tr -d '\r\n'; }
        read_setting() { v="${'$'}(settings get "$1" "$2" 2>/dev/null | tr -d '\r\n')"; [ "${'$'}v" = null ] && v=; printf '%s' "${'$'}v"; }
        printf 'uid=%s\n' "${'$'}(id -u)"
        printf 'low_power=%s\n' "${'$'}(read_setting global low_power)"
        printf 'perf_mode=%s\n' "${'$'}(read_setting system POWER_PERFORMANCE_MODE_OPEN)"
        printf 'speed_mode=%s\n' "${'$'}(read_setting system speed_mode)"
        printf 'fixed_perf=%s\n' "${'$'}(dumpsys power 2>/dev/null | grep -m1 'mFixedPerformanceModeEnabled=' | sed 's/.*mFixedPerformanceModeEnabled=//' | tr -d '\r\n')"
        printf 'thermal_status=%s\n' "${'$'}(dumpsys thermalservice 2>/dev/null | awk '/Thermal Status:/{print ${'$'}3; exit}' | tr -d '\r\n')"
        printf 'sconfig=%s\n' "${'$'}(read_file $SCONFIG_PATH)"
        printf 'board_temp_mc=%s\n' "${'$'}(read_file /sys/class/thermal/thermal_message/board_sensor_temp)"
        printf 'usb_online=%s\n' "${'$'}(read_file /sys/class/thermal/thermal_message/usb_online)"
        bat="${'$'}(dumpsys battery 2>/dev/null)"
        printf 'battery_level=%s\n' "${'$'}(printf '%s\n' "${'$'}bat" | awk '/level:/{print ${'$'}2; exit}' | tr -d '\r\n')"
        printf 'battery_temp_dc=%s\n' "${'$'}(printf '%s\n' "${'$'}bat" | awk '/temperature:/{print ${'$'}2; exit}' | tr -d '\r\n')"
        printf 'ac_powered=%s\n' "${'$'}(printf '%s\n' "${'$'}bat" | awk '/AC powered:/{print ${'$'}3; exit}' | tr -d '\r\n')"
        printf 'usb_powered=%s\n' "${'$'}(printf '%s\n' "${'$'}bat" | awk '/USB powered:/{print ${'$'}3; exit}' | tr -d '\r\n')"
        """
            .trimIndent()
    )
    if (withCpu) {
        appendLine(
            """
            for dir in /sys/devices/system/cpu/cpu[0-9]*; do
              idx="${'$'}{dir##*/cpu}"
              case "${'$'}idx" in ''|*[!0-9]*) continue ;; esac
              cf="${'$'}dir/cpufreq"
              [ -d "${'$'}cf" ] || continue
              printf 'cpu.%s=%s:%s:%s:%s\n' "${'$'}idx" "${'$'}(read_file "${'$'}cf/scaling_cur_freq")" "${'$'}(read_file "${'$'}cf/scaling_max_freq")" "${'$'}(read_file "${'$'}cf/cpuinfo_max_freq")" "${'$'}(read_file "${'$'}cf/scaling_governor")"
            done
            """
                .trimIndent()
        )
    }
}
