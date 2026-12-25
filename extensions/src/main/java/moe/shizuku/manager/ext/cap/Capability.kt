package moe.shizuku.manager.ext.cap

import java.util.concurrent.ConcurrentHashMap

enum class RiskLevel {
    STANDARD,
    ELEVATED,
    HIGH,
}

/**
 * Capability slice an extension may declare in `manifest.lua`.
 *
 * All built-in Kirizuku capabilities are pre-registered in the companion object. Other Shizuku managers embedding
 * `:extensions` can register custom capabilities via [register].
 */
data class Capability(
    val id: String,
    val risk: RiskLevel,
    val label: String,
    val summary: String,
) {
    init {
        require(id.isNotBlank()) { "capability id must not be blank" }
    }

    companion object {
        private val registry = ConcurrentHashMap<String, Capability>()

        fun register(capability: Capability): Capability {
            registry[capability.id] = capability
            return capability
        }

        fun fromId(id: String): Capability? = registry[id]

        val APPS_READ =
            register(Capability("apps.read", RiskLevel.STANDARD, "Read installed apps", "List apps, labels, and users"))
        val APPOPS =
            register(Capability("appops", RiskLevel.ELEVATED, "App Ops", "Read and change per-app operation modes"))
        val FIREWALL =
            register(Capability("firewall", RiskLevel.ELEVATED, "Firewall", "Block or allow app network access"))
        val DISPLAY =
            register(
                Capability("display", RiskLevel.ELEVATED, "Display overrides", "Change resolution, density, and refresh rate")
            )
        val ROTATION =
            register(Capability("rotation", RiskLevel.ELEVATED, "Per-app rotation", "Control orientation overrides"))
        val FORCEDARK =
            register(Capability("forcedark", RiskLevel.ELEVATED, "Force dark", "Toggle per-app HWUI force dark"))
        val RINGER =
            register(Capability("ringer", RiskLevel.ELEVATED, "Ringer control", "Read and set ringer mode"))
        val POWER_ACTIONS =
            register(
                Capability("power.actions", RiskLevel.HIGH, "Power actions", "Reboot, shut down, or turn off screen")
            )
        val POWER_THERMAL =
            register(
                Capability("power.thermal", RiskLevel.ELEVATED, "Power & thermal", "Read thermal telemetry and set power mode")
            )
        val DEVICE_INFO =
            register(
                Capability("device.info", RiskLevel.STANDARD, "Device info", "Read battery, CPU, thermal, and memory stats")
            )
        val MONET =
            register(
                Capability("monet", RiskLevel.ELEVATED, "Color & theme", "Read wallpaper seed and apply Monet overlay settings")
            )
        val ACCESSIBILITY =
            register(
                Capability("accessibility", RiskLevel.ELEVATED, "Accessibility", "List and manage accessibility services")
            )
        val ACTIVITIES =
            register(
                Capability("activities", RiskLevel.ELEVATED, "Activities & intents", "Inspect, launch activities, and send intents")
            )
        val FILES =
            register(Capability("files", RiskLevel.HIGH, "Privileged files", "Read, write, and manage files as shell"))
        val INSTALLER =
            register(Capability("installer", RiskLevel.HIGH, "Package installer", "Inspect and install APK/split bundles"))
        val MERGESPLITS =
            register(
                Capability("mergesplits", RiskLevel.STANDARD, "Merge split APKs", "Merge and sign split APK bundles locally")
            )
        val WIFI =
            register(
                Capability("wifi", RiskLevel.HIGH, "Wi-Fi credentials", "Read saved Wi-Fi networks, connect, export, or forget")
            )
        val LOGCAT =
            register(Capability("logcat", RiskLevel.ELEVATED, "Logcat & logs", "Capture device logcat and read app logs"))
        val QUICKTILES =
            register(
                Capability("quicktiles", RiskLevel.STANDARD, "Quick Settings tiles", "Enable or disable Kirizuku Quick Settings tiles")
            )
        val SHELL =
            register(Capability("shell", RiskLevel.HIGH, "Raw shell", "Run arbitrary commands as the Shizuku shell user"))
        val PREFS =
            register(Capability("prefs", RiskLevel.STANDARD, "Extension preferences", "Store private settings for this extension"))
        val PINS =
            register(Capability("pins", RiskLevel.STANDARD, "Pinned apps", "Read and update shared pinned apps"))
        val SWITCH =
            register(
                Capability("switch", RiskLevel.STANDARD, "Tile & widget switch", "Expose a switch to Quick Settings tiles and widgets")
            )
    }
}
