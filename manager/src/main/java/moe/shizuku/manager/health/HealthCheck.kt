package moe.shizuku.manager.health

import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.DebugSwitchState

enum class HealthStatus {
    OK,
    NEEDS_ATTENTION,
    UNKNOWN,
}

sealed interface DeveloperOptionsState {
    data object On : DeveloperOptionsState

    data object Off : DeveloperOptionsState

    data object IntentionallyOff : DeveloperOptionsState

    data object Unknown : DeveloperOptionsState
}

sealed interface ExactAlarmState {
    data object NotRequired : ExactAlarmState

    data object Allowed : ExactAlarmState

    data object Missing : ExactAlarmState
}

sealed interface LocalNetworkState {
    data object NotRequired : LocalNetworkState

    data object Granted : LocalNetworkState

    data object Missing : LocalNetworkState
}

sealed interface HealthAction {
    data object OpenDeveloperOptions : HealthAction

    data object OpenWirelessDebugging : HealthAction

    data object OpenPermissions : HealthAction

    data object FixBattery : HealthAction

    data object OpenAppInfo : HealthAction

    data object OpenNotifications : HealthAction

    data object OpenExactAlarms : HealthAction

    data object RequestLocalNetwork : HealthAction
}

enum class HealthCheckId {
    SERVICE,
    DEVELOPER_OPTIONS,
    WIRELESS_DEBUGGING,
    USB_DEBUGGING,
    WRITE_SECURE_SETTINGS,
    BATTERY_OPTIMIZATION,
    BACKGROUND_RESTRICTION,
    AUTOSTART,
    MIUI_MOBILE_DATA,
    NOTIFICATIONS,
    EXACT_ALARMS,
    LOCAL_NETWORK,
}

enum class HealthDetail {
    SERVICE_RUNNING,
    SERVICE_STOPPED,
    DEVELOPER_ON,
    DEVELOPER_OFF,
    DEVELOPER_INTENTIONALLY_OFF,
    SWITCH_UNKNOWN,
    WIRELESS_ON,
    WIRELESS_OFF_REQUIRED,
    WIRELESS_OFF_NOT_REQUIRED,
    USB_ON,
    USB_OFF_REQUIRED,
    USB_OFF_NOT_REQUIRED,
    WRITE_SECURE_GRANTED,
    WRITE_SECURE_MISSING,
    BATTERY_UNRESTRICTED,
    BATTERY_OPTIMIZED,
    BACKGROUND_UNRESTRICTED,
    BACKGROUND_RESTRICTED,
    AUTOSTART_MANUAL,
    MIUI_MOBILE_DATA_MANUAL,
    NOTIFICATIONS_ALLOWED,
    NOTIFICATIONS_BLOCKED,
    EXACT_ALARM_ALLOWED,
    EXACT_ALARM_MISSING,
    EXACT_ALARM_NOT_REQUIRED,
    LOCAL_NETWORK_GRANTED,
    LOCAL_NETWORK_MISSING,
}

data class HealthSnapshot(
    val running: Boolean,
    val method: ShizukuSettings.StartMethod,
    val developerOptions: DeveloperOptionsState,
    val usbDebugging: DebugSwitchState,
    val wirelessDebugging: DebugSwitchState,
    val writeSecureSettings: Boolean,
    val batteryUnrestricted: Boolean,
    val backgroundRestricted: Boolean,
    val notificationsAllowed: Boolean,
    val exactAlarms: ExactAlarmState,
    val localNetwork: LocalNetworkState,
    val miui: Boolean,
)

data class HealthEntry(
    val id: HealthCheckId,
    val status: HealthStatus,
    val detail: HealthDetail,
    val action: HealthAction? = null,
)

fun developerOptionsStateOf(state: DebugSwitchState, intentionallyOff: Boolean): DeveloperOptionsState =
    when (state) {
        DebugSwitchState.ON -> DeveloperOptionsState.On
        DebugSwitchState.UNKNOWN -> DeveloperOptionsState.Unknown
        DebugSwitchState.OFF ->
            if (intentionallyOff) DeveloperOptionsState.IntentionallyOff else DeveloperOptionsState.Off
    }

