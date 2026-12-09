package moe.shizuku.manager.log

import java.io.File
import kirizuku.log.BinderTrigger
import kirizuku.log.ExitWhy
import kirizuku.log.Handover
import kirizuku.log.Recipient
import kirizuku.log.ServerOutcome
import kirizuku.log.ServerWhat

internal val testEnvironment =
    Environment(
        pid = 4242,
        bootCount = 17,
        appVersionName = "1.4.6",
        appVersionCode = 1234,
        apiLevel = 36,
        abi = "arm64-v8a",
        device = "Test Phone",
        buildFingerprint = "test/phone/phone:16/BP2A.250605.031/1:user/release-keys",
    )

internal class FakeHost(
    var wallMs: Long = 1_800_000_000_000L,
    var uptimeMs: Long = 5_000L,
    var unlocked: Boolean = true,
) : Host {
    override fun wallMs() = wallMs

    override fun uptimeMs() = uptimeMs

    override fun userUnlocked() = unlocked
}

internal class FakeFiles(var legacy: List<String>? = null) : StoreFiles {
    val lines = mutableListOf<String>()
    var replaced = 0

    override fun read(): List<String> = lines.toList()

    override fun append(line: String) {
        lines += line
    }

    override fun replace(lines: List<String>) {
        replaced++
        this.lines.clear()
        this.lines += lines
    }

    override fun legacy(): List<String>? = legacy

    override fun removeLegacy() {
        legacy = null
    }

    var cursor: Collected? = null

    override fun collected(): Collected? = cursor

    override fun setCollected(last: Collected) {
        cursor = last
    }
}

/** logcat replaced by a recorder; [accepting] false is a logcat that refuses the line. */
internal class RecordingLogcat(var accepting: Boolean = true) : Logcat {
    val written = mutableListOf<Pair<Level, String>>()

    override fun write(level: Level, line: String): Boolean {
        if (accepting) written += level to line
        return accepting
    }
}

internal fun store(
    files: FakeFiles = FakeFiles(),
    logcat: RecordingLogcat = RecordingLogcat(),
    host: FakeHost = FakeHost(),
    maxBytes: Int = MAX_STORE_BYTES,
) = RecordStore(files, logcat, host, testEnvironment, maxBytes)

/** A sink that keeps what it is given, for the logger's own tests. */
internal class RecordingSink : Sink {
    val begun = mutableListOf<Pair<RecordId, WorkKind>>()
    val written = mutableListOf<Triple<RecordId, RecordId?, Record>>()

    override fun begun(id: RecordId, parent: RecordId?, kind: WorkKind) {
        begun += id to kind
    }

    override fun work(id: RecordId, parent: RecordId?, record: Work, durationMs: Long) {
        written += Triple(id, parent, record)
    }

    override fun event(id: RecordId, parent: RecordId?, record: Record) {
        written += Triple(id, parent, record)
    }

    override fun export(file: File): Boolean = false
}

