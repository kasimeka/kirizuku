package moe.shizuku.manager.start

import moe.shizuku.manager.ShizukuSettings.StartMethod
import rikka.shizuku.server.ServerPower

/**
 * Pure policy for ADB / Wi-Fi / Without-Wi-Fi / TCP / Auto-disable settings.
 *
 * Encodes the Android platform invariant that `adbd` (and `shizuku_server` in its cgroup) stays alive iff at least one
 * of `adb_enabled` or `adb_wifi_enabled` is 1, and that turning Wi-Fi off clears `adb_wifi_enabled` so TCP mode
 * requires `adb_enabled=1`.
 *
 * Loopback requires TCP mode. Losing Wi-Fi clears `adb_wifi_enabled`, which stops adbd and the server with it whatever
 * the method; Loopback brings adbd back without Wi-Fi, and with no Wi-Fi the TCP port is the only one adbd listens on.
 *
 * Only genuinely impossible or self-defeating states are disallowed; every valid combination (including `on stop`
 * auto-disable and `WIRELESS + tcpMode + autoDisableWirelessAfterStart`) stays allowed.
 */
object StartConfigPolicy {

    enum class TransportMethod {
        WIRELESS,
        LOOPBACK,
        USB,
        ROOT;

        companion object {
            fun of(method: StartMethod): TransportMethod =
                when (method) {
                    StartMethod.WIRELESS -> WIRELESS
                    StartMethod.LOOPBACK -> LOOPBACK
                    StartMethod.USB -> USB
                    StartMethod.ROOT -> ROOT
                }
        }
    }

    enum class Rule {
        ALLOWED,
        REQUIRED,
        IMPOSSIBLE,
        NOT_APPLICABLE,
    }

    data class Config(
        val method: TransportMethod,
        val tcpMode: Boolean,
        val waitForWifi: Boolean = false,
        val autoDisableUsb: Boolean = false,
        val autoDisableUsbAfterStart: Boolean = false,
        val autoDisableWireless: Boolean = false,
        val autoDisableWirelessAfterStart: Boolean = false,
    )

    data class Constraints(
        val tcpMode: Rule,
        val waitForWifi: Rule,
        val autoDisableUsbAfterStart: Rule,
        val autoDisableWirelessAfterStart: Rule,
    )

    data class RequiredTransports(
        val keepUsb: Boolean,
        val keepWireless: Boolean,
    )

    /** What the running server is, which is what its uid says. */
    enum class ServerKind {
        NOT_RUNNING,

        /** Started through ADB, so a child of adbd, which it dies with. */
        ADB,
        ROOT,

        /** Started by root, whose powers it gave up; no child of adbd either. */
        ROOT_DROPPED;

        val dependsOnAdbd: Boolean
            get() = this == ADB
    }

    /**
     * [power] is what the running server said it has, null when none runs. Which ADB connection started one is not
     * knowable: adbd keeps no such link.
     */
    fun serverKind(power: ServerPower?): ServerKind =
        when (power) {
            null -> ServerKind.NOT_RUNNING
            ServerPower.ADB -> ServerKind.ADB
            ServerPower.ROOT -> ServerKind.ROOT
            ServerPower.ROOT_DROPPED -> ServerKind.ROOT_DROPPED
        }

    /** What a stop warning offers to turn off that a start may turn back on. */
    enum class Restorable {
        WIRELESS_DEBUGGING,
        USB_DEBUGGING,
        TCP_MODE,
    }

    /** Whether a start over [method] turns [thing] back on. */
    fun startTurnsBackOn(thing: Restorable, method: TransportMethod): Boolean =
        when (thing) {
            WIRELESS_DEBUGGING -> method == WIRELESS || method == LOOPBACK
            USB_DEBUGGING -> method == USB
            TCP_MODE -> tcpModeRule(method) == REQUIRED
        }

    fun tcpModeRule(method: TransportMethod): Rule =
        when (method) {
            WIRELESS -> ALLOWED
            LOOPBACK -> REQUIRED
            USB,
            ROOT -> NOT_APPLICABLE
        }

