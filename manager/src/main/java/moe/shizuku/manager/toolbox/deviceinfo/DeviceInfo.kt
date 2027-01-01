package moe.shizuku.manager.toolbox.deviceinfo

import android.app.ActivityManager
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import kotlin.math.roundToInt
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.manage.HidingForeground
import moe.shizuku.manager.manage.HidingLists
import moe.shizuku.manager.manage.Signal
import moe.shizuku.manager.start.liveAdbTransports
import moe.shizuku.manager.start.liveServerKind
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.utils.runShellCommand
import rikka.shizuku.Shizuku

/**
 * `/sys/class/power_supply/battery` denies even the shell, so the figures come from `dumpsys battery`/`batterystats`
 * (shell only) with [BatteryManager] as the fallback. An unreadable figure is null, never zero.
 */
object DeviceInfo {

    /** The platform reports temperatures in tenths of a degree. */
    private const val TENTHS = 10.0

    private const val MILLI = 1000.0

    /** `dumpsys battery` prints the charger's limits in microamps and microvolts. */
    private const val MICRO_PER_MILLI = 1000

    /** `mSavedBatteryUsage` counts hundredths of a cycle. */
    private const val CYCLE_HUNDREDTHS = 100.0

    private const val BYTES_PER_MB = 1024L * 1024
    private const val PERCENT = 100
    private const val HISTORY_POINTS = 400

    data class Battery(
        val level: Int?,
        val status: Int?,
        val health: Int?,
        val plugged: Int?,
        val temperatureC: Double?,
        val voltageMv: Int?,
        /** Negative while discharging. */
        val currentUa: Int?,
        /** Worth showing over [currentUa], which jumps between reads and reads zero when idle. */
        val currentAverageUa: Int?,
        val chargeCounterUah: Long?,
        val technology: String?,
        val maxChargingCurrentMa: Int?,
        val maxChargingVoltageMv: Int?,
    ) {
        val charging: Boolean
            get() = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    }

    /**
     * No design capacity: the platform does not report it, and a health percentage from a wrong one is worse than none.
     */
    data class Capacity(
        val estimated: Int?,
        val last: Int?,
        val min: Int?,
        val max: Int?,
        val rated: Int? = null,
        val typical: Int? = null,
    )

    data class Sample(val level: Int?, val temperatureC: Double?)

    /** Samsung keeps health and cycles in the battery service's backup; the fuel gauge nodes are root only. */
    data class Samsung(
        val asocPercent: Int?,
        val bsohPercent: Int?,
        val cycles: Double?,
        val firstUse: String?,
        val maxTemperatureC: Double?,
        val maxCurrentMa: Int?,
    ) {
        val present: Boolean
            get() = asocPercent != null || bsohPercent != null || cycles != null
    }

    private fun samsung(dumpText: String?): Samsung {
        val dump = dumpText ?: runShellCommand("dumpsys battery") ?: return Samsung(null, null, null, null, null, null)

        fun first(pattern: Regex): String? = pattern.find(dump)?.groupValues?.get(1)

        return Samsung(
            asocPercent = first(Regex("""mSavedBatteryAsoc:\s*\[(\d+)]"""))?.toIntOrNull(),
            bsohPercent = first(Regex("""mSavedBatteryBsoh:\s*([0-9.]+)"""))?.toDoubleOrNull()?.roundToInt(),
            cycles = first(Regex("""mSavedBatteryUsage:\s*\[(\d+)]"""))?.toDoubleOrNull()?.div(CYCLE_HUNDREDTHS),
            firstUse =
                Regex("""battery FirstUseDate:\s*\[(\d{4})(\d{2})(\d{2})]""")
                    .find(dump)
                    ?.groupValues
                    ?.drop(1)
                    ?.joinToString("-"),
            maxTemperatureC = first(Regex("""mSavedBatteryMaxTemp:\s*(\d+)"""))?.toDoubleOrNull()?.div(TENTHS),
            maxCurrentMa =
                first(Regex("""mSavedBatteryMaxCurrent:\s*(-?\d+)"""))?.toDoubleOrNull()?.div(MILLI)?.toInt(),
        )
    }

