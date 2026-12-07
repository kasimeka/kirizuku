package moe.shizuku.manager.module

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** The WebUI bridge's rules, away from the WebView so they can be tested. A disabled module gets nothing. */
object ModuleWebUi {

    /** Full access, and declared in `module.prop` or trusted: the format's own `permissions.webBridge` rule. */
    fun canUseShellBridge(
        module: AdbModule,
        mode: ModuleAccessMode,
        trusted: Boolean = false,
    ): Boolean = module.enabled && mode == ModuleAccessMode.FULL && (module.prop.usesShellBridge || trusted)

    /** Full access with background actions allowed; never under Safe. */
    fun canRunService(
        module: AdbModule,
        mode: ModuleAccessMode,
        backgroundAllowed: Boolean,
    ): Boolean = module.enabled && mode == ModuleAccessMode.FULL && backgroundAllowed

    /** Only a whole-number `timeoutSeconds` is honoured; anything else is refused by name rather than ignored. */
    sealed interface Options {
        /** Already clamped to the format's range. */
        data class Supported(val timeoutSeconds: Int) : Options

        data class Refused(val reason: String) : Options
    }

    /** Defaults to the script timeout, as `exec()`. */
    fun optionsFrom(optionsJson: String?): Options {
        val json =
            optionsJson?.takeIf { it.isNotBlank() } ?: return Options.Supported(ModuleRunLimits.SCRIPT_TIMEOUT_SECONDS)

        val unsupported = unsupportedOption(json)
        return if (unsupported != null) {
            Options.Refused("This bridge does not support the $unsupported option.")
        } else {
            optionsIn(json)
        }
    }

    private fun optionsIn(json: String): Options {
        val element =
            runCatching { Json.parseToJsonElement(json) }.getOrNull()
                ?: return Options.Refused("The options are not a JSON object this bridge can read.")

        return timeoutFrom((element as? JsonObject)?.get("timeoutSeconds"))
    }

    private fun timeoutFrom(requested: JsonElement?): Options {
        if (requested == null || requested is JsonNull) return Options.Supported(ModuleRunLimits.SCRIPT_TIMEOUT_SECONDS)

        val seconds = (requested as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
        return if (seconds == null) {
            Options.Refused("The timeoutSeconds option must be a whole number of seconds.")
        } else {
            Options.Supported(
                seconds.coerceIn(ModuleRunLimits.MIN_WEB_UI_TIMEOUT_SECONDS, ModuleRunLimits.MAX_WEB_UI_TIMEOUT_SECONDS)
            )
        }
    }

    /**
     * The documented flat fields plus `permissions`, which other implementations' pages read. `webNetwork` and
     * `webDownload` are always false: pages have no network.
     */
    fun moduleInfoJson(
        module: AdbModule,
        mode: ModuleAccessMode,
        trusted: Boolean,
        backgroundAllowed: Boolean = false,
    ): String =
        buildJsonObject {
                put("id", module.id)
                put("name", module.name)
                put("version", module.prop.version)
                put("versionCode", module.prop.versionCode)
                put("author", module.prop.author)
                put("description", module.prop.description)
                put("enabled", module.enabled)
                put("accessMode", mode.value)
                put("trusted", trusted)
                put("moduleDir", module.directory.absolutePath)
                put("shellBridge", canUseShellBridge(module, mode, trusted))

                put("ok", true)
                put("webRoot", module.webRoot?.absolutePath.orEmpty())
                put("background", backgroundAllowed)
                putJsonObject("permissions") {
                    put("action", module.enabled)
                    put("service", canRunService(module, mode, backgroundAllowed))
                    put("webBridge", canUseShellBridge(module, mode, trusted))
                    put("webNetwork", false)
                    put("webDownload", false)
                    put("declaresShellBridge", module.prop.usesShellBridge)
                }
            }
            .toString()

    /** `ok`: exited zero and did not time out. */
    fun execResultJson(result: ModuleActionResult, timedOut: Boolean): String =
        buildJsonObject {
                put("ok", result.exitCode == 0 && !timedOut)
                put("exitCode", result.exitCode)
                put("stdout", result.stdout)
                put("stderr", result.stderr)
                put("timedOut", timedOut)
            }
            .toString()

    fun refusedJson(reason: String): String =
        buildJsonObject {
                put("ok", false)
                put("exitCode", -1)
                put("stdout", "")
                put("stderr", reason)
                put("timedOut", false)
            }
            .toString()

    fun ackJson(): String = buildJsonObject { put("ok", true) }.toString()
}
