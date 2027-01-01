//! The starter's one record per run, `starter_run`, built as the run goes and written once when it ends.

use core::fmt::{self, Display};

use log::{Errno, Event, Fields, Level};

use crate::exit::ExitCode;
use crate::identity::DropStep;

/// The system call that failed, as the record's `error` names it with its errno.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Call {
    Readlink,
    Access,
    Pipe,
    Fork,
    Setenv,
    Execvp,
    Drop(DropStep),
}

impl Call {
    /// What the starter exits with when this call kept it from a server to watch.
    pub const fn exit(self) -> ExitCode {
        match self {
            Self::Drop(_) => ExitCode::Drop,
            Self::Readlink | Self::Access | Self::Pipe | Self::Fork | Self::Setenv | Self::Execvp => ExitCode::Fork,
        }
    }

    pub const fn name(self) -> &'static str {
        match self {
            Self::Readlink => "readlink",
            Self::Access => "access",
            Self::Pipe => "pipe",
            Self::Fork => "fork",
            Self::Setenv => "setenv",
            Self::Execvp => "execvp",
            Self::Drop(step) => step.name(),
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Failure {
    pub call: Call,
    pub errno: Errno,
}

impl Display for Failure {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{}: {}", self.call.name(), self.errno)
    }
}

/// What the scan for old servers found and did.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct OldServers {
    pub found: u32,
    pub killed: u32,
    /// Ones this uid may not kill, and ones that would not die for another reason.
    pub unkillable: u32,
}

/// How the new server's first seconds ended.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum WatchEnd {
    Running,
    Exited(i32),
    Signalled(i32),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Watch {
    pub end: WatchEnd,
    pub watched_ms: u32,
}

/// The forked server, from its pid to how its first seconds went.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Server {
    pub pid: i32,
    pub exec_attempts: u32,
    pub watch: Watch,
}

/// What a run learnt and did, filled in as it goes; each field stays absent until the run gets that far.
#[derive(Default)]
pub struct Progress<'a> {
    pub uid: Option<u32>,
    /// Whether the server was to run without root's powers.
    pub dropped: Option<bool>,
    /// Whether `KernelSU`, where there is one, keeps a dropped server from becoming root again.
    pub ksu_no_escape: Option<bool>,
    pub package: Option<&'a [u8]>,
    pub stdout_log: Option<&'a [u8]>,
    pub apk_path: Option<&'a [u8]>,
    pub old_servers: Option<OldServers>,
    pub server: Option<Server>,
    pub error: Option<Failure>,
}

/// How a run ended: with an exit code, or a panic, which is a bug.
#[derive(Clone, Copy, Debug)]
pub enum End<'a> {
    Exit(ExitCode),
    /// Where the panic was, when core says.
    Panic(Option<PanicAt<'a>>),
}

pub struct StarterRun<'a> {
    pub progress: &'a Progress<'a>,
    pub end: End<'a>,
}

impl StarterRun<'_> {
    /// Started only when the starter got as far as exiting 0 and the server outlived the watch.
    const fn started(&self) -> bool {
        matches!(self.end, End::Exit(ExitCode::Success))
            && matches!(self.progress.server, Some(Server { watch: Watch { end: WatchEnd::Running, .. }, .. }))
    }
}

#[derive(Clone, Copy, Debug)]
pub struct PanicAt<'a> {
    pub file: &'a str,
    pub line: u32,
}

/// The `error` of a panicked run.
struct Panicked<'a>(Option<PanicAt<'a>>);

impl Display for Panicked<'_> {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self.0 {
            Some(PanicAt { file, line }) => write!(f, "panic: {file}:{line}"),
            None => f.write_str("panic"),
        }
    }
}