/** One record of every event, with its optional fields set, so the schema test sees every field. */
internal fun samples(): List<Record> =
    listOf(
        Begun(WorkKind.START),
        Legacy("I ShizukuManager: Process started"),
        ServerStart(
            manager = PackageName("moe.shizuku.privileged.api"),
            servicesWaitMs = 1_200,
            users = 2,
            packages = 300,
            listedWhileLocked = true,
            clientsHanded = 3,
            clientsNotHanded = 1,
            outcome = ServerOutcome.RUNNING,
            error = ErrorClass("x.Y"),
        ),
        ServerBinder(
            PackageName("com.example.app"),
            user = 0,
            to = Recipient.APP,
            trigger = BinderTrigger.APP_STARTED,
            attempt = 2,
            result = Handover.NOT_TAKEN,
            error = ErrorClass("x.Y"),
        ),
        ServerEvent(
            ServerWhat.USER_SERVICE_SHELL_FAILED,
            PackageName("com.example.app"),
            uid = 10_123,
            user = 0,
            count = 1,
            exitCode = 1,
            error = ErrorClass("x.Y"),
        ),
        ServerExit(
            ExitWhy.MAIN_THREAD_HUNG,
            service = "package",
            frames = listOf("a.B.c:12"),
            error = ErrorClass("x.Y"),
        ),
        LogCleared,
        Crash(
            "main",
            ErrorClass("java.lang.IllegalStateException"),
            listOf(ErrorClass("java.io.IOException")),
            listOf("a.B.c:12"),
        ),
        AppEvent(AppWhat.LOG_SHARE_FAILED, ErrorClass("android.content.ActivityNotFoundException")),
        BootEvent(BootWhat.LOCKED_BOOT_COMPLETED),
        UnlockEvent(UnlockWhat.UNLOCKED),
        ServerStateChange(ServerState.STARTING, ServerState.RUNNING),
        StateMachineEvent(StateMachineWhat.STATUS_BROADCAST_SENT, status = 1, error = ErrorClass("x.Y")),
        ClientEvent(ClientWhat.BINDER_REQUESTED, PackageName("com.example.app"), ErrorClass("x.Y")),
        StartRequest(
            StartTrigger.BOOT,
            StartMethod.LOOPBACK,
            forced = true,
            userInitiated = false,
            replacesInFlight = false,
            afterCancellingStartBeforeUnlock = true,
            decision = RequestDecision.STARTED,
            inFlightAgeMs = 1200,
            handling = RequestHandling.QUEUED,
            error = ErrorClass("x.Y"),
        ),
        fullStart(),
        TcpPortClose(5555, TcpPortCloseOutcome.FAILED, ErrorClass("java.io.IOException")),
        ClientWifiEvent(ClientWifiWhat.ON_THROUGH_SHELL),
        AdbPortEvent(AdbPortWhat.APPLIED, port = 5555, exitCode = 0, error = ErrorClass("x.Y")),
        AdbEvent(AdbWhat.MDNS_RESOLVE_FAILED, ErrorClass("x.Y")),
        AdbRefused(37_727, EndpointKind.WIRELESS_DEBUGGING, AdbRefusal.AUTH_ON_WIRELESS),
        Watchdog(
            WatchdogTrigger.SERVER_DIED,
            seen = ServerState.CRASHED,
            decision = WatchdogDecision.RESTART,
            retryArmed = true,
            breakerAttempts = 2,
            error = ErrorClass("x.Y"),
        ),
        WatchdogRestart(
            queuedStart = QueuedStartCancel.CANCELLED,
            route = RestartRoute.FALLBACK_QUEUED,
            directError = ErrorClass("java.io.IOException"),
            outcome = RestartOutcome.BACK,
            error = ErrorClass("x.Y"),
        ),
        WatchdogServiceEvent(WatchdogServiceWhat.ALARM_REVIVED, ErrorClass("x.Y")),
        LockedBoot(
                StartMethod.WIRELESS,
                starts = 2,
                end = LockedBootEnd.RUNNING_AT_HAND_OVER,
                error = ErrorClass("x.Y"),
            )
            .also {
                it.steps.add(LockedBootStep.START_AGAIN)
                it.steps.add(LockedBootStep.HAND_OVER)
            },
        LockedBootServiceEvent(LockedBootServiceWhat.CANCELLING, CancelReason.STOPPED_BY_USER, ErrorClass("x.Y")),
        HidingInterval(PackageName("com.bank.app"), end = HidingEnd.LEFT, error = ErrorClass("x.Y")).also {
            it.hidden.add(HidingSignal.USB_DEBUGGING)
            it.hideFailed.add(HidingSignal.VPN)
            it.restored.add(HidingSignal.USB_DEBUGGING)
            it.restoreFailed.add(HidingSignal.PRIVATE_DNS)
            it.restoreSkipped.add(HidingSignal.ACCESSIBILITY)
        },
        HidingEvent(
            HidingWhat.WATCH_STARTING,
            PackageName("com.bank.app"),
            HidingSignal.VPN,
            count = 2,
            cause = WatchCause.BOOT_COMPLETED,
            error = ErrorClass("x.Y"),
            graceMinutes = 1,
        ),
        Pairing(PairingRoute.ACCESSIBILITY, outcome = PairingOutcome.PAIRED, error = ErrorClass("x.Y")).also {
            it.steps.add(PairingStep.DIALOG_READ)
            it.steps.add(PairingStep.PAIRED)
        },
        PairingEvent(PairingWhat.NO_PAIRING_ROW, ErrorClass("x.Y")),
        SettingsWrite(SettingsWriteWhat.FAILED, "adb_wifi_enabled", ErrorClass("x.Y")),
        InstallEvent(InstallWhat.FAILED, PackageName("com.example.app"), ErrorClass("x.Y")),
        UpdateEvent(UpdateWhat.DOWNLOAD_FAILED, ErrorClass("java.io.IOException")),
        FirewallEvent(
            FirewallWhat.SET_BY_COMMAND,
            PackageName("com.example.app"),
            blocked = true,
            written = true,
            readBack = true,
            count = 1,
            error = ErrorClass("x.Y"),
        ),
        WifiEvent(WifiWhat.IMPORTED, exitCode = 0, count = 2, total = 3, joined = true, error = ErrorClass("x.Y")),
        ActivitiesEvent(ActivitiesWhat.STARTED, "com.example/.Main", ErrorClass("x.Y")),
        LabsEvent(LabsWhat.TOGGLE_FAILED, "FIREWALL", PackageName("com.example.app")),
        RingerLockEvent(
            RingerLockWhat.PUTTING_BACK,
            WatchCause.USER_UNLOCKED,
            held = 2,
            current = 0,
            error = ErrorClass("x.Y"),
        ),
        ModuleEvent(ModuleWhat.SERVICE_STARTED, "example-module"),
        CaptureEvent(CaptureWhat.STOPPED_SIZE, kilobytes = 24_576, error = ErrorClass("x.Y")),
        FilesEvent(FilesWhat.BIND_TIMEOUT, ErrorClass("x.Y")),
        ShellEvent(ShellWhat.COMMAND_FAILED, exitCode = 1, error = ErrorClass("x.Y")),
        AccessibilityListEvent(AccessibilityWhat.CHECK_FAILED, ErrorClass("x.Y")),
    )

