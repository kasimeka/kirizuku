package moe.shizuku.manager.ext.cap

import java.util.Locale
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.toolbox.deviceinfo.BatteryText
import moe.shizuku.manager.toolbox.deviceinfo.DeviceInfo
import moe.shizuku.manager.toolbox.deviceinfo.DeviceInfoText

/** Capability provider for `device.info` (battery, system, thermal, CPU, and Shizuku snapshots). */
class DeviceInfoCapability : CapabilityProvider {
    override val capability: Capability = Capability.DEVICE_INFO
    override val sliceName: String = "device.info"

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue =
        when (method) {
            "snapshot" -> encodeSnapshot(DeviceInfo.snapshot())
            else -> throw IllegalArgumentException("unknown device.info method: $method")
        }

    private fun encodeSnapshot(snap: DeviceInfo.Snapshot): LuaValue {
        val bat = snap.battery
        val sam = snap.samsung
        val use = snap.usage
        val cap = snap.capacity
        val sys = snap.system
        val therm = snap.thermal
        val cpu = snap.cpu
        val shk = snap.shizuku
        val levels = snap.history.mapNotNull { it.level }
        val temps = snap.history.mapNotNull { it.temperatureC }
        val memPct = DeviceInfoText.percent(sys.memoryUsedMb, sys.memoryTotalMb)
        val storPct =
            if (sys.storageTotalMb != null && sys.storageFreeMb != null) {
                DeviceInfoText.percent(sys.storageTotalMb - sys.storageFreeMb, sys.storageTotalMb)
            } else {
                null
            }
        return LuaValue.map(
            "battery" to
                LuaValue.map(
                    "level" to (bat.level?.let(LuaValue::of) ?: LuaValue.Nil),
                    "charging" to LuaValue.Bool(bat.charging),
                    "status_text" to LuaValue.Str(BatteryText.statusText(bat.status)),
                    "plug_text" to LuaValue.Str(BatteryText.plugText(bat.plugged)),
                    "temp_text" to LuaValue.Str(DeviceInfoText.celsius(bat.temperatureC)),
                    "voltage_text" to LuaValue.Str(BatteryText.volts(bat.voltageMv)),
                    "current_text" to LuaValue.Str(BatteryText.amps(bat.currentUa)),
                    "current_avg_text" to LuaValue.Str(BatteryText.amps(bat.currentAverageUa)),
                    "charge_counter_text" to
                        LuaValue.Str(bat.chargeCounterUah?.let { "${it / UAH_PER_MAH} mAh" } ?: MISSING),
                    "technology" to LuaValue.Str(bat.technology ?: MISSING),
                    "health_text" to LuaValue.Str(BatteryText.healthText(bat.health)),
                    "max_charging_current_text" to
                        (bat.maxChargingCurrentMa?.takeIf { it > 0 }?.let { LuaValue.Str("$it mA") } ?: LuaValue.Nil),
                    "max_charging_voltage_text" to
                        (bat.maxChargingVoltageMv?.takeIf { it > 0 }?.let { LuaValue.Str("$it mV") } ?: LuaValue.Nil),
                ),
            "samsung" to
                LuaValue.map(
                    "present" to LuaValue.Bool(sam.present),
                    "bsoh_text" to LuaValue.Str(sam.bsohPercent?.let { "$it%" } ?: MISSING),
                    "cycles_text" to
                        LuaValue.Str(sam.cycles?.let { String.format(Locale.US, "%.0f", it) } ?: MISSING),
                    "asoc_text" to LuaValue.Str(sam.asocPercent?.let { "$it%" } ?: MISSING),
                    "first_use" to LuaValue.Str(sam.firstUse ?: MISSING),
                    "max_temp_text" to LuaValue.Str(DeviceInfoText.celsius(sam.maxTemperatureC)),
                    "max_current_text" to LuaValue.Str(sam.maxCurrentMa?.let { "$it mA" } ?: MISSING),
                ),
            "usage" to
                LuaValue.map(
                    "present" to LuaValue.Bool(use.present),
                    "screen_on" to LuaValue.Str(use.screenOn ?: MISSING),
                    "on_battery" to LuaValue.Str(use.onBattery ?: MISSING),
                    "screen_off" to LuaValue.Str(use.screenOff ?: MISSING),
                    "doze" to LuaValue.Str(use.doze ?: MISSING),
                ),
            "drain" to
                LuaValue.Array(
                    snap.drain.map { (name, mah) ->
                        LuaValue.map(
                            "label" to LuaValue.Str(BatteryText.drainLabel(name)),
                            "value" to LuaValue.Str(String.format(Locale.US, "%.1f mAh", mah)),
                        )
                    }
                ),
            "capacity" to
                LuaValue.map(
                    "present" to LuaValue.Bool(cap.estimated != null || cap.last != null),
                    "estimated_text" to LuaValue.Str(cap.estimated?.let { "$it mAh" } ?: MISSING),
                    "learned_text" to LuaValue.Str(cap.last?.let { "$it mAh" } ?: MISSING),
                    "rated_text" to LuaValue.Str(cap.rated?.let { "$it mAh" } ?: MISSING),
                    "typical_text" to LuaValue.Str(cap.typical?.let { "$it mAh" } ?: MISSING),
                    "range_text" to
                        LuaValue.Str(
                            if (cap.min != null && cap.max != null) "${cap.min} – ${cap.max} mAh" else MISSING
                        ),
                ),
            "history" to
                LuaValue.map(
                    "levels" to LuaValue.Array(levels.map { LuaValue.of(it.toDouble()) }),
                    "levels_detail" to
                        LuaValue.Str(if (levels.size > 1) "${levels.first()}% → ${levels.last()}%" else ""),
                    "temps" to LuaValue.Array(temps.map { LuaValue.of(it) }),
                    "temps_detail" to
                        LuaValue.Str(
                            if (temps.size > 1) String.format(Locale.US, "%.0f–%.0f °C", temps.min(), temps.max())
                            else ""
                        ),
                ),
            "system" to
                LuaValue.map(
                    "model" to LuaValue.Str(sys.model),
                    "android" to LuaValue.Str("${sys.android} (SDK ${sys.sdk})"),
                    "kernel" to LuaValue.Str(sys.kernel),
                    "abi" to LuaValue.Str(sys.abi),
                    "cores" to LuaValue.Str(sys.cpuCores.toString()),
                    "uptime" to LuaValue.Str(DeviceInfoText.uptime(sys.uptimeMillis)),
                    "memory_percent" to (memPct?.let(LuaValue::of) ?: LuaValue.Nil),
                    "memory_detail" to
                        LuaValue.Str(
                            "${DeviceInfoText.gigabytes(sys.memoryUsedMb)} / ${DeviceInfoText.gigabytes(sys.memoryTotalMb)}"
                        ),
                    "storage_percent" to (storPct?.let(LuaValue::of) ?: LuaValue.Nil),
                    "storage_detail" to
                        LuaValue.Str(
                            "${DeviceInfoText.gigabytes(sys.storageFreeMb)} free of ${DeviceInfoText.gigabytes(sys.storageTotalMb)}"
                        ),
                ),
            "thermal" to
                LuaValue.map(
                    "present" to LuaValue.Bool(therm.present),
                    "total" to LuaValue.of(therm.total),
                    "zones" to
                        LuaValue.Array(
                            therm.zones.take(MAX_ROWS).map { zone ->
                                LuaValue.map(
                                    "label" to LuaValue.Str(DeviceInfoText.thermalLabel(zone.name)),
                                    "value" to LuaValue.Str(DeviceInfoText.celsius(zone.temperatureC)),
                                )
                            }
                        ),
                ),
            "cpu" to
                LuaValue.map(
                    "present" to LuaValue.Bool(cpu.present),
                    "load_text" to LuaValue.Str(DeviceInfoText.loadAverage(cpu.load)),
                    "processes" to
                        LuaValue.Array(
                            cpu.processes.take(MAX_ROWS).map { proc ->
                                LuaValue.map(
                                    "name" to LuaValue.Str(proc.name),
                                    "value" to LuaValue.Str(DeviceInfoText.percentText(proc.percent)),
                                )
                            }
                        ),
                ),
            "shizuku" to
                LuaValue.map(
                    "server_text" to
                        LuaValue.Str(
                            if (shk.running) "Running" + (shk.uid?.let { " as uid $it" } ?: "") else "Not running"
                        ),
                    "start_method" to LuaValue.Str(shk.startMethod),
                    "transport" to LuaValue.Str(shk.transport),
                    "watchdog" to LuaValue.Str(if (shk.watchdog) "On" else "Off"),
                    "app_in_front" to LuaValue.Str(shk.hiddenFor ?: MISSING),
                    "hiding_held" to
                        LuaValue.Str(
                            if (shk.heldSignals.isEmpty()) "Nothing" else shk.heldSignals.joinToString(", ")
                        ),
                ),
        )
    }

    private companion object {
        const val MISSING = "—"
        const val UAH_PER_MAH = 1000
        const val MAX_ROWS = 8
    }
}
