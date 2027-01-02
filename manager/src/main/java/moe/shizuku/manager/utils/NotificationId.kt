package moe.shizuku.manager.utils

/** Every notification of the app: two with one id would replace each other. */
enum class NotificationId(val value: Int) {
    PAIRING(1),
    WATCHDOG(1001),
    CRASHED(1002),
    RECOVERING(1003),
    GAVE_UP(1004),
    NOT_RUNNING(1005),
    STARTING(1447),
    START_WORK(1448),
    HIDING(1452),
    HIDING_HOLDS(1453),
    UPDATE(1454),
    SHORTCUTS(1456),
    APP_WATCH(1457),
    APP_WATCH_GRACE(1458),
    SETTINGS_WATCH(1459),
    RINGER_LOCK(1460),
    ACCESSIBILITY(1461),
    EXTENSION(1462),
    NETWORK_HOLD(1463),
    LOCKDOWN(1464),
    ACCESS_LOG(1465),
    TRIAL(1466),
}
