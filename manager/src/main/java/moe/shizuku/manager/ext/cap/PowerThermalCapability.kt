package moe.shizuku.manager.ext.cap

import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.toolbox.powerthermal.CAP_THRESHOLD_PERCENT
import moe.shizuku.manager.toolbox.powerthermal.ClusterLabel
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
import moe.shizuku.manager.utils.ShizukuStateMachine

/** Capability provider for `power.thermal` (MIUI/Android power modes, thermal telemetry, root sconfig). */
class PowerThermalCapability : CapabilityProvider {
    override val capability: Capability = Capability.POWER_THERMAL
    override val sliceName: String = "power.thermal"

    override fun requiresRuntimeGrant(method: String): Boolean = method != "read_telemetry"

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val m = args.asMapOrNull().orEmpty()
        return when (method) {
            "read_telemetry" -> readSnapshot()
            "apply_mode" -> {
                val modeId = m["mode"].asStrOrNull()?.uppercase() ?: return LuaValue.map("outcome" to LuaValue.Str("unreadable"))
                val mode = PowerMode.entries.firstOrNull { it.name == modeId }
                    ?: return LuaValue.map("outcome" to LuaValue.Str("unreadable"))
                PowerSystem.applyMode(ShizukuShell, mode)
                val read = PowerSystem.read(ShizukuShell, readCpufreqLines())
                when (val outcome = modeOutcome(mode, read)) {
                    ModeOutcome.Applied ->
                        LuaValue.map(
                            "outcome" to LuaValue.Str("applied"),
                            "telemetry" to (read?.let(::encodeTelemetry) ?: LuaValue.Nil),
                        )
                    is ModeOutcome.NotConfirmed ->
                        LuaValue.map(
                            "outcome" to LuaValue.Str("not_confirmed"),
                            "active_mode" to LuaValue.Str(outcome.active.name.lowercase()),
                            "telemetry" to (read?.let(::encodeTelemetry) ?: LuaValue.Nil),
                        )
                    ModeOutcome.Unreadable -> LuaValue.map("outcome" to LuaValue.Str("unreadable"))
                }
            }
            "apply_sconfig" -> {
                val value = m["value"].asIntOrNull() ?: return LuaValue.map("outcome" to LuaValue.Str("write_failed"))
                val written = PowerSystem.writeSconfig(ShizukuShell, value)
                val read = PowerSystem.read(ShizukuShell, readCpufreqLines())
                when (val outcome = sconfigOutcome(value, written, read)) {
                    SconfigOutcome.Applied ->
                        LuaValue.map(
                            "outcome" to LuaValue.Str("applied"),
                            "telemetry" to (read?.let(::encodeTelemetry) ?: LuaValue.Nil),
                        )
                    is SconfigOutcome.NotConfirmed ->
                        LuaValue.map(
                            "outcome" to LuaValue.Str("not_confirmed"),
                            "read" to (outcome.read?.let(LuaValue::of) ?: LuaValue.Nil),
                            "telemetry" to (read?.let(::encodeTelemetry) ?: LuaValue.Nil),
                        )
                    SconfigOutcome.WriteFailed -> LuaValue.map("outcome" to LuaValue.Str("write_failed"))
                }
            }
            else -> throw IllegalArgumentException("unknown power.thermal method: $method")
        }
    }

    private fun readSnapshot(): LuaValue {
        ShizukuStateMachine.update()
        if (!ShizukuStateMachine.isRunning()) {
            return LuaValue.map("status" to LuaValue.Str("no_shizuku"))
        }
        val read = PowerSystem.read(ShizukuShell, readCpufreqLines())
            ?: return LuaValue.map("status" to LuaValue.Str("failed"))
        return LuaValue.map(
            "status" to LuaValue.Str("ok"),
            "telemetry" to encodeTelemetry(read),
        )
    }

    private fun encodeTelemetry(t: Telemetry): LuaValue {
        val verdict =
            when (val v = t.throttle) {
                ThrottleVerdict.None -> LuaValue.map("kind" to LuaValue.Str("none"))
                is ThrottleVerdict.MiThermald ->
                    LuaValue.map(
                        "kind" to LuaValue.Str("mi_thermald"),
                        "worst_cap" to LuaValue.of(v.worstCapPercent),
                        "sconfig" to (v.sconfig?.let(LuaValue::of) ?: LuaValue.Nil),
                    )
                is ThrottleVerdict.AndroidHal ->
                    LuaValue.map(
                        "kind" to LuaValue.Str("android_hal"),
                        "thermal_status" to LuaValue.of(v.thermalStatus),
                        "worst_cap" to (v.worstCapPercent?.let(LuaValue::of) ?: LuaValue.Nil),
                    )
            }
        val clusters =
            t.clusters.map { c ->
                val labelKind =
                    when (val l = c.label) {
                        ClusterLabel.Whole -> "whole"
                        ClusterLabel.Little -> "little"
                        ClusterLabel.Big -> "big"
                        ClusterLabel.Prime -> "prime"
                        is ClusterLabel.Numbered -> "numbered"
                    }
                LuaValue.map(
                    "label_kind" to LuaValue.Str(labelKind),
                    "label_index" to
                        ((c.label as? ClusterLabel.Numbered)?.index?.let(LuaValue::of) ?: LuaValue.Nil),
                    "first_core" to (c.cores.firstOrNull()?.let(LuaValue::of) ?: LuaValue.Nil),
                    "last_core" to (c.cores.lastOrNull()?.let(LuaValue::of) ?: LuaValue.Nil),
                    "governor" to (c.governor?.let(LuaValue::Str) ?: LuaValue.Nil),
                    "max_khz" to (c.maxKhz?.let(LuaValue::of) ?: LuaValue.Nil),
                    "hw_max_khz" to LuaValue.of(c.hwMaxKhz),
                    "cur_khz" to (c.curKhz?.let(LuaValue::of) ?: LuaValue.Nil),
                    "cap_percent" to (c.capPercent?.let(LuaValue::of) ?: LuaValue.Nil),
                    "capped" to LuaValue.Bool(c.capPercent != null && c.capPercent < CAP_THRESHOLD_PERCENT),
                )
            }
        return LuaValue.map(
            "uid" to (t.uid?.let(LuaValue::of) ?: LuaValue.Nil),
            "can_write_sysfs" to LuaValue.Bool(t.canWriteSysfs),
            "active_mode" to LuaValue.Str(t.activeMode.name.lowercase()),
            "board_temp_c" to (t.boardTempC?.let { LuaValue.of(it) } ?: LuaValue.Nil),
            "battery_temp_c" to (t.batteryTempC?.let { LuaValue.of(it) } ?: LuaValue.Nil),
            "battery_level" to (t.batteryLevel?.let(LuaValue::of) ?: LuaValue.Nil),
            "charging" to LuaValue.Bool(t.charging),
            "thermal_status" to (t.thermalStatus?.let(LuaValue::of) ?: LuaValue.Nil),
            "sconfig" to (t.sconfig?.let(LuaValue::of) ?: LuaValue.Nil),
            "throttle" to verdict,
            "clusters" to LuaValue.Array(clusters),
        )
    }
}