fun healthStatusForSwitch(
    state: DebugSwitchState,
    required: Boolean,
    intentionallyOff: Boolean = false,
): HealthStatus =
    when (state) {
        DebugSwitchState.ON -> HealthStatus.OK
        DebugSwitchState.UNKNOWN -> HealthStatus.UNKNOWN
        DebugSwitchState.OFF ->
            if (intentionallyOff || !required) HealthStatus.OK else HealthStatus.NEEDS_ATTENTION
    }

fun evaluateHealth(snapshot: HealthSnapshot): List<HealthEntry> {
    val (wirelessRequired, usbRequired) =
        when (snapshot.method) {
            ShizukuSettings.StartMethod.WIRELESS,
            ShizukuSettings.StartMethod.LOOPBACK -> true to false
            ShizukuSettings.StartMethod.USB -> false to true
        }
    return buildList {
        add(
            HealthEntry(
                id = HealthCheckId.SERVICE,
                status = if (snapshot.running) HealthStatus.OK else HealthStatus.NEEDS_ATTENTION,
                detail = if (snapshot.running) HealthDetail.SERVICE_RUNNING else HealthDetail.SERVICE_STOPPED,
            )
        )
        add(developerOptionsEntry(snapshot.developerOptions))
        add(wirelessDebuggingEntry(snapshot.wirelessDebugging, wirelessRequired))
        add(usbDebuggingEntry(snapshot.usbDebugging, usbRequired))
        add(
            HealthEntry(
                id = HealthCheckId.WRITE_SECURE_SETTINGS,
                status = if (snapshot.writeSecureSettings) HealthStatus.OK else HealthStatus.NEEDS_ATTENTION,
                detail =
                    if (snapshot.writeSecureSettings) HealthDetail.WRITE_SECURE_GRANTED
                    else HealthDetail.WRITE_SECURE_MISSING,
                action = if (snapshot.writeSecureSettings) null else HealthAction.OpenPermissions,
            )
        )
        add(
            HealthEntry(
                id = HealthCheckId.BATTERY_OPTIMIZATION,
                status = if (snapshot.batteryUnrestricted) HealthStatus.OK else HealthStatus.NEEDS_ATTENTION,
                detail =
                    if (snapshot.batteryUnrestricted) HealthDetail.BATTERY_UNRESTRICTED
                    else HealthDetail.BATTERY_OPTIMIZED,
                action = if (snapshot.batteryUnrestricted) null else HealthAction.FixBattery,
            )
        )
        add(
            HealthEntry(
                id = HealthCheckId.BACKGROUND_RESTRICTION,
                status = if (snapshot.backgroundRestricted) HealthStatus.NEEDS_ATTENTION else HealthStatus.OK,
                detail =
                    if (snapshot.backgroundRestricted) HealthDetail.BACKGROUND_RESTRICTED
                    else HealthDetail.BACKGROUND_UNRESTRICTED,
                action = if (snapshot.backgroundRestricted) HealthAction.OpenAppInfo else null,
            )
        )
        add(
            HealthEntry(
                id = HealthCheckId.AUTOSTART,
                status = HealthStatus.UNKNOWN,
                detail = HealthDetail.AUTOSTART_MANUAL,
                action = HealthAction.OpenAppInfo,
            )
        )
        if (snapshot.miui) {
            add(
                HealthEntry(
                    id = HealthCheckId.MIUI_MOBILE_DATA,
                    status = HealthStatus.UNKNOWN,
                    detail = HealthDetail.MIUI_MOBILE_DATA_MANUAL,
                    action = HealthAction.OpenAppInfo,
                )
            )
        }
        add(
            HealthEntry(
                id = HealthCheckId.NOTIFICATIONS,
                status = if (snapshot.notificationsAllowed) HealthStatus.OK else HealthStatus.NEEDS_ATTENTION,
                detail =
                    if (snapshot.notificationsAllowed) HealthDetail.NOTIFICATIONS_ALLOWED
                    else HealthDetail.NOTIFICATIONS_BLOCKED,
                action = if (snapshot.notificationsAllowed) null else HealthAction.OpenNotifications,
            )
        )
        add(exactAlarmsEntry(snapshot.exactAlarms))
        localNetworkEntry(snapshot.localNetwork)?.let(::add)
    }
}