    fun evaluate(config: Config): Constraints {
        val tcpRule = tcpModeRule(config.method)

        val effectiveTcp =
            when (tcpRule) {
                REQUIRED -> true
                ALLOWED -> config.tcpMode
                IMPOSSIBLE,
                NOT_APPLICABLE -> false
            }

        val waitForWifiRule =
            when (config.method) {
                WIRELESS -> Rule.ALLOWED
                LOOPBACK -> Rule.IMPOSSIBLE
                USB,
                ROOT -> Rule.NOT_APPLICABLE
            }

        val usbAfterStartRule =
            when (config.method) {
                WIRELESS -> if (effectiveTcp) Rule.IMPOSSIBLE else Rule.ALLOWED
                // Loopback keeps adbd up by itself, without USB debugging.
                LOOPBACK -> Rule.ALLOWED
                USB -> Rule.IMPOSSIBLE
                // What root starts does not live in adbd's tree.
                ROOT -> Rule.ALLOWED
            }

        val wirelessAfterStartRule =
            when (config.method) {
                WIRELESS -> if (effectiveTcp) Rule.ALLOWED else Rule.IMPOSSIBLE
                // Loopback runs on the wireless debugging setting holding adbd up; turning it off stops the server.
                LOOPBACK -> Rule.IMPOSSIBLE
                USB,
                ROOT -> Rule.ALLOWED
            }

        return Constraints(
            tcpMode = tcpRule,
            waitForWifi = waitForWifiRule,
            autoDisableUsbAfterStart = usbAfterStartRule,
            autoDisableWirelessAfterStart = wirelessAfterStartRule,
        )
    }

    fun normalize(config: Config): Config {
        val c = evaluate(config)
        return config.copy(
            tcpMode =
                when (c.tcpMode) {
                    REQUIRED -> true
                    IMPOSSIBLE -> false
                    ALLOWED,
                    NOT_APPLICABLE -> config.tcpMode
                },
            waitForWifi =
                when (c.waitForWifi) {
                    IMPOSSIBLE -> false
                    REQUIRED -> true
                    ALLOWED,
                    NOT_APPLICABLE -> config.waitForWifi
                },
            autoDisableUsbAfterStart =
                when (c.autoDisableUsbAfterStart) {
                    IMPOSSIBLE -> false
                    REQUIRED -> true
                    ALLOWED,
                    NOT_APPLICABLE -> config.autoDisableUsbAfterStart
                },
            autoDisableWirelessAfterStart =
                when (c.autoDisableWirelessAfterStart) {
                    IMPOSSIBLE -> false
                    REQUIRED -> true
                    ALLOWED,
                    NOT_APPLICABLE -> config.autoDisableWirelessAfterStart
                },
        )
    }

    /** Which ADB transport toggles "Disable Developer options" must keep enabled for [config]. */
    fun requiredActiveTransports(config: Config): RequiredTransports {
        val norm = normalize(config)
        return when (norm.method) {
            WIRELESS ->
                RequiredTransports(
                    keepUsb = norm.tcpMode,
                    keepWireless = true,
                )
            USB ->
                RequiredTransports(
                    keepUsb = true,
                    keepWireless = false,
                )
            LOOPBACK ->
                RequiredTransports(
                    keepUsb = false,
                    keepWireless = true,
                )
            ROOT ->
                RequiredTransports(
                    keepUsb = false,
                    keepWireless = false,
                )
        }
    }

    /** What a finished start does with USB debugging, which [Config.autoDisableUsbAfterStart] asks to have off. */
    enum class UsbAfterStart {
        LEAVE,
        TURN_OFF,

        /** It is the only switch keeping adbd, and the server with it, up. */
        KEEP_ONLY_SWITCH,

        /** Android drops wireless debugging without a network before the first unlock, leaving it the only switch. */
        KEEP_UNTIL_UNLOCK,
    }

    fun usbAfterStart(config: Config, environment: AdbEnvironment, userUnlocked: Boolean): UsbAfterStart {
        val norm = normalize(config)
        val off = AdbEnvironment.Event.UsbDebugging(on = false)
        return when {
            !(norm.autoDisableUsb && norm.autoDisableUsbAfterStart) || !environment.usbDebugging -> LEAVE
            ShizukuStops in environment.lossesFrom(off) -> KEEP_ONLY_SWITCH
            !userUnlocked && environment.server.dependsOnAdbd -> KEEP_UNTIL_UNLOCK
            else -> TURN_OFF
        }
    }
}
