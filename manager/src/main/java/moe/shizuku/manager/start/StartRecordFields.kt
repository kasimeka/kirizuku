package moe.shizuku.manager.start

import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.log.ConnectFailure
import moe.shizuku.manager.log.LoopbackState
import moe.shizuku.manager.log.PortSource
import moe.shizuku.manager.log.StartMethod

/** The start slice's own values as a start record carries them. */
internal fun startMethodOf(method: ShizukuSettings.StartMethod): StartMethod =
    when (method) {
        ShizukuSettings.StartMethod.USB -> StartMethod.USB
        ShizukuSettings.StartMethod.LOOPBACK -> StartMethod.LOOPBACK
        ShizukuSettings.StartMethod.WIRELESS -> StartMethod.WIRELESS
        ShizukuSettings.StartMethod.ROOT -> StartMethod.ROOT
    }

internal fun StartTransport.PortSource.logged(): PortSource =
    when (this) {
        StartTransport.PortSource.TCP_PORT_PROPERTY -> PortSource.TCP_PORT_PROPERTY
        StartTransport.PortSource.TLS_PROPERTY -> PortSource.TLS_PROPERTY
        StartTransport.PortSource.REMEMBERED -> PortSource.REMEMBERED
        StartTransport.PortSource.APP_SETTING -> PortSource.APP_SETTING
        StartTransport.PortSource.MDNS -> PortSource.MDNS
        StartTransport.PortSource.SCAN -> PortSource.SCAN
    }

internal fun ConnectFailureKind.logged(): ConnectFailure =
    when (this) {
        ConnectFailureKind.REFUSED_OR_CLOSED -> ConnectFailure.REFUSED_OR_CLOSED
        ConnectFailureKind.TLS -> ConnectFailure.TLS
        ConnectFailureKind.PAIRING -> ConnectFailure.PAIRING
        ConnectFailureKind.OTHER -> ConnectFailure.OTHER
    }

internal fun LoopbackPortSearch.logged(): LoopbackState =
    when (this) {
        is LoopbackPortSearch.AwaitingAdbd -> LoopbackState.AWAITING_ADBD
        is LoopbackPortSearch.VerifyingAdbd -> LoopbackState.VERIFYING_ADBD
        LoopbackPortSearch.AdbdReady -> LoopbackState.ADBD_READY
        LoopbackPortSearch.AdbdLost -> LoopbackState.ADBD_LOST
    }