    /** The platform resets these at every full charge. */
    data class Usage(
        val screenOn: String?,
        val onBattery: String?,
        val screenOff: String?,
        val doze: String?,
    ) {
        val present: Boolean
            get() = screenOn != null || onBattery != null
    }

    private fun usage(dumpText: String?): Usage {
        val dump = dumpText ?: runShellCommand("dumpsys batterystats") ?: return Usage(null, null, null, null)

        // "  Screen on: 8s 609ms (100.0%) 0x, ...". The colon matters: "Screen on discharge:" also exists.
        fun span(label: String): String? =
            dump
                .lineSequence()
                .firstOrNull { it.startsWith("  $label:") }
                ?.substringAfter(':')
                ?.trim()
                ?.substringBefore('(')
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

        return Usage(
            screenOn = span("Screen on"),
            onBattery = span("Time on battery"),
            screenOff = span("Time on battery screen off"),
            doze = span("Time on battery screen doze"),
        )
    }

    /** By component, biggest first: the dump has no per-app power figures, and none are invented. */
    private fun drain(dumpText: String?): List<Pair<String, Double>> {
        val dump = dumpText ?: runShellCommand("dumpsys batterystats --charged") ?: return emptyList()
        val lines = dump.lines()
        val start = lines.indexOfFirst { it.contains("Estimated power use") }
        if (start < 0) return emptyList()

        return lines
            .asSequence()
            .drop(start + 1)
            // The qualified states that follow repeat the names with smaller numbers; adding them would double count.
            .takeWhile { !it.contains("(") }
            .mapNotNull { DRAIN.find(it) }
            .mapNotNull { match -> match.groupValues[2].toDoubleOrNull()?.let { match.groupValues[1] to it } }
            .filter { it.second > 0.0 }
            .sortedByDescending { it.second }
            .toList()
    }

    private val DRAIN = Regex("""^\s{4}([a-z_]+):\s*([0-9.]+)""")

    /** One call for the screen: each dump is a half-second shell round trip. */
    data class Snapshot(
        val battery: Battery,
        val samsung: Samsung,
        val capacity: Capacity,
        val history: List<Sample>,
        val drain: List<Pair<String, Double>>,
        val usage: Usage,
        val system: SystemFacts,
        val thermal: Thermal,
        val cpu: Cpu,
        val shizuku: ShizukuState,
    )

    fun snapshot(): Snapshot {
        val batteryDump = runShellCommand("dumpsys battery")
        val statsDump = runShellCommand("dumpsys batterystats")
        val chargedDump = runShellCommand("dumpsys batterystats --charged")
        val cpuDump = runShellCommand("dumpsys cpuinfo")
        val thermalDump = runShellCommand(THERMAL_COMMAND)

        return Snapshot(
            battery = battery(batteryDump),
            samsung = samsung(batteryDump),
            capacity = capacity(statsDump),
            history = history(statsDump),
            drain = drain(chargedDump),
            usage = usage(statsDump),
            system = system(),
            thermal = thermal(thermalDump),
            cpu = cpu(cpuDump),
            shizuku = shizuku(),
        )
    }

