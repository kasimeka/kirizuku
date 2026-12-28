package moe.shizuku.manager.ext.api

import kotlin.time.Duration.Companion.seconds
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.toolbox.powerthermal.CAP_THRESHOLD_PERCENT
import moe.shizuku.manager.toolbox.powerthermal.ClusterLabel
import moe.shizuku.manager.toolbox.powerthermal.CpuCluster
import moe.shizuku.manager.toolbox.powerthermal.ModeOutcome
import moe.shizuku.manager.toolbox.powerthermal.PowerMode
import moe.shizuku.manager.toolbox.powerthermal.PowerSystem
import moe.shizuku.manager.toolbox.powerthermal.SconfigOutcome
import moe.shizuku.manager.toolbox.powerthermal.Telemetry
import moe.shizuku.manager.toolbox.powerthermal.ThrottleVerdict
import moe.shizuku.manager.toolbox.powerthermal.modeOutcome
import moe.shizuku.manager.toolbox.powerthermal.readCpufreqLines
import moe.shizuku.manager.toolbox.powerthermal.sconfigOutcome
import moe.shizuku.manager.utils.ShizukuShell

private val PROFILES = 0..999
private val READING_PACE = 2.seconds

internal fun thermalApi(): ApiNamespace =
    apiNamespace("thermal") {
        onFollowed("telemetry", { Followed.Reading(READING_PACE) }) {
            requireShizuku()
            readTelemetry()?.lua() ?: refuse(ApiErrorCode.FAILED, "the readings did not come")
        }
        on("set_mode") {
            val mode = args.choice("mode", PowerMode.entries) { it.name.lowercase() }
            requireShizuku()
            PowerSystem.applyMode(ShizukuShell, mode)
            val read = readTelemetry()
            when (modeOutcome(mode, read)) {
                ModeOutcome.Applied -> readBack(confirmed = true, read)
                is ModeOutcome.NotConfirmed -> readBack(confirmed = false, read)
                ModeOutcome.Unreadable -> refuse(ApiErrorCode.FAILED, "the readings did not come")
            }
        }
        on("set_profile") {
            val profile = args.int("profile", PROFILES)
            requireShizuku()
            val written = PowerSystem.writeSconfig(ShizukuShell, profile)
            val read = readTelemetry()
            when (sconfigOutcome(profile, written, read)) {
                SconfigOutcome.Applied -> readBack(confirmed = true, read)
                is SconfigOutcome.NotConfirmed -> readBack(confirmed = false, read)
                SconfigOutcome.WriteFailed -> refuse(ApiErrorCode.FAILED, "the profile can only be written as root")
            }
        }
    }

private fun readTelemetry(): Telemetry? = PowerSystem.read(ShizukuShell, readCpufreqLines())

/** [confirmed] is whether the device says that it does what was asked. */
private fun readBack(confirmed: Boolean, read: Telemetry?): LuaValue =
    record("confirmed" to confirmed.lua(), "telemetry" to read?.lua())

private fun Telemetry.lua(): LuaValue =
    record(
        "uid" to uid?.lua(),
        "can_set_profile" to canWriteSysfs.lua(),
        "mode" to activeMode.name.lowercase().lua(),
        "board_temperature_c" to boardTempC?.lua(),
        "battery_temperature_c" to batteryTempC?.lua(),
        "battery_level" to batteryLevel?.lua(),
        "charging" to charging.lua(),
        "thermal_status" to thermalStatus?.lua(),
        "profile" to sconfig?.lua(),
        "throttle" to throttle.lua(),
        "clusters" to clusters.lua { it.lua() },
    )

private fun ThrottleVerdict.lua(): LuaValue =
    when (this) {
        ThrottleVerdict.None -> record("kind" to "none".lua())
        is ThrottleVerdict.MiThermald ->
            record(
                "kind" to "mi_thermald".lua(),
                "worst_cap_percent" to worstCapPercent.lua(),
                "profile" to sconfig?.lua(),
            )
        is ThrottleVerdict.AndroidHal ->
            record(
                "kind" to "android_hal".lua(),
                "thermal_status" to thermalStatus.lua(),
                "worst_cap_percent" to worstCapPercent?.lua(),
            )
    }

private fun CpuCluster.lua(): LuaValue =
    record(
        "label" to
            when (val label = label) {
                ClusterLabel.Whole -> record("kind" to "whole".lua())
                ClusterLabel.Little -> record("kind" to "little".lua())
                ClusterLabel.Big -> record("kind" to "big".lua())
                ClusterLabel.Prime -> record("kind" to "prime".lua())
                is ClusterLabel.Numbered -> record("kind" to "numbered".lua(), "index" to label.index.lua())
            },
        "first_core" to cores.firstOrNull()?.lua(),
        "last_core" to cores.lastOrNull()?.lua(),
        "governor" to governor?.lua(),
        "now_khz" to curKhz?.lua(),
        "max_khz" to maxKhz?.lua(),
        "hardware_max_khz" to hwMaxKhz.lua(),
        "cap_percent" to capPercent?.lua(),
        "capped" to (capPercent != null && capPercent < CAP_THRESHOLD_PERCENT).lua(),
    )
