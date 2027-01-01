package moe.shizuku.manager.log

import java.io.File
import kirizuku.log.StubOutcome
import kirizuku.log.StubVia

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

    val cursors = mutableMapOf<Spooled, Collected>()

    override fun collected(spool: Spooled): Collected? = cursors[spool]

    override fun setCollected(spool: Spooled, last: Collected) {
        cursors[spool] = last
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
        Begun(START),
        Legacy("I ShizukuManager: Process started"),
        ServerStart(
            manager = PackageName("moe.shizuku.privileged.api"),
            servicesWaitMs = 1_200,
            users = 2,
            packages = 300,
            listedWhileLocked = true,
            clientsHanded = 3,
            clientsNotHanded = 1,
            outcome = RUNNING,
            error = ErrorClass("x.Y"),
        ),
        ServerBinder(
            PackageName("com.example.app"),
            user = 0,
            to = APP,
            trigger = APP_STARTED,
            attempt = 2,
            result = NOT_TAKEN,
            error = ErrorClass("x.Y"),
        ),
        ServerEvent(
            USER_SERVICE_SHELL_FAILED,
            PackageName("com.example.app"),
            uid = 10_123,
            user = 0,
            count = 1,
            exitCode = 1,
            error = ErrorClass("x.Y"),
        ),
        ServerExit(
            MAIN_THREAD_HUNG,
            service = "package",
            frames = listOf("a.B.c:12"),
            error = ErrorClass("x.Y"),
        ),
        StarterRun(
            uid = 2000,
            oldServersFound = 2,
            oldServersKilled = 1,
            oldServersUnkillable = 1,
            serverPid = 9876,
            execAttempts = 16,
            serverWatch = EXITED,
            serverExitCode = 5,
            serverSignal = 9,
            watchedMs = 200,
            outcome = FAILED,
            exitCode = SUCCESS,
            error = "execvp: EACCES",
            app = PackageName("moe.shizuku.privileged.api"),
            apkPath = "/data/app/moe.shizuku.privileged.api-1/base.apk",
            stdoutLog = "/storage/emulated/0/Android/media/moe.shizuku.privileged.api/starter.log",
        ),
        KishEvent(WINDOW_SIZE_NOT_SET, "TIOCSWINSZ: EBADF"),
        StubForward(
            StubVia.STATUS,
            "moe.shizuku.privileged.api.WATCHDOG_STATUS",
            StubOutcome.FAILED,
            PackageName("com.example.hidden"),
            ErrorClass("x.Y"),
        ),
        PairingNativeEvent(PANICKED, "panic: pairing/src/natives.rs:7"),
        LogCleared,
        Crash(
            "main",
            ErrorClass("java.lang.IllegalStateException"),
            listOf(ErrorClass("java.io.IOException")),
            listOf("a.B.c:12"),
        ),
        AppEvent(LOG_SHARE_FAILED, ErrorClass("android.content.ActivityNotFoundException")),
        BootEvent(LOCKED_BOOT_COMPLETED),
        UnlockEvent(UNLOCKED),
        ServerStateChange(STARTING, RUNNING),
        StateMachineEvent(STATUS_BROADCAST_SENT, status = 1, error = ErrorClass("x.Y")),
        ClientEvent(BINDER_REQUESTED, PackageName("com.example.app"), ErrorClass("x.Y")),
        StartRequest(
            BOOT,
            LOOPBACK,
            forced = true,
            userInitiated = false,
            replacesInFlight = false,
            afterCancellingStartBeforeUnlock = true,
            decision = STARTED,
            inFlightAgeMs = 1200,
            handling = QUEUED,
            error = ErrorClass("x.Y"),
        ),
        fullStart(),
        TcpPortClose(5555, FAILED, ErrorClass("java.io.IOException")),
        ClientWifiEvent(ON_THROUGH_SHELL),
        AdbPortEvent(APPLIED, port = 5555, exitCode = 0, error = ErrorClass("x.Y")),
        AdbEvent(MDNS_RESOLVE_FAILED, ErrorClass("x.Y")),
        AdbRefused(37_727, WIRELESS_DEBUGGING, AUTH_ON_WIRELESS),
        Watchdog(
            SERVER_DIED,
            seen = CRASHED,
            decision = RESTART,
            retryArmed = true,
            breakerAttempts = 2,
            error = ErrorClass("x.Y"),
        ),
        WatchdogRestart(
            queuedStart = CANCELLED,
            route = FALLBACK_QUEUED,
            directError = ErrorClass("java.io.IOException"),
            outcome = BACK,
            error = ErrorClass("x.Y"),
        ),
        WatchdogServiceEvent(ALARM_REVIVED, ErrorClass("x.Y")),
        LockedBoot(WIRELESS, starts = 2, end = RUNNING_AT_HAND_OVER, error = ErrorClass("x.Y")).also {
            it.steps.add(START_AGAIN)
            it.steps.add(HAND_OVER)
        },
        LockedBootServiceEvent(CANCELLING, STOPPED_BY_USER, ErrorClass("x.Y")),
        HidingInterval(PackageName("com.bank.app"), end = LEFT, error = ErrorClass("x.Y")).also {
            it.hidden.add(USB_DEBUGGING)
            it.hideFailed.add(VPN)
            it.restored.add(USB_DEBUGGING)
            it.restoreFailed.add(PRIVATE_DNS)
            it.restoreSkipped.add(ACCESSIBILITY)
        },
        HidingEvent(
            WATCH_STARTING,
            PackageName("com.bank.app"),
            VPN,
            count = 2,
            cause = BOOT_COMPLETED,
            error = ErrorClass("x.Y"),
            graceMinutes = 1,
        ),
        Pairing(ACCESSIBILITY, outcome = PAIRED, error = ErrorClass("x.Y")).also {
            it.steps.add(DIALOG_READ)
            it.steps.add(PAIRED)
        },
        PairingEvent(NO_PAIRING_ROW, ErrorClass("x.Y")),
        SettingsWrite(FAILED, "adb_wifi_enabled", ErrorClass("x.Y")),
        InstallEvent(FAILED, PackageName("com.example.app"), ErrorClass("x.Y")),
        UpdateEvent(DOWNLOAD_FAILED, ErrorClass("java.io.IOException")),
        FirewallEvent(
            SET_BY_COMMAND,
            PackageName("com.example.app"),
            blocked = true,
            written = true,
            readBack = true,
            count = 1,
            error = ErrorClass("x.Y"),
        ),
        HoldEvent(RELEASED),
        WifiEvent(IMPORTED, exitCode = 0, count = 2, total = 3, joined = true, error = ErrorClass("x.Y")),
        ActivitiesEvent(STARTED, "com.example/.Main", ErrorClass("x.Y")),
        LabsEvent(TOGGLE_FAILED, "FIREWALL", PackageName("com.example.app")),
        RingerLockEvent(
            PUTTING_BACK,
            USER_UNLOCKED,
            held = 2,
            current = 0,
            error = ErrorClass("x.Y"),
        ),
        ExtensionEvent(LOADED, "example-extension"),
        CaptureEvent(STOPPED_SIZE, kilobytes = 24_576, error = ErrorClass("x.Y")),
        FilesEvent(BIND_TIMEOUT, ErrorClass("x.Y")),
        ShellEvent(COMMAND_FAILED, exitCode = 1, error = ErrorClass("x.Y")),
        AccessibilityListEvent(CHECK_FAILED, ErrorClass("x.Y")),
    )