    /** The shell first: some devices hide current and the charge counter from apps. */
    private fun battery(dumpText: String?): Battery {
        val fromShell = dumpText ?: runShellCommand("dumpsys battery")
        return if (fromShell != null) {
            parseBattery(fromShell, currentAverageUa = batteryProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE))
        } else {
            batteryFromService()
        }
    }

    internal fun parseBattery(dump: String, currentAverageUa: Int?): Battery {
        fun value(name: String): String? =
            dump.lineSequence().firstOrNull { it.trim().startsWith("$name:") }?.substringAfter(':')?.trim()

        fun int(name: String): Int? = value(name)?.toIntOrNull()

        return Battery(
            level = int("level"),
            status = int("status"),
            health = int("health"),
            plugged =
                when {
                    value("USB powered") == "true" -> BatteryManager.BATTERY_PLUGGED_USB
                    value("AC powered") == "true" -> BatteryManager.BATTERY_PLUGGED_AC
                    value("Wireless powered") == "true" -> BatteryManager.BATTERY_PLUGGED_WIRELESS
                    else -> 0
                },
            temperatureC = int("temperature")?.let { it / TENTHS },
            voltageMv = int("voltage"),
            currentUa = int("current now") ?: int("current_now"),
            currentAverageUa = currentAverageUa,
            chargeCounterUah = value("charge counter")?.toLongOrNull() ?: value("Charge counter")?.toLongOrNull(),
            technology = value("technology"),
            maxChargingCurrentMa = int("Max charging current")?.div(MICRO_PER_MILLI),
            maxChargingVoltageMv = int("Max charging voltage")?.div(MICRO_PER_MILLI),
        )
    }

    private fun batteryProperty(property: Int): Int? =
        runCatching {
                ShizukuApplication.application.getSystemService(BatteryManager::class.java)?.getIntProperty(property)
            }
            .getOrNull()

    private fun batteryFromService(): Battery {
        val context = ShizukuApplication.application
        val sticky = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val manager = context.getSystemService(BatteryManager::class.java)

        fun extra(name: String): Int? = sticky?.getIntExtra(name, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE }

        val level = extra(BatteryManager.EXTRA_LEVEL)
        val scale = extra(BatteryManager.EXTRA_SCALE)?.takeIf { it > 0 }
        val temperature = extra(BatteryManager.EXTRA_TEMPERATURE)

        return Battery(
            level = if (level != null && scale != null) level * PERCENT / scale else level,
            status = extra(BatteryManager.EXTRA_STATUS),
            health = extra(BatteryManager.EXTRA_HEALTH),
            plugged = extra(BatteryManager.EXTRA_PLUGGED),
            temperatureC = temperature?.let { it / TENTHS },
            voltageMv = extra(BatteryManager.EXTRA_VOLTAGE),
            currentUa = batteryProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW),
            currentAverageUa = batteryProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE),
            chargeCounterUah = manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)?.toLong(),
            technology = sticky?.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY),
            maxChargingCurrentMa = null,
            maxChargingVoltageMv = null,
        )
    }

    private fun capacity(dumpText: String?): Capacity {
        val dump = dumpText ?: runShellCommand("dumpsys batterystats") ?: return Capacity(null, null, null, null)
        fun capacityOf(label: String): Int? =
            dump
                .lineSequence()
                .firstOrNull { it.contains(label, ignoreCase = true) }
                ?.let { Regex("""(\d+)\s*mAh""").find(it)?.groupValues?.get(1)?.toIntOrNull() }

        // "Capacity: 5000, Rated: 4855, Typical: 5000": Rated is the closest the platform gets to a design capacity.
        val ratedLine = dump.lineSequence().firstOrNull { it.contains("Rated:") }
        fun rated(name: String): Int? = ratedLine?.let { line ->
            Regex("""$name:\s*(\d+)""").find(line)?.groupValues?.get(1)?.toIntOrNull()
        }

        return Capacity(
            estimated = capacityOf("Estimated battery capacity"),
            last = capacityOf("Last learned battery capacity"),
            min = capacityOf("Min learned battery capacity"),
            max = capacityOf("Max learned battery capacity"),
            rated = rated("Rated"),
            typical = rated("Typical"),
        )
    }

    /** Oldest first, a point whenever something changed, so the series follows the discharge's shape. */
    private fun history(dumpText: String?): List<Sample> {
        val dump = dumpText ?: runShellCommand("dumpsys batterystats") ?: return emptyList()

        val samples = mutableListOf<Sample>()
        var level: Int? = null
        var state = StateFields(null, null, null)

        dump.lineSequence().mapNotNull(::historyLine).forEach { line ->
            val changed = line.state.present
            val levelMoved = line.level != null && line.level != level
            // A state line repeats its values on following lines.
            val repeated = changed && line.state == state

            if ((changed || levelMoved) && !repeated) {
                level = line.level ?: level
                state = state.updatedBy(line.state)
                samples += Sample(level = level, temperatureC = state.temperatureC)
            }
        }

        return samples.takeLast(HISTORY_POINTS)
    }

    private data class StateFields(val temperatureC: Double?, val voltageMv: Int?, val currentUa: Int?) {
        val present: Boolean
            get() = temperatureC != null || voltageMv != null || currentUa != null

        fun updatedBy(next: StateFields) =
            StateFields(
                temperatureC = next.temperatureC ?: temperatureC,
                voltageMv = next.voltageMv ?: voltageMv,
                currentUa = next.currentUa ?: currentUa,
            )
    }

    private class HistoryLine(val level: Int?, val state: StateFields)

    private fun historyLine(line: String): HistoryLine? {
        val stamp = HISTORY_STAMP.find(line) ?: return null
        return HistoryLine(
            level = stamp.groupValues[1].toIntOrNull(),
            state =
                StateFields(
                    temperatureC = FIELD_TEMP.find(line)?.groupValues?.get(1)?.toIntOrNull()?.let { it / TENTHS },
                    voltageMv = FIELD_VOLT.find(line)?.groupValues?.get(1)?.toIntOrNull(),
                    currentUa = FIELD_CURRENT.find(line)?.groupValues?.get(1)?.toIntOrNull(),
                ),
        )
    }

    private val HISTORY_STAMP = Regex("""^\s*\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}\s+(\d+)""")

    // \b: the same line carries `ap_temp=34 skin_temp=32` beside the battery's `temp=305`.
    private val FIELD_TEMP = Regex("""\btemp=(\d+)""")
    private val FIELD_VOLT = Regex("""\bvolt=(\d+)""")
    private val FIELD_CURRENT = Regex("""\bcurrent=(-?\d+)""")

    data class SystemFacts(
        val model: String,
        val android: String,
        val sdk: Int,
        val kernel: String,
        val abi: String,
        val uptimeMillis: Long,
        val memoryTotalMb: Int?,
        val memoryUsedMb: Int?,
        val storageTotalMb: Int?,
        val storageFreeMb: Int?,
        val cpuCores: Int,
    )

    private fun system(): SystemFacts {
        val activity = ShizukuApplication.application.getSystemService(ActivityManager::class.java)
        val memory = ActivityManager.MemoryInfo().also { activity?.getMemoryInfo(it) }
        val storage = runCatching { StatFs(Environment.getDataDirectory().path) }.getOrNull()

        val totalMb = (memory.totalMem / BYTES_PER_MB).toInt()
        val availMb = (memory.availMem / BYTES_PER_MB).toInt()

        return SystemFacts(
            model = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            android = Build.VERSION.RELEASE,
            sdk = Build.VERSION.SDK_INT,
            // /proc/version is denied to apps on Android 11+, but the shell can still read it.
            kernel =
                kernelRelease(
                    System.getProperty("os.version").orEmpty().ifBlank {
                        runShellCommand("cat /proc/version")?.trim()?.substringAfter("version ")?.substringBefore(" #")
                            ?: "—"
                    }
                ),
            abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown",
            uptimeMillis = SystemClock.elapsedRealtime(),
            memoryTotalMb = totalMb,
            memoryUsedMb = (totalMb - availMb).coerceAtLeast(0),
            storageTotalMb = storage?.let { (it.totalBytes / BYTES_PER_MB).toInt() },
            storageFreeMb = storage?.let { (it.availableBytes / BYTES_PER_MB).toInt() },
            cpuCores = Runtime.getRuntime().availableProcessors(),
        )
    }

    /** `6.6.98` out of `6.6.98-android15-8-...`; anything else is returned whole. */
    private fun kernelRelease(build: String): String = Regex("""^\d+(\.\d+)+""").find(build)?.value ?: build

    data class Zone(val name: String, val temperatureC: Double)

    /**
     * Hottest first, only readings above zero: idle radio sensors report -273 and `bcl` trip levels read 0. [total] is
     * how many zones the kernel listed.
     */
    data class Thermal(val zones: List<Zone>, val total: Int) {
        val present: Boolean
            get() = zones.isNotEmpty()
    }

    /** Two `cat`s paired by glob order instead of a process per zone (130 of them on some devices). */
    private const val THERMAL_COMMAND =
        "cat /sys/class/thermal/thermal_zone*/type; echo ---; cat /sys/class/thermal/thermal_zone*/temp"

    fun thermal(dumpText: String? = null): Thermal {
        val out = dumpText ?: runShellCommand(THERMAL_COMMAND) ?: return Thermal(emptyList(), 0)

        val lines = out.lines()
        val split = lines.indexOf("---")
        if (split < 0) return Thermal(emptyList(), 0)

        val names = lines.subList(0, split)
        val temps = lines.subList(split + 1, lines.size)
        val count = minOf(names.size, temps.size)

        val zones =
            (0 until count)
                .mapNotNull { i ->
                    val celsius = temps[i].trim().toIntOrNull()?.div(1000.0) ?: return@mapNotNull null
                    if (celsius <= 0.0) null else Zone(names[i].trim(), celsius)
                }
                .sortedByDescending { it.temperatureC }

        return Thermal(zones, count)
    }

    data class Process(val name: String, val percent: Double)

    /**
     * From `dumpsys cpuinfo`, which only the shell can read: shares over the dump's window, kernel workers included.
     */
    data class Cpu(val load: List<Double>, val processes: List<Process>) {
        val present: Boolean
            get() = processes.isNotEmpty() || load.isNotEmpty()
    }

    fun cpu(dumpText: String? = null): Cpu {
        val dump = dumpText ?: runShellCommand("dumpsys cpuinfo") ?: return Cpu(emptyList(), emptyList())

        val load =
            dump
                .lineSequence()
                .firstOrNull { it.startsWith("Load:") }
                ?.substringAfter(':')
                ?.split('/')
                ?.mapNotNull { it.trim().toDoubleOrNull() } ?: emptyList()

        val processes =
            dump
                .lineSequence()
                // Lines past the total belong to the next window.
                .takeWhile { !it.contains("TOTAL") }
                .mapNotNull { CPU_PROCESS.find(it) }
                .mapNotNull { match ->
                    match.groupValues[1].toDoubleOrNull()?.let { Process(match.groupValues[2], it) }
                }
                .filter { it.percent > 0.0 }
                .sortedByDescending { it.percent }
                .toList()

        return Cpu(load, processes)
    }

    // "  19% 4762/com.android.systemui: 15% user + ...", optionally with a leading +. Lazy name: `crtc_commit:203`.
    private val CPU_PROCESS = Regex("""^\s*\+?([0-9.]+)%\s+\d+/(.+?):\s""")

    data class ShizukuState(
        val running: Boolean,
        val uid: Int?,
        val startMethod: String,
        val transport: String,
        val watchdog: Boolean,
        val hiddenFor: String?,
        val heldSignals: List<String>,
    )

    private fun shizuku(): ShizukuState {
        val running = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val uid = if (running) runCatching { Shizuku.requireServer().uid }.getOrNull() else null
        return ShizukuState(
            running = running,
            uid = uid,
            startMethod =
                when (liveServerKind()) {
                    NOT_RUNNING -> "Not running"
                    ADB -> "ADB"
                    ROOT -> "Root"
                    ROOT_DROPPED -> "Root start, drops to shell privileges"
                },
            transport = if (running) ShizukuApplication.appContext.liveAdbTransports() else "—",
            watchdog = ShizukuSettings.getWatchdog(),
            hiddenFor = HidingForeground.foreground()?.stored(UserId.self()),
            heldSignals = Signal.entries.filter { HidingLists.appsFor(it).isNotEmpty() }.map { it.name },
        )
    }
}
