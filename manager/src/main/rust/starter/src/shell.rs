//! The run itself: gathers what the core needs from the system, asks the core, and does what it says.

use core::ffi::CStr;
use core::panic::PanicInfo;
use core::sync::atomic::{AtomicBool, Ordering};

use log::{AppVersion, Bounds, Errno, Logger, Process, Spool};

use crate::child::{REPORTS_MAX, Report, SERVER_ATTEMPT_INTERVAL_MS, SERVER_ATTEMPTS, execs};
use crate::exit::ExitCode;
use crate::identity::{Caller, Powers, drop_powers};
use crate::paths::{
    LOG_MAX_BYTES, LogPlan, PATH_MAX, Path, apk_argument, apk_from_exe, drop_argument, package_from_path,
};
use crate::run::{Call, End, Failure, OldServers, PanicAt, Progress, Server, StarterRun, Watch, WatchEnd};
use crate::say::{Line, Say};
use crate::server::{APP_PROCESS, Abi, AppProcess, Build, ProcFiles, is_old_server};
use crate::shutdown;
use crate::sys::{self, Fd, Forked};

/// Beside the server's spool (kirizuku-api's `Spool.SERVER_PATH`), in the shell user's device-encrypted directory:
/// writable from boot, before the first unlock too, and by nothing else on the phone. kirizuku reads it through its
/// server (`Spooled.STARTER` in its log slice), and `adb shell cat` reads it from a computer.
const SPOOL: Spool = Spool {
    path: c"/data/user_de/0/com.android.shell/kirizuku-starter.jsonl",
    next: c"/data/user_de/0/com.android.shell/kirizuku-starter.jsonl.next",
    // One record per start, so a start loop fills it with a few dozen at most.
    bounds: Bounds { max_bytes: 64 * 1024, max_age_ms: 24 * 60 * 60 * 1000 },
};

const LOCK_PATH: &CStr = c"/data/user_de/0/com.android.shell/shizuku_starter.lock";

/// How long the starter watches the new server, and how often: a server that dies the moment the starter leaves and
/// one that runs without handing its binder over look the same from the app, and are different bugs.
const WATCH_ATTEMPTS: u32 = 15;
const WATCH_INTERVAL_MS: u32 = 200;

/// Time for the system to reclaim a killed server's sockets and binder.
const AFTER_KILL_MS: u32 = 100;

/// How much of each `/proc/<pid>` file the old-server scan reads.
const PROC_READ_MAX: usize = 4096;

/// The version that built this starter, which is the installed kirizuku's; AGP's `CMake` passes it to cargo.
fn app_version() -> Option<AppVersion> {
    let name = option_env!("KIRIZUKU_VERSION_NAME")?;
    let code = option_env!("KIRIZUKU_VERSION_CODE")?.parse().ok()?;
    Some(AppVersion { name, code })
}

const fn build(api_level: Option<u32>) -> Build {
    if cfg!(feature = "jdwp") { Build::Debug { api_level } } else { Build::Release }
}

/// Ends with the server that started it, until the shutdown comes: from then on the command is run to its end.
fn run_at_shutdown(command: &CStr) -> ! {
    if sys::end_with_parent(true) {
        sys::wait_for_property(shutdown::PROPERTY);
        let _ = sys::end_with_parent(false);
        // Last, as a change of user takes the parent's hold away. Root would follow a link left in the shell's folder.
        if Caller::of(sys::uid()) == Some(Caller::Root) && drop_powers(sys::take_drop_step).is_err() {
            sys::exit(1)
        }
        let _ = sys::execvp(&[c"/system/bin/sh", c"-c", command]);
    }
    sys::exit(1)
}

pub fn run<'a>(args: impl Iterator<Item = &'a CStr> + Clone) -> ! {
    if let Some(command) = shutdown::command(args.clone()) {
        run_at_shutdown(command);
    }
    start(args)
}

/// Where the plain log goes: the first place that opens, as the shell user.
fn open_plain_log(plan: &LogPlan) -> Option<(Fd, &Path)> {
    sys::as_shell(|| {
        for dir in &plan.dirs {
            let _ = sys::mkdir(dir.as_cstr());
        }
        plan.candidates.iter().find_map(|path| Some((sys::open_log(path.as_cstr(), LOG_MAX_BYTES)?, path)))
    })?
}

