package moe.shizuku.manager.ext.cap

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import moe.shizuku.manager.R

internal data class CapabilityText(@param:StringRes val label: Int, @param:StringRes val summary: Int)

internal val CAPABILITY_TEXTS: Map<Capability, CapabilityText> =
    mapOf(
        Capability.APPS_READ to CapabilityText(R.string.capability_apps_read, R.string.capability_apps_read_summary),
        Capability.APPS_MANAGE to
            CapabilityText(R.string.capability_apps_manage, R.string.capability_apps_manage_summary),
        Capability.APPS_MANAGE_KIRIZUKU to
            CapabilityText(R.string.capability_apps_manage_kirizuku, R.string.capability_apps_manage_kirizuku_summary),
        Capability.APPOPS to CapabilityText(R.string.app_ops, R.string.capability_appops_summary),
        Capability.FIREWALL to CapabilityText(R.string.firewall, R.string.capability_firewall_summary),
        Capability.DISPLAY to CapabilityText(R.string.capability_display, R.string.capability_display_summary),
        Capability.ROTATION to CapabilityText(R.string.capability_rotation, R.string.capability_rotation_summary),
        Capability.FORCEDARK to CapabilityText(R.string.capability_forcedark, R.string.capability_forcedark_summary),
        Capability.CLIPBOARD_READ to
            CapabilityText(R.string.capability_clipboard_read, R.string.capability_clipboard_read_summary),
        Capability.RINGER to CapabilityText(R.string.capability_ringer, R.string.capability_ringer_summary),
        Capability.POWER_ACTIONS to
            CapabilityText(R.string.capability_power_actions, R.string.capability_power_actions_summary),
        Capability.POWER_THERMAL to
            CapabilityText(R.string.capability_power_thermal, R.string.capability_power_thermal_summary),
        Capability.DEVICE_INFO to
            CapabilityText(R.string.capability_device_info, R.string.capability_device_info_summary),
        Capability.AUTH to CapabilityText(R.string.grant_auth_title, R.string.capability_auth_summary),
        Capability.LOCKDOWN to CapabilityText(R.string.capability_lockdown, R.string.capability_lockdown_summary),
        Capability.ACCESS_LOG to CapabilityText(R.string.capability_access_log, R.string.capability_access_log_summary),
        Capability.TRIAL to CapabilityText(R.string.capability_trial, R.string.capability_trial_summary),
        Capability.MONET to CapabilityText(R.string.capability_monet, R.string.capability_monet_summary),
        Capability.ACCESSIBILITY to
            CapabilityText(R.string.capability_accessibility, R.string.capability_accessibility_summary),
        Capability.ACCESSIBILITY_ANY_READ to
            CapabilityText(
                R.string.capability_accessibility_any_read,
                R.string.capability_accessibility_any_read_summary,
            ),
        Capability.ACCESSIBILITY_ANY_WRITE to
            CapabilityText(
                R.string.capability_accessibility_any_write,
                R.string.capability_accessibility_any_write_summary,
            ),
        Capability.ACTIVITIES to CapabilityText(R.string.capability_activities, R.string.capability_activities_summary),
        Capability.FILES to CapabilityText(R.string.capability_files, R.string.capability_files_summary),
        Capability.FILES_READ to CapabilityText(R.string.capability_files_read, R.string.capability_files_read_summary),
        Capability.FILES_WRITE to
            CapabilityText(R.string.capability_files_write, R.string.capability_files_write_summary),
        Capability.INSTALLER to CapabilityText(R.string.capability_installer, R.string.capability_installer_summary),
        Capability.MERGESPLITS to
            CapabilityText(R.string.capability_mergesplits, R.string.capability_mergesplits_summary),
        Capability.WIFI to CapabilityText(R.string.capability_wifi, R.string.capability_wifi_summary),
        Capability.LOGCAT to CapabilityText(R.string.capability_logcat, R.string.capability_logcat_summary),
        Capability.QUICKTILES to CapabilityText(R.string.capability_quicktiles, R.string.capability_quicktiles_summary),
        Capability.SHELL to CapabilityText(R.string.capability_shell, R.string.capability_shell_summary),
        Capability.PREFS to CapabilityText(R.string.capability_prefs, R.string.capability_prefs_summary),
        Capability.PINS to CapabilityText(R.string.capability_pins, R.string.capability_pins_summary),
        Capability.APP to CapabilityText(R.string.capability_app, R.string.capability_app_summary),
        Capability.STORAGE to CapabilityText(R.string.capability_storage, R.string.capability_storage_summary),
        Capability.GALLERY to CapabilityText(R.string.capability_gallery, R.string.capability_gallery_summary),
        Capability.SCREENSHOT to CapabilityText(R.string.capability_screenshot, R.string.capability_screenshot_summary),
        Capability.FOREGROUND to CapabilityText(R.string.capability_foreground, R.string.capability_foreground_summary),
        Capability.FOREGROUND_ANY to
            CapabilityText(R.string.capability_foreground_any, R.string.capability_foreground_any_summary),
        Capability.SERVER_EVENTS to
            CapabilityText(R.string.capability_server_events, R.string.capability_server_events_summary),
        Capability.SETTINGS to CapabilityText(R.string.capability_settings, R.string.capability_settings_summary),
        Capability.SETTINGS_ANY_READ to
            CapabilityText(R.string.capability_settings_any_read, R.string.capability_settings_any_read_summary),
        Capability.SETTINGS_ANY_WRITE to
            CapabilityText(R.string.capability_settings_any_write, R.string.capability_settings_any_write_summary),
        Capability.SHORTCUTS to CapabilityText(R.string.capability_shortcuts, R.string.capability_shortcuts_summary),
        Capability.NOTIFICATIONS to
            CapabilityText(R.string.capability_notifications, R.string.capability_notifications_summary),
        Capability.NETWORK_HOLD to
            CapabilityText(R.string.capability_network_hold, R.string.capability_network_hold_summary),
        Capability.FIREWALL_ROOT to
            CapabilityText(R.string.capability_firewall_root, R.string.capability_firewall_root_summary),
        Capability.POWER_CONTROL to
            CapabilityText(R.string.capability_power_control, R.string.capability_power_control_summary),
        Capability.FILES_PROFILES to
            CapabilityText(R.string.capability_files_profiles, R.string.capability_files_profiles_summary),
        Capability.PROFILES_MANAGE to
            CapabilityText(R.string.capability_profiles_manage, R.string.capability_profiles_manage_summary),
        Capability.PROFILES_CROSSING to
            CapabilityText(R.string.capability_profiles_crossing, R.string.capability_profiles_crossing_summary),
        Capability.FILES_ROOT to CapabilityText(R.string.capability_files_root, R.string.capability_files_root_summary),
        Capability.SCREENSHOT_SECURE to
            CapabilityText(R.string.capability_screenshot_secure, R.string.capability_screenshot_secure_summary),
        Capability.SWITCH to CapabilityText(R.string.capability_switch, R.string.capability_switch_summary),
    )

/** A capability that another app registered has only the text it was registered with. */
@Composable
internal fun Capability.shownLabel(): String = CAPABILITY_TEXTS[this]?.let { stringResource(it.label) } ?: label

@Composable
internal fun Capability.shownSummary(): String = CAPABILITY_TEXTS[this]?.let { stringResource(it.summary) } ?: summary
