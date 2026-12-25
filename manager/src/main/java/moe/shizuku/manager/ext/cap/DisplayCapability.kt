package moe.shizuku.manager.ext.cap

import kotlin.math.roundToInt
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.ShizukuStateMachine.State
import moe.shizuku.manager.utils.runShellCommand

/** Scoped display override capability (`wm size`, `wm density`, `settings ... refresh_rate`). */
class DisplayCapability : CapabilityProvider {
    override val capability: Capability = Capability.DISPLAY
    override val sliceName: String = "display"

    override fun requiresRuntimeGrant(method: String): Boolean = method != "read"

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val map = args.asMapOrNull().orEmpty()
        return when (method) {
            "read" -> read()
            "set_size" -> {
                val width = requireNotNull(map["width"].asIntOrNull()) { "width is required" }
                val height = requireNotNull(map["height"].asIntOrNull()) { "height is required" }
                require(width in SIZE_RANGE && height in SIZE_RANGE) { "size out of bounds" }
                LuaValue.Bool(send("wm size ${width}x$height"))
            }
            "reset_size" -> LuaValue.Bool(send("wm size reset"))
            "set_density" -> {
                val density = requireNotNull(map["density"].asIntOrNull()) { "density is required" }
                require(density in DENSITY_RANGE) { "density out of bounds" }
                LuaValue.Bool(send("wm density $density"))
            }
            "reset_density" -> LuaValue.Bool(send("wm density reset"))
            "set_min_refresh" -> {
                val hz = requireNotNull(map["hz"].asIntOrNull()) { "hz is required" }
                require(hz in REFRESH_RANGE) { "refresh rate out of bounds" }
                LuaValue.Bool(send("settings put system min_refresh_rate $hz"))
            }
            "reset_min_refresh" -> LuaValue.Bool(send("settings delete system min_refresh_rate"))
            "set_max_refresh" -> {
                val hz = requireNotNull(map["hz"].asIntOrNull()) { "hz is required" }
                require(hz in REFRESH_RANGE) { "refresh rate out of bounds" }
                LuaValue.Bool(send("settings put system peak_refresh_rate $hz"))
            }
            "reset_max_refresh" -> LuaValue.Bool(send("settings delete system peak_refresh_rate"))
            else -> throw IllegalArgumentException("unknown display method: $method")
        }
    }

    private fun read(): LuaValue {
        if (ShizukuStateMachine.update() != State.RUNNING) {
            return LuaValue.map("running" to LuaValue.Bool(false))
        }
        val size = parseWm(runShellCommand("wm size"), "Override size: (\\d+x\\d+)", "Physical size: (\\d+x\\d+)")
        val density = parseWm(runShellCommand("wm density"), "Override density: (\\d+)", "Physical density: (\\d+)")
        val minHz = parseSetting(runShellCommand("settings get system min_refresh_rate"))
        val maxHz = parseSetting(runShellCommand("settings get system peak_refresh_rate"))
        val modes = parseRefreshRates(runShellCommand("dumpsys display"))
        return LuaValue.map(
            "running" to LuaValue.Bool(true),
            "size" to (size?.let(LuaValue::of) ?: LuaValue.Nil),
            "density" to (density?.let(LuaValue::of) ?: LuaValue.Nil),
            "min_hz" to (minHz?.let(LuaValue::of) ?: LuaValue.Nil),
            "max_hz" to (maxHz?.let(LuaValue::of) ?: LuaValue.Nil),
            "modes" to LuaValue.Array(modes.map(LuaValue::of)),
        )
    }

    private fun send(command: String): Boolean {
        if (ShizukuStateMachine.update() != State.RUNNING) return false
        val output = runShellCommand("$command; echo EXIT:\$?") ?: return false
        return output.lineSequence().any { it.trim() == "EXIT:0" }
    }

    private fun parseWm(output: String?, overridePattern: String, physicalPattern: String): String? {
        val text = output ?: return null
        return Regex(overridePattern).find(text)?.groupValues?.get(1)
            ?: Regex(physicalPattern).find(text)?.groupValues?.get(1)
    }

    private fun parseSetting(output: String?): String? = output?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

    private fun parseRefreshRates(output: String?): List<Int> =
        output
            ?.let { text -> Regex("fps=([0-9.]+)").findAll(text) }
            ?.mapNotNull { it.groupValues[1].toFloatOrNull()?.roundToInt() }
            ?.filter { it in PLAUSIBLE_RATES }
            ?.distinct()
            ?.sorted()
            ?.toList() ?: emptyList()

    private companion object {
        val SIZE_RANGE = 320..5000
        val DENSITY_RANGE = 100..1000
        val REFRESH_RANGE = 24..240
        val PLAUSIBLE_RATES = 1..240
    }
}