private fun developerOptionsEntry(state: DeveloperOptionsState): HealthEntry =
    when (state) {
        DeveloperOptionsState.On ->
            HealthEntry(
                id = HealthCheckId.DEVELOPER_OPTIONS,
                status = HealthStatus.OK,
                detail = HealthDetail.DEVELOPER_ON,
            )
        DeveloperOptionsState.IntentionallyOff ->
            HealthEntry(
                id = HealthCheckId.DEVELOPER_OPTIONS,
                status = HealthStatus.OK,
                detail = HealthDetail.DEVELOPER_INTENTIONALLY_OFF,
            )
        DeveloperOptionsState.Off ->
            HealthEntry(
                id = HealthCheckId.DEVELOPER_OPTIONS,
                status = HealthStatus.NEEDS_ATTENTION,
                detail = HealthDetail.DEVELOPER_OFF,
                action = HealthAction.OpenDeveloperOptions,
            )
        DeveloperOptionsState.Unknown ->
            HealthEntry(
                id = HealthCheckId.DEVELOPER_OPTIONS,
                status = HealthStatus.UNKNOWN,
                detail = HealthDetail.SWITCH_UNKNOWN,
                action = HealthAction.OpenDeveloperOptions,
            )
    }

private fun wirelessDebuggingEntry(state: DebugSwitchState, required: Boolean): HealthEntry {
    val status = healthStatusForSwitch(state, required)
    val detail =
        when (state) {
            DebugSwitchState.ON -> HealthDetail.WIRELESS_ON
            DebugSwitchState.UNKNOWN -> HealthDetail.SWITCH_UNKNOWN
            DebugSwitchState.OFF ->
                if (required) HealthDetail.WIRELESS_OFF_REQUIRED else HealthDetail.WIRELESS_OFF_NOT_REQUIRED
        }
    return HealthEntry(
        id = HealthCheckId.WIRELESS_DEBUGGING,
        status = status,
        detail = detail,
        action = if (status == HealthStatus.OK) null else HealthAction.OpenWirelessDebugging,
    )
}

private fun usbDebuggingEntry(state: DebugSwitchState, required: Boolean): HealthEntry {
    val status = healthStatusForSwitch(state, required)
    val detail =
        when (state) {
            DebugSwitchState.ON -> HealthDetail.USB_ON
            DebugSwitchState.UNKNOWN -> HealthDetail.SWITCH_UNKNOWN
            DebugSwitchState.OFF ->
                if (required) HealthDetail.USB_OFF_REQUIRED else HealthDetail.USB_OFF_NOT_REQUIRED
        }
    return HealthEntry(
        id = HealthCheckId.USB_DEBUGGING,
        status = status,
        detail = detail,
        action = if (status == HealthStatus.OK) null else HealthAction.OpenDeveloperOptions,
    )
}

private fun exactAlarmsEntry(state: ExactAlarmState): HealthEntry =
    when (state) {
        ExactAlarmState.Allowed ->
            HealthEntry(
                id = HealthCheckId.EXACT_ALARMS,
                status = HealthStatus.OK,
                detail = HealthDetail.EXACT_ALARM_ALLOWED,
            )
        ExactAlarmState.Missing ->
            HealthEntry(
                id = HealthCheckId.EXACT_ALARMS,
                status = HealthStatus.NEEDS_ATTENTION,
                detail = HealthDetail.EXACT_ALARM_MISSING,
                action = HealthAction.OpenExactAlarms,
            )
        ExactAlarmState.NotRequired ->
            HealthEntry(
                id = HealthCheckId.EXACT_ALARMS,
                status = HealthStatus.OK,
                detail = HealthDetail.EXACT_ALARM_NOT_REQUIRED,
            )
    }

private fun localNetworkEntry(state: LocalNetworkState): HealthEntry? =
    when (state) {
        LocalNetworkState.NotRequired -> null
        LocalNetworkState.Granted ->
            HealthEntry(
                id = HealthCheckId.LOCAL_NETWORK,
                status = HealthStatus.OK,
                detail = HealthDetail.LOCAL_NETWORK_GRANTED,
            )
        LocalNetworkState.Missing ->
            HealthEntry(
                id = HealthCheckId.LOCAL_NETWORK,
                status = HealthStatus.NEEDS_ATTENTION,
                detail = HealthDetail.LOCAL_NETWORK_MISSING,
                action = HealthAction.RequestLocalNetwork,
            )
    }
