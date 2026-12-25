package moe.shizuku.manager.ext.cap

enum class RiskLevel {
    STANDARD,
    ELEVATED,
    HIGH,
}

/** Closed set of capability slices an extension may declare in `manifest.lua`. */
enum class Capability(val id: String, val risk: RiskLevel, val label: String, val summary: String) {
    APPS_READ("apps.read", RiskLevel.STANDARD, "Read installed apps", "List apps, labels, and users"),
    APPS_MANAGE(
        "apps.manage",
        RiskLevel.HIGH,
        "Manage apps",
        "Force-stop, disable, suspend, clear, or uninstall apps",
    ),
    APPOPS("appops", RiskLevel.ELEVATED, "App Ops", "Read and change per-app operation modes"),
    FIREWALL("firewall", RiskLevel.ELEVATED, "Firewall", "Block or allow app network access"),
    SETTINGS_READ("settings.read", RiskLevel.STANDARD, "Read settings", "Read Android system, secure, and global settings"),
    SETTINGS_WRITE("settings.write", RiskLevel.HIGH, "Write settings", "Modify Android system, secure, and global settings"),
    DISPLAY("display", RiskLevel.ELEVATED, "Display overrides", "Change resolution, density, and refresh rate"),
    ROTATION("rotation", RiskLevel.ELEVATED, "Per-app rotation", "Control orientation overrides"),
    FORCEDARK("forcedark", RiskLevel.ELEVATED, "Force dark", "Toggle per-app HWUI force dark"),
    RINGER("ringer", RiskLevel.ELEVATED, "Ringer control", "Read and set ringer mode"),
    POWER_ACTIONS("power.actions", RiskLevel.HIGH, "Power actions", "Reboot, shut down, or turn off screen"),
    POWER_THERMAL("power.thermal", RiskLevel.ELEVATED, "Power & thermal", "Read thermal telemetry and set power mode"),
    DEVICE_INFO("device.info", RiskLevel.STANDARD, "Device info", "Read battery, CPU, thermal, and memory stats"),
    MONET("monet", RiskLevel.ELEVATED, "Color & theme", "Read wallpaper seed and apply Monet overlay settings"),
    ACCESSIBILITY("accessibility", RiskLevel.ELEVATED, "Accessibility", "List and manage accessibility services"),
    ACTIVITIES("activities", RiskLevel.ELEVATED, "Activities & intents", "Inspect, launch activities, and send intents"),
    FILES("files", RiskLevel.HIGH, "Privileged files", "Read, write, and manage files as shell"),
    INSTALLER("installer", RiskLevel.HIGH, "Package installer", "Inspect and install APK/split bundles"),
    MERGESPLITS("mergesplits", RiskLevel.STANDARD, "Merge split APKs", "Merge and sign split APK bundles locally"),
    WIFI("wifi", RiskLevel.HIGH, "Wi-Fi credentials", "Read saved Wi-Fi networks, connect, export, or forget"),
    LOGCAT("logcat", RiskLevel.ELEVATED, "Logcat & logs", "Capture device logcat and read app logs"),
    QUICKTILES("quicktiles", RiskLevel.STANDARD, "Quick Settings tiles", "Enable or disable Kirizuku Quick Settings tiles"),
    SHELL("shell", RiskLevel.HIGH, "Raw shell", "Run arbitrary commands as the Shizuku shell user"),
    PREFS("prefs", RiskLevel.STANDARD, "Extension preferences", "Store private settings for this extension"),
    PINS("pins", RiskLevel.STANDARD, "Pinned apps", "Read and update shared pinned apps"),
    GATES("gates", RiskLevel.STANDARD, "Feature gates", "Manage reversible master switches"),
    SWITCH("switch", RiskLevel.STANDARD, "Tile & widget switch", "Expose a switch to Quick Settings tiles and widgets");

    companion object {
        private val BY_ID: Map<String, Capability> = entries.associateBy { it.id }

        fun fromId(id: String): Capability? = BY_ID[id]
    }
}
