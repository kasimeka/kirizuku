package moe.shizuku.manager.ext.api

import kotlin.math.roundToInt
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.utils.runShellCommand

private val PIXELS = 320..5000
private val DENSITY = 100..1000
private val REFRESH_HZ = 24..240
private val PLAUSIBLE_HZ = 1..240

/** What can be put back to the device's own. */
private enum class Override(val resetCommand: String) {
    SIZE("wm size reset"),
    DENSITY("wm density reset"),
    MIN_REFRESH("settings delete system min_refresh_rate"),
    MAX_REFRESH("settings delete system peak_refresh_rate"),
}

internal fun displayApi(): ApiNamespace =
    apiNamespace("display") {
        on("status") {
            requireShizuku()
            record(
                "size" to
                    wm("size", "(\\d+)x(\\d+)")?.let { (width, height) ->
                        record("width" to width.lua(), "height" to height.lua())
                    },
                "density" to wm("density", "(\\d+)")?.single()?.lua(),
                "min_refresh_hz" to refreshSetting("min_refresh_rate")?.lua(),
                "max_refresh_hz" to refreshSetting("peak_refresh_rate")?.lua(),
                "refresh_rates" to refreshRates().lua { it.lua() },
            )
        }
        on("set_size") { apply("wm size ${args.int("width", PIXELS)}x${args.int("height", PIXELS)}") }
        on("set_density") { apply("wm density ${args.int("density", DENSITY)}") }
        on("set_min_refresh") { apply("settings put system min_refresh_rate ${args.int("hz", REFRESH_HZ)}") }
        on("set_max_refresh") { apply("settings put system peak_refresh_rate ${args.int("hz", REFRESH_HZ)}") }
        on("reset") { apply(args.choice("override", Override.entries) { it.name.lowercase() }.resetCommand) }
    }

private fun apply(command: String): LuaValue {
    requireShizuku()
    val output = runShellCommand("$command; echo EXIT:\$?").orEmpty()
    return changed(output.lineSequence().any { it.trim() == "EXIT:0" }, "Android refused it")
}

/** The numbers of `wm [what]`: the override when there is one, else the panel's own. */
private fun wm(what: String, numbers: String): List<Int>? {
    val output = runShellCommand("wm $what").orEmpty()
    return listOf("Override", "Physical")
        .firstNotNullOfOrNull { Regex("$it $what: $numbers").find(output) }
        ?.groupValues
        ?.drop(1)
        ?.map(String::toInt)
}

private fun refreshSetting(name: String): Double? =
    runShellCommand("settings get system $name")?.trim()?.toDoubleOrNull()

private fun refreshRates(): List<Int> =
    Regex("fps=([0-9.]+)")
        .findAll(runShellCommand("dumpsys display").orEmpty())
        .mapNotNull { it.groupValues[1].toDoubleOrNull()?.roundToInt() }
        .filter { it in PLAUSIBLE_HZ }
        .distinct()
        .sorted()
        .toList()