internal fun fullStart(): Start =
    Start(
            LOOPBACK,
            WATCHDOG_RESTART,
            beforeUnlock = true,
            attempt = 2,
            hotspotDisplacesWifi = false,
            selinuxEnforced = true,
            tcpPortFallback = false,
            tcpPortProperty = 5555,
            tlsPortProperty = 37_727,
            searches = 1,
            adbdLostRounds = 1,
            hotspot = UP,
            hotspotRefusal = NO_ANSWER,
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
            tcpPortOpen = OPENED,
            tcpPortOpenError = ErrorClass("x.Y"),
            connectFailure = TLS,
            port = 5555,
            transport = TCP,
            oldServersFound = 1,
            oldServersKilled = 1,
            oldServersUnkillable = 0,
            serverPid = 9876,
            serverWatch = EXITED,
            serverExitCode = 1,
            serverSignal = 9,
            watchedMs = 120,
            starterFatal = FORK,
            starterWarnings = 1,
            starterLogWritable = true,
            adbdPid = 321,
            previousServerRanS = 600,
            adbdRestarted = true,
            outcome = STARTED,
            failure = TIMED_OUT,
            error = ErrorClass("java.util.concurrent.TimeoutException"),
        )
        .also {
            it.switched.add(TCP_MODE_ON)
            it.switched.add(ADB_KEY_KEPT)
            it.ports.add(37_727, MDNS, ANNOUNCED)
            it.ports.add(5555, TCP_PORT_PROPERTY, NOT_ANSWERING)
            it.loopback.add(VERIFYING_ADBD)
            it.loopback.add(ADBD_READY)
        }