impl Event for StarterRun<'_> {
    const NAME: &'static str = "starter_run";

    fn level(&self) -> Level {
        if self.started() { Level::Info } else { Level::Error }
    }

    fn fields(&self, out: &mut Fields) {
        let progress = self.progress;
        out.number("uid", progress.uid.map(u64::from));
        out.flag("dropped", progress.dropped);
        out.flag("ksu_no_escape", progress.ksu_no_escape);
        if let Some(old) = progress.old_servers {
            out.number("old_servers_found", u64::from(old.found));
            out.number("old_servers_killed", u64::from(old.killed));
            out.number("old_servers_unkillable", u64::from(old.unkillable));
        }
        if let Some(server) = progress.server {
            out.signed("server_pid", i64::from(server.pid));
            out.number("exec_attempts", u64::from(server.exec_attempts));
            let (watch, code, signal) = match server.watch.end {
                WatchEnd::Running => ("running", None, None),
                WatchEnd::Exited(code) => ("exited", Some(code), None),
                WatchEnd::Signalled(signal) => ("signalled", None, Some(signal)),
            };
            out.word("server_watch", watch);
            out.signed("server_exit_code", code.map(i64::from));
            out.signed("server_signal", signal.map(i64::from));
            out.number("watched_ms", u64::from(server.watch.watched_ms));
        }
        out.word("outcome", if self.started() { "started" } else { "failed" });
        match self.end {
            End::Exit(exit) => {
                out.word("exit_code", exit.name());
                out.display("error", progress.error.as_ref().map(|failure| failure as &dyn Display));
            }
            End::Panic(at) => out.display("error", Some(&Panicked(at))),
        }
        out.text("package", progress.package);
        out.text("apk_path", progress.apk_path);
        out.text("stdout_log", progress.stdout_log);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use log::{AppVersion, ElapsedMs, Environment, Mirror, Process, Prop, RECORD_MAX, RecordId, Stamp, WallMs, render};
    use serde_json::{Map, Value};

    const ALL_EXITS: [ExitCode; 8] = [
        ExitCode::Success,
        ExitCode::SelfPath,
        ExitCode::SetClasspath,
        ExitCode::Fork,
        ExitCode::AppProcess,
        ExitCode::WrongUid,
        ExitCode::ApkPath,
        ExitCode::Drop,
    ];

    fn environment() -> Environment {
        Environment {
            process: Process::Starter,
            pid: 4242,
            app: Some(AppVersion { name: "1.4.6", code: 1234 }),
            api_level: Some(36),
            abi: Prop::new(b"arm64-v8a"),
            device: Prop::new(b"Test Phone"),
            build_fingerprint: Prop::new(b"test/phone/phone:16/BP2A/1:user/release-keys"),
        }
    }

    fn rendered(progress: &Progress<'_>, end: End<'_>) -> Map<String, Value> {
        let stamp = Stamp {
            id: RecordId::from_random(77),
            parent: None,
            time: WallMs(1_800_000_000_000),
            uptime: ElapsedMs(9_000),
            duration_ms: Some(3_300),
            user_unlocked: Some(false),
        };
        let record = render(&environment(), &stamp, &StarterRun { progress, end });
        let line = String::from_utf8(record.body().to_vec()).expect("UTF-8");
        match serde_json::from_str(&line).expect("valid JSON") {
            Value::Object(fields) => fields,
            other => panic!("not an object: {other}"),
        }
    }

    fn full() -> Progress<'static> {
        Progress {
            uid: Some(2000),
            dropped: Some(false),
            ksu_no_escape: Some(false),
            package: Some(b"moe.shizuku.privileged.api"),
            stdout_log: Some(b"/storage/emulated/0/Android/data/moe.shizuku.privileged.api/files/starter.log"),
            apk_path: Some(b"/data/app/~~t/moe.shizuku.privileged.api-h/base.apk"),
            old_servers: Some(OldServers { found: 2, killed: 1, unkillable: 1 }),
            server: Some(Server {
                pid: 9876,
                exec_attempts: 1,
                watch: Watch { end: WatchEnd::Running, watched_ms: 3000 },
            }),
            error: None,
        }
    }

    #[test]
    fn a_started_run_has_every_field() {
        let fields = rendered(&full(), End::Exit(ExitCode::Success));
        assert_eq!(fields["event"], "starter_run");
        assert_eq!(fields["level"], "info");
        assert_eq!(fields["process"], "starter");
        assert_eq!(fields["outcome"], "started");
        assert_eq!(fields["exit_code"], "success");
        assert_eq!(fields["server_watch"], "running");
        assert_eq!(fields["watched_ms"], 3000);
        assert_eq!(fields["old_servers_unkillable"], 1);
        assert_eq!(fields["package"], "moe.shizuku.privileged.api");
        assert!(fields.get("server_exit_code").is_none() && fields.get("error").is_none());
    }

    #[test]
    fn a_record_for_every_exit_code_and_outcome() {
        for exit in ALL_EXITS {
            let fields = rendered(&full(), End::Exit(exit));
            assert_eq!(fields["exit_code"], exit.name());
            let outcome = if exit == ExitCode::Success { "started" } else { "failed" };
            assert_eq!(fields["outcome"], outcome);
            assert_eq!(fields["level"], if exit == ExitCode::Success { "info" } else { "error" });
        }
    }

    #[test]
    fn a_server_that_dies_at_once_fails_the_run_though_the_starter_exits_0() {
        let mut progress = full();
        progress.server =
            Some(Server { pid: 1, exec_attempts: 1, watch: Watch { end: WatchEnd::Exited(1), watched_ms: 200 } });
        let fields = rendered(&progress, End::Exit(ExitCode::Success));
        assert_eq!(fields["outcome"], "failed");
        assert_eq!(fields["server_watch"], "exited");
        assert_eq!(fields["server_exit_code"], 1);
        progress.server =
            Some(Server { pid: 1, exec_attempts: 1, watch: Watch { end: WatchEnd::Signalled(9), watched_ms: 0 } });
        let fields = rendered(&progress, End::Exit(ExitCode::Success));
        assert_eq!(fields["server_watch"], "signalled");
        assert_eq!(fields["server_signal"], 9);
    }

    #[test]
    fn a_fatal_path_names_the_call_and_its_errno() {
        let progress = Progress {
            uid: Some(2000),
            error: Some(Failure { call: Call::Access, errno: Errno(2) }),
            apk_path: Some(b"/gone/base.apk"),
            ..Progress::default()
        };
        let fields = rendered(&progress, End::Exit(ExitCode::ApkPath));
        assert_eq!(fields["error"], "access: ENOENT");
        assert_eq!(fields["level"], "error");
        assert!(fields.get("server_pid").is_none() && fields.get("old_servers_found").is_none());
    }

    #[test]
    fn a_drop_that_failed_names_its_call() {
        let error = Some(Failure { call: Call::Drop(DropStep::Uid), errno: Errno(1) });
        let progress = Progress { uid: Some(0), dropped: Some(true), error, ..Progress::default() };
        let fields = rendered(&progress, End::Exit(ExitCode::Drop));
        assert_eq!(fields["error"], "setresuid: EPERM");
        assert_eq!(fields["exit_code"], "drop");
        assert_eq!(fields["dropped"], true);
    }

    #[test]
    fn only_a_power_that_could_not_be_given_up_is_a_failed_drop() {
        assert_eq!(Call::Drop(DropStep::Uid).exit(), ExitCode::Drop);
        for call in [Call::Pipe, Call::Fork] {
            assert_eq!(call.exit(), ExitCode::Fork, "{call:?}");
        }
    }

    #[test]
    fn a_panic_is_a_failed_run_with_its_location() {
        let at = PanicAt { file: "starter/src/shell.rs", line: 42 };
        let fields = rendered(&Progress::default(), End::Panic(Some(at)));
        assert_eq!(fields["error"], "panic: starter/src/shell.rs:42");
        assert_eq!(fields["outcome"], "failed");
        assert!(fields.get("exit_code").is_none());
    }

    #[test]
    fn an_over_long_path_is_cut_and_named_and_the_outcome_survives() {
        let long = vec![b'/'; RECORD_MAX * 2];
        let mut progress = full();
        progress.apk_path = Some(&long);
        let fields = rendered(&progress, End::Exit(ExitCode::ApkPath));
        assert_eq!(fields["outcome"], "failed");
        assert_eq!(fields["exit_code"], "apk_path");
        assert_eq!(fields["truncated"], serde_json::json!(["apk_path", "stdout_log"]));
    }

    #[test]
    fn escaping_in_paths() {
        let mut progress = full();
        progress.apk_path = Some(b"/data/app/a\"b\\c\n\x01/base.apk");
        let fields = rendered(&progress, End::Exit(ExitCode::Success));
        assert_eq!(fields["apk_path"], "/data/app/a\"b\\c\n\u{1}/base.apk");
    }

    /// kirizuku's schema file, generated from the app's record types, is the contract: every field the starter
    /// writes must be in it, with its type.
    #[test]
    fn every_record_matches_the_schema_file() {
        let schema: Value = serde_json::from_str(
            &std::fs::read_to_string(concat!(env!("CARGO_MANIFEST_DIR"), "/../../../../../docs/log-schema.json"))
                .expect("docs/log-schema.json"),
        )
        .expect("valid JSON");
        let shared = schema["shared"].as_object().expect("shared fields");
        let own = schema["events"]["starter_run"].as_object().expect("a starter_run event");
        let long = vec![b'x'; RECORD_MAX];
        let mut cut = full();
        cut.stdout_log = Some(&long);
        let mut died = full();
        died.server =
            Some(Server { pid: 1, exec_attempts: 16, watch: Watch { end: WatchEnd::Exited(5), watched_ms: 0 } });
        died.error = Some(Failure { call: Call::Execvp, errno: Errno(13) });
        let cases = [
            rendered(&full(), End::Exit(ExitCode::Success)),
            rendered(&died, End::Exit(ExitCode::Success)),
            rendered(&cut, End::Exit(ExitCode::Success)),
            rendered(&Progress::default(), End::Panic(None)),
        ];
        for fields in cases {
            for (name, value) in &fields {
                if name == "event" {
                    continue;
                }
                let spec = own.get(name).or_else(|| shared.get(name)).unwrap_or_else(|| panic!("{name} not in schema"));
                assert!(matches_type(value, spec), "{name}: {value} against {spec}");
            }
            for (name, spec) in own.iter().chain(shared) {
                if spec["required"] == true {
                    assert!(fields.contains_key(name), "{name} is required");
                }
            }
        }
    }

    /// The spool text kirizuku's own tests collect (`StarterSpoolTest`) is what this renders: a start that failed
    /// before the unlock, then one that started. `KIRIZUKU_WRITE_STARTER_SAMPLE=1` writes it.
    #[test]
    fn the_app_tests_collect_what_the_starter_writes() {
        let sample = concat!(env!("CARGO_MANIFEST_DIR"), "/starter-spool.jsonl");
        let environment = Environment { build_fingerprint: Prop::new(b"test/fp"), ..environment() };
        let line = |id: u64, time: u64, unlocked: bool, run: &StarterRun<'_>, mirror: Mirror| {
            let stamp = Stamp {
                id: RecordId::from_random(id),
                parent: None,
                time: WallMs(time),
                uptime: ElapsedMs(9_000),
                duration_ms: Some(45),
                user_unlocked: Some(unlocked),
            };
            render(&environment, &stamp, run).spool_line(mirror).concat()
        };
        let failed = Progress {
            uid: Some(2000),
            package: Some(b"moe.shizuku.privileged.api"),
            apk_path: Some(b"/data/app/gone/base.apk"),
            old_servers: Some(OldServers::default()),
            error: Some(Failure { call: Call::Access, errno: Errno(2) }),
            ..Progress::default()
        };
        let text = [
            line(
                41,
                1_800_000_000_000,
                false,
                &StarterRun { progress: &failed, end: End::Exit(ExitCode::ApkPath) },
                Mirror::Pending,
            ),
            line(
                42,
                1_800_000_060_000,
                true,
                &StarterRun { progress: &full(), end: End::Exit(ExitCode::Success) },
                Mirror::Done,
            ),
        ]
        .concat();
        if std::env::var("KIRIZUKU_WRITE_STARTER_SAMPLE").as_deref() == Ok("1") {
            std::fs::write(sample, &text).expect("the sample written");
        }
        assert_eq!(std::fs::read(sample).expect("the sample; write it (see above)"), text);
    }

    fn matches_type(value: &Value, spec: &Value) -> bool {
        match spec["type"].as_str().expect("a type") {
            "string" => value.is_string(),
            "integer" => value.is_i64() || value.is_u64(),
            "boolean" => value.is_boolean(),
            "enum" => spec["values"].as_array().expect("values").contains(value),
            "list" => value.as_array().is_some_and(|items| items.iter().all(|item| matches_type(item, &spec["items"]))),
            other => panic!("no check for {other}"),
        }
    }
}
