package moe.shizuku.manager.ext.api

import android.os.BatteryManager
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.toolbox.deviceinfo.DeviceInfo

private const val ROWS_MAX = 64

/** Numbers with their unit in the name; what the device does not tell is absent. */
internal fun deviceApi(): ApiNamespace =
    apiNamespace("device") {
        on("snapshot") {
            val snapshot = DeviceInfo.snapshot()
            record(
                "battery" to battery(snapshot.battery),
                "samsung" to samsung(snapshot.samsung),
                "usage" to usage(snapshot.usage),
                "drain" to
                    snapshot.drain.take(ROWS_MAX).lua { (component, mah) ->
                        record("component" to component.lua(), "mah" to mah.lua())
                    },
                "capacity" to capacity(snapshot.capacity),
                "history" to
                    snapshot.history.lua { sample ->
                        record("level" to sample.level?.lua(), "temperature_c" to sample.temperatureC?.lua())
                    },
                "system" to system(snapshot.system),
                "thermal" to
                    snapshot.thermal.zones.take(ROWS_MAX).lua { zone ->
                        record("name" to zone.name.lua(), "temperature_c" to zone.temperatureC.lua())
                    },
                "thermal_total" to snapshot.thermal.total.lua(),
                "cpu" to
                    record(
                        "load" to snapshot.cpu.load.lua { it.lua() },
                        "processes" to
                            snapshot.cpu.processes.take(ROWS_MAX).lua { process ->
                                record("name" to process.name.lua(), "percent" to process.percent.lua())
                            },
                    ),
                "shizuku" to shizuku(snapshot.shizuku),
            )
        }
    }

private fun battery(battery: DeviceInfo.Battery): LuaValue =
    record(
        "level" to battery.level?.lua(),
        "charging" to battery.charging.lua(),
        "status" to
            when (battery.status) {
                BatteryManager.BATTERY_STATUS_CHARGING -> "charging"
                BatteryManager.BATTERY_STATUS_DISCHARGING -> "discharging"
                BatteryManager.BATTERY_STATUS_FULL -> "full"
                BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "not_charging"
                else -> null
            }?.lua(),
        "health" to
            when (battery.health) {
                BatteryManager.BATTERY_HEALTH_GOOD -> "good"
                BatteryManager.BATTERY_HEALTH_OVERHEAT -> "overheat"
                BatteryManager.BATTERY_HEALTH_DEAD -> "dead"
                BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "over_voltage"
                BatteryManager.BATTERY_HEALTH_COLD -> "cold"
                BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "failure"
                else -> null
            }?.lua(),
        "plug" to
            when (battery.plugged) {
                BatteryManager.BATTERY_PLUGGED_AC -> "ac"
                BatteryManager.BATTERY_PLUGGED_USB -> "usb"
                BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
                else -> null
            }?.lua(),
        "temperature_c" to battery.temperatureC?.lua(),
        "voltage_mv" to battery.voltageMv?.lua(),
        "current_ua" to battery.currentUa?.lua(),
        "current_average_ua" to battery.currentAverageUa?.lua(),
        "charge_uah" to battery.chargeCounterUah?.lua(),
        "technology" to battery.technology?.lua(),
        "charging_current_max_ma" to battery.maxChargingCurrentMa?.takeIf { it > 0 }?.lua(),
        "charging_voltage_max_mv" to battery.maxChargingVoltageMv?.takeIf { it > 0 }?.lua(),
    )

private fun samsung(samsung: DeviceInfo.Samsung): LuaValue? =
    samsung
        .takeIf { it.present }
        ?.let {
            record(
                "bsoh_percent" to it.bsohPercent?.lua(),
                "asoc_percent" to it.asocPercent?.lua(),
                "cycles" to it.cycles?.lua(),
                "first_use" to it.firstUse?.lua(),
                "temperature_max_c" to it.maxTemperatureC?.lua(),
                "current_max_ma" to it.maxCurrentMa?.lua(),
            )
        }

private fun usage(usage: DeviceInfo.Usage): LuaValue? =
    usage
        .takeIf { it.present }
        ?.let {
            record(
                "screen_on" to it.screenOn?.lua(),
                "on_battery" to it.onBattery?.lua(),
                "screen_off" to it.screenOff?.lua(),
                "doze" to it.doze?.lua(),
            )
        }

private fun capacity(capacity: DeviceInfo.Capacity): LuaValue? =
    capacity
        .takeIf { it.estimated != null || it.last != null }
        ?.let {
            record(
                "estimated_mah" to it.estimated?.lua(),
                "learned_mah" to it.last?.lua(),
                "learned_min_mah" to it.min?.lua(),
                "learned_max_mah" to it.max?.lua(),
                "rated_mah" to it.rated?.lua(),
                "typical_mah" to it.typical?.lua(),
            )
        }

private fun system(system: DeviceInfo.SystemFacts): LuaValue =
    record(
        "model" to system.model.lua(),
        "android" to system.android.lua(),
        "sdk" to system.sdk.lua(),
        "kernel" to system.kernel.lua(),
        "abi" to system.abi.lua(),
        "cpu_cores" to system.cpuCores.lua(),
        "uptime_ms" to system.uptimeMillis.lua(),
        "memory_used_mb" to system.memoryUsedMb?.lua(),
        "memory_total_mb" to system.memoryTotalMb?.lua(),
        "storage_free_mb" to system.storageFreeMb?.lua(),
        "storage_total_mb" to system.storageTotalMb?.lua(),
    )

private fun shizuku(state: DeviceInfo.ShizukuState): LuaValue =
    record(
        "running" to state.running.lua(),
        "uid" to state.uid?.lua(),
        "start_method" to state.startMethod.lua(),
        "transport" to state.transport.lua(),
        "watchdog" to state.watchdog.lua(),
        "app_in_front" to state.hiddenFor?.lua(),
        "hiding_held" to state.heldSignals.lua { it.lua() },
    )
