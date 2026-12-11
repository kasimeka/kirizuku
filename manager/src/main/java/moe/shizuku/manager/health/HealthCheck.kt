package moe.shizuku.manager.health

enum class HealthStatus {
    OK,
    NEEDS_ATTENTION,
    OPTIONAL,
    UNKNOWN,
}

sealed interface ExactAlarmState {
    data object NotRequired : ExactAlarmState

    data object Allowed : ExactAlarmState

    data object Missing : ExactAlarmState
}

sealed interface OptionalPermissionState {
    data object NotRequired : OptionalPermissionState

    data object Granted : OptionalPermissionState

    data object Missing : OptionalPermissionState
}

sealed interface HealthAction {
    data object OpenNotifications : HealthAction

    data object RequestLocalNetwork : HealthAction

    data object RequestHotspot : HealthAction

    data object CopyWriteSecureCommand : HealthAction

    data object FixBattery : HealthAction

    data object OpenAppInfo : HealthAction

    data object OpenExactAlarms : HealthAction

    data object GrantUsageAccess : HealthAction

    data object GrantDump : HealthAction

    data object OpenAccessibility : HealthAction
}

enum class HealthCheckId {
    NOTIFICATIONS,
    LOCAL_NETWORK,
    HOTSPOT,
    WRITE_SECURE_SETTINGS,
    BATTERY_OPTIMIZATION,
    BACKGROUND_RESTRICTION,
    EXACT_ALARMS,
    USAGE_ACCESS,
    DUMP,
    ACCESSIBILITY,
    AUTOSTART,
    MIUI_MOBILE_DATA,
}

enum class HealthDetail {
    NOTIFICATIONS_ALLOWED,
    NOTIFICATIONS_BLOCKED,
    LOCAL_NETWORK_GRANTED,
    LOCAL_NETWORK_MISSING,
    HOTSPOT_SUMMARY,
    WRITE_SECURE_GRANTED,
    WRITE_SECURE_MISSING,
    BATTERY_UNRESTRICTED,
    BATTERY_OPTIMIZED,
    BACKGROUND_UNRESTRICTED,
    BACKGROUND_RESTRICTED,
    EXACT_ALARM_ALLOWED,
    EXACT_ALARM_MISSING,
    EXACT_ALARM_NOT_REQUIRED,
    USAGE_ACCESS_SUMMARY,
    DUMP_SUMMARY,
    ACCESSIBILITY_SUMMARY,
    AUTOSTART_MANUAL,
    MIUI_MOBILE_DATA_MANUAL,
}

data class HealthSnapshot(
    val notificationsAllowed: Boolean,
    val localNetwork: OptionalPermissionState,
    val hotspot: OptionalPermissionState,
    val writeSecureSettings: Boolean,
    val batteryUnrestricted: Boolean,
    val backgroundRestricted: Boolean,
    val exactAlarms: ExactAlarmState,
    val usageAccess: Boolean,
    val dump: Boolean,
    val accessibility: Boolean,
    val miui: Boolean,
)

data class HealthEntry(
    val id: HealthCheckId,
    val status: HealthStatus,
    val detail: HealthDetail,
    val action: HealthAction? = null,
)

fun evaluateHealth(snapshot: HealthSnapshot): List<HealthEntry> = buildList {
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
    optionalPermissionEntry(
            state = snapshot.localNetwork,
            id = HealthCheckId.LOCAL_NETWORK,
            grantedDetail = HealthDetail.LOCAL_NETWORK_GRANTED,
            missingDetail = HealthDetail.LOCAL_NETWORK_MISSING,
            action = HealthAction.RequestLocalNetwork,
        )
        ?.let(::add)
    optionalPermissionEntry(
            state = snapshot.hotspot,
            id = HealthCheckId.HOTSPOT,
            grantedDetail = HealthDetail.HOTSPOT_SUMMARY,
            missingDetail = HealthDetail.HOTSPOT_SUMMARY,
            action = HealthAction.RequestHotspot,
        )
        ?.let(::add)
    add(
        HealthEntry(
            id = HealthCheckId.WRITE_SECURE_SETTINGS,
            status = if (snapshot.writeSecureSettings) HealthStatus.OK else HealthStatus.NEEDS_ATTENTION,
            detail =
                if (snapshot.writeSecureSettings) HealthDetail.WRITE_SECURE_GRANTED
                else HealthDetail.WRITE_SECURE_MISSING,
            action = if (snapshot.writeSecureSettings) null else HealthAction.CopyWriteSecureCommand,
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
    add(exactAlarmsEntry(snapshot.exactAlarms))
    add(
        HealthEntry(
            id = HealthCheckId.USAGE_ACCESS,
            status = if (snapshot.usageAccess) HealthStatus.OK else HealthStatus.OPTIONAL,
            detail = HealthDetail.USAGE_ACCESS_SUMMARY,
            action = if (snapshot.usageAccess) null else HealthAction.GrantUsageAccess,
        )
    )
    add(
        HealthEntry(
            id = HealthCheckId.DUMP,
            status = if (snapshot.dump) HealthStatus.OK else HealthStatus.OPTIONAL,
            detail = HealthDetail.DUMP_SUMMARY,
            action = if (snapshot.dump) null else HealthAction.GrantDump,
        )
    )
    add(
        HealthEntry(
            id = HealthCheckId.ACCESSIBILITY,
            status = if (snapshot.accessibility) HealthStatus.OK else HealthStatus.OPTIONAL,
            detail = HealthDetail.ACCESSIBILITY_SUMMARY,
            action = if (snapshot.accessibility) null else HealthAction.OpenAccessibility,
        )
    )
    // Vendor-specific manual checks sit at the bottom.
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
}

private fun optionalPermissionEntry(
    state: OptionalPermissionState,
    id: HealthCheckId,
    grantedDetail: HealthDetail,
    missingDetail: HealthDetail,
    action: HealthAction,
): HealthEntry? =
    when (state) {
        OptionalPermissionState.NotRequired -> null
        OptionalPermissionState.Granted -> HealthEntry(id = id, status = HealthStatus.OK, detail = grantedDetail)
        OptionalPermissionState.Missing ->
            HealthEntry(
                id = id,
                status = HealthStatus.NEEDS_ATTENTION,
                detail = missingDetail,
                action = action,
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