fn start<'a>(args: impl Iterator<Item = &'a CStr> + Clone) -> ! {
    let logger = Logger::new(Process::Starter, app_version(), SPOOL);
    let unit = Logger::begin();

    let mut exe_buf = [0_u8; PATH_MAX];
    let exe = sys::readlink(c"/proc/self/exe", &mut exe_buf);
    let drop_asked = drop_argument(args.clone());
    let given = apk_argument(args);
    let derived = exe.ok().and_then(apk_from_exe);
    let package = exe.ok().and_then(package_from_path);
    let plan = package.and_then(LogPlan::new);

    let uid = sys::uid();
    let powers = Caller::of(uid).map(|caller| Powers::of(caller, drop_asked));
    if matches!(powers, Some(Powers::Root | Powers::DroppedToShell)) {
        // First, as the storage below looks different from inside the app.
        sys::leave_app();
    }
    // Before anything can fail, so the uid guard below is in the plain log too.
    let opened = plan.as_ref().and_then(open_plain_log);
    let (log, log_path) = opened.unzip();
    let out = Output { log };
    let mut progress = Progress {
        uid: Some(uid),
        dropped: powers.map(|powers| powers == Powers::DroppedToShell),
        package,
        stdout_log: log_path.map(Path::as_bytes),
        ..Progress::default()
    };
    match (log_path, &plan) {
        (Some(path), _) => {
            out.say(Say::LogStart);
            out.say(Say::LogIs(path.as_bytes()));
        }
        (None, Some(plan)) => out.say(Say::NoLogPlace(plan.files_dir().as_bytes())),
        (None, None) => {}
    }

    let exit = 'run: {
        let Some(powers) = powers else {
            out.say(Say::WrongUid(uid));
            break 'run ExitCode::WrongUid;
        };
        let lock = sys::as_shell(|| sys::try_lock_exclusive(LOCK_PATH)).unwrap_or(Err(Errno(libc::EPERM)));
        let _lock = match lock {
            Ok(Some(lock)) => Some(lock),
            Ok(None) => {
                out.say(Say::AlreadyLocked);
                break 'run ExitCode::Success;
            }
            Err(errno) => {
                out.say(Say::LockFailed(errno.0));
                if errno == Errno(libc::ELOOP) || errno == Errno(libc::EPERM) {
                    break 'run ExitCode::SelfPath;
                }
                None
            }
        };
        out.say(Say::Begin);

        if given.is_some_and(|apk| sys::access(apk).is_ok()) {
            out.say(Say::ApkFromArgv);
        }
        let Some(apk) = given.or_else(|| derived.as_ref().map(Path::as_cstr)) else {
            if let Err(errno) = exe {
                out.say(Say::Readlink(sys::strerror(errno).to_bytes()));
                progress.error = Some(Failure { call: Call::Readlink, errno });
                break 'run ExitCode::SelfPath;
            }
            out.say(Say::NoManagerPath);
            break 'run ExitCode::ApkPath;
        };
        progress.apk_path = Some(apk.to_bytes());
        out.say(Say::ApkIs(apk.to_bytes()));
        if let Err(errno) = sys::access(apk) {
            out.say(Say::CannotAccess(apk.to_bytes()));
            progress.error = Some(Failure { call: Call::Access, errno });
            break 'run ExitCode::ApkPath;
        }
        // The kernel takes no path of PATH_MAX bytes or more, so one it let through fits.
        let apk_path = Path::concat(&[apk.to_bytes()]).expect("an accessible path is under PATH_MAX");

        // Only once a new one can be started in their place.
        progress.old_servers = Some(kill_old_servers(&out));
        out.say(Say::Starting);
        if powers == Powers::DroppedToShell {
            // Here and not in the child, as only the starter writes a record.
            progress.ksu_no_escape = sys::give_up_kernelsu();
        }
        let process = AppProcess::new(&apk_path, Abi::CURRENT, build(logger.environment().api_level), powers);
        match start_server(&out, apk, &process) {
            Ok((server, exec_failure)) => {
                progress.server = Some(server);
                progress.error = exec_failure;
                out.say(Say::Done);
                ExitCode::Success
            }
            Err(failure) => {
                progress.error = Some(failure);
                failure.call.exit()
            }
        }
    };

    let _ = sys::as_shell(|| logger.write(unit, &StarterRun { progress: &progress, end: End::Exit(exit) }));
    sys::exit(exit.code())
}

/// Kills every old server this uid may kill. The shell cannot kill one that root started: kirizuku asks that one to
/// go before it starts another, and if it stays all the same, the new server's bind fails and says so.
fn kill_old_servers(out: &Output) -> OldServers {
    out.say(Say::Checking);
    let me = sys::pid();
    let mut old = OldServers::default();
    sys::for_each_process(|pid, dir| {
        if pid <= 1 || pid == me {
            return;
        }
        let (mut comm, mut cmdline, mut stat) = ([0; PROC_READ_MAX], [0; PROC_READ_MAX], [0; PROC_READ_MAX]);
        let files = ProcFiles {
            comm: sys::read_at(dir, c"comm", &mut comm),
            cmdline: sys::read_at(dir, c"cmdline", &mut cmdline),
            stat: sys::read_at(dir, c"stat", &mut stat),
        };
        if !is_old_server(&files) {
            return;
        }
        old.found += 1;
        out.say(Say::Found(pid));
        match sys::kill(pid) {
            Ok(()) => {
                old.killed += 1;
                out.say(Say::Killed(pid));
            }
            Err(Errno(libc::EPERM)) => {
                old.unkillable += 1;
                out.say(Say::CannotKill(pid));
            }
            Err(_) => {
                old.unkillable += 1;
                out.say(Say::FailedToKill(pid));
            }
        }
    });
    if old.killed == 0 {
        out.say(Say::NoneRunning);
    } else {
        out.say(Say::Terminated(old.killed));
        sys::sleep_ms(AFTER_KILL_MS);
    }
    old
}