internal fun fullStart(): Start =
    Start(
            StartMethod.LOOPBACK,
            StartTrigger.WATCHDOG_RESTART,
            beforeUnlock = true,
            attempt = 2,
            hotspotDisplacesWifi = false,
            selinuxEnforced = true,
            tcpPortFallback = false,
            tcpPortProperty = 5555,
            tlsPortProperty = 37_727,
            searches = 1,
            adbdLostRounds = 1,
            hotspot = Hotspot.UP,
            hotspotRefusal = HotspotRefusal.NO_ANSWER,
            hotspotAttempts = 2,
            hotspotError = ErrorClass("java.lang.SecurityException"),
            foregroundError = ErrorClass("x.Y"),
            searchError = ErrorClass("x.Y"),
            wirelessPasses = 80,
            wirelessWrites = 3,
            wirelessWriteFailed = true,
            wifiWaitAsks = 1,
            tcpPortWanted = 5555,
            tcpPortReadBack = 5555,
            tcpPortOpen = TcpPortOpen.OPENED,
            tcpPortOpenError = ErrorClass("x.Y"),
            connectFailure = ConnectFailure.TLS,
            port = 5555,
            transport = AdbTransport.TCP,
            oldServersFound = 1,
            oldServersKilled = 1,
            oldServersUnkillable = 0,
            serverPid = 9876,
            serverWatch = ServerWatch.EXITED,
            serverExitCode = 1,
            serverSignal = 9,
            watchedMs = 120,
            starterFatal = StarterFatal.FORK,
            starterWarnings = 1,
            starterLogWritable = true,
            adbdPid = 321,
            previousServerRanS = 600,
            adbdRestarted = true,
            outcome = StartOutcome.STARTED,
            failure = StartFailure.TIMED_OUT,
            error = ErrorClass("java.util.concurrent.TimeoutException"),
        )
        .also {
            it.switched.add(Switched.TCP_MODE_ON)
            it.switched.add(Switched.ADB_KEY_KEPT)
            it.ports.add(37_727, PortSource.MDNS, PortVerdict.ANNOUNCED)
            it.ports.add(5555, PortSource.TCP_PORT_PROPERTY, PortVerdict.NOT_ANSWERING)
            it.loopback.add(LoopbackState.VERIFYING_ADBD)
            it.loopback.add(LoopbackState.ADBD_READY)
        }