/// Forks the server and watches its first seconds: the server, and why no `exec` worked when none did.
fn start_server(out: &Output, apk: &CStr, process: &AppProcess) -> Result<(Server, Option<Failure>), Failure> {
    let (reports, report) = sys::pipe().map_err(|errno| {
        out.say(Say::NoPipe);
        Failure { call: Call::Pipe, errno }
    })?;
    let pid = match sys::fork() {
        Ok(Forked::Child) => {
            drop(reports);
            child(out, apk, process, &report)
        }
        Ok(Forked::Parent(pid)) => pid,
        Err(errno) => {
            out.say(Say::NoFork);
            return Err(Failure { call: Call::Fork, errno });
        }
    };
    drop(report);
    // The child's end closes when its exec succeeds or it exits, which ends this read.
    let mut buf = [0; REPORTS_MAX];
    let execs = execs(reports.read_all(&mut buf), process.powers());
    if let Some(failure @ Failure { call: Call::Drop(_), .. }) = execs.failure {
        out.say(Say::CannotDrop { call: failure.call.name(), errno: failure.errno.0 });
        return Err(failure);
    }
    out.say(Say::ServerPid(pid));

    let watch = watch(pid);
    out.say(match watch.end {
        WatchEnd::Running => Say::Running(watch.watched_ms),
        WatchEnd::Exited(code) => Say::Exited { code, after_ms: watch.watched_ms },
        WatchEnd::Signalled(signal) => Say::Signalled { signal, after_ms: watch.watched_ms },
    });
    Ok((Server { pid, exec_attempts: execs.attempts, watch }, execs.failure))
}

/// The forked child: becomes the server, or tells the starter why it could not, and never writes a record.
fn child(out: &Output, apk: &CStr, process: &AppProcess, report: &Fd) -> ! {
    IN_CHILD.store(true, Ordering::Relaxed);
    sys::detach();
    for (name, value) in process.powers().environment().iter().copied().chain([(c"CLASSPATH", apk)]) {
        if let Err(errno) = sys::setenv(name, value) {
            let _ = report.write_all(&Report::Environment(errno).encode());
            sys::exit_child(ExitCode::SetClasspath.code());
        }
    }
    if process.powers() == Powers::DroppedToShell {
        sys::clear_umask();
        if let Err((step, errno)) = drop_powers(sys::take_drop_step) {
            let _ = report.write_all(&Report::Drop(step, errno).encode());
            sys::exit_child(ExitCode::Drop.code());
        }
    }
    for _ in 0..SERVER_ATTEMPTS {
        let errno = sys::execvp(process.args().as_slice());
        let message = sys::strerror(errno);
        out.say(Say::CannotExec { path: APP_PROCESS.to_bytes(), errno: errno.0, message: message.to_bytes() });
        let _ = report.write_all(&Report::Exec(errno).encode());
        sys::sleep_ms(SERVER_ATTEMPT_INTERVAL_MS);
    }
    out.say(Say::GaveUp(SERVER_ATTEMPTS));
    sys::exit_child(ExitCode::AppProcess.code())
}

fn watch(pid: i32) -> Watch {
    for watched in 0..WATCH_ATTEMPTS {
        if let Some(end) = sys::try_wait(pid) {
            return Watch { end, watched_ms: watched * WATCH_INTERVAL_MS };
        }
        sys::sleep_ms(WATCH_INTERVAL_MS);
    }
    Watch { end: WatchEnd::Running, watched_ms: WATCH_ATTEMPTS * WATCH_INTERVAL_MS }
}

/// The starter's output: its protocol lines, and their copy in the plain starter log when it has one.
struct Output {
    log: Option<Fd>,
}

impl Output {
    fn say(&self, say: Say<'_>) {
        let mut line = Line::new();
        say.render(&mut line);
        sys::write_stdio(say.stream(), line.as_bytes());
        if let (true, Some(log)) = (say.copied(), &self.log) {
            let _ = log.write_all(line.as_bytes());
        }
    }
}

/// Set first thing in the forked child, so a panic there leaves the record to the starter, which sees it as the
/// server's signal.
static IN_CHILD: AtomicBool = AtomicBool::new(false);

/// A panic is a bug: the run still leaves its record, with where it happened, and then aborts.
#[panic_handler]
fn panic(info: &PanicInfo<'_>) -> ! {
    static PANICKING: AtomicBool = AtomicBool::new(false);
    if !PANICKING.swap(true, Ordering::Relaxed) && !IN_CHILD.load(Ordering::Relaxed) {
        let at = info.location().map(|at| PanicAt { file: at.file(), line: at.line() });
        let logger = Logger::new(Process::Starter, app_version(), SPOOL);
        let _ = sys::as_shell(|| {
            logger.write(Logger::begin(), &StarterRun { progress: &Progress::default(), end: End::Panic(at) });
        });
    }
    sys::abort()
}
