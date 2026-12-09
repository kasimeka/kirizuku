//! Pairing's native record, `pairing_native`: one for each failure, whose reason Java is not told, and one for a
//! panic. Never the password or a key: the record has no field that could carry one. They go to logcat only, under
//! the app's process, as the library runs inside it with no spool of its own.

use core::fmt::{self, Display};

use log::{Event, Fields, Level};

use crate::failure::Failure;

#[derive(Clone, Copy, Debug)]
pub struct PanicAt<'a> {
    pub file: &'a str,
    pub line: u32,
}

#[derive(Clone, Copy, Debug)]
pub enum PairingNative<'a> {
    Failed(Failure),
    /// Where the panic was, when core says.
    Panicked(Option<PanicAt<'a>>),
}

/// A panic's place, for the record's `error`.
struct Place<'a>(Option<PanicAt<'a>>);

impl Display for Place<'_> {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self.0 {
            Some(PanicAt { file, line }) => write!(f, "panic: {file}:{line}"),
            None => f.write_str("panic"),
        }
    }
}

impl Event for PairingNative<'_> {
    const NAME: &'static str = "pairing_native";

    fn level(&self) -> Level {
        Level::Error
    }

    fn fields(&self, out: &mut Fields) {
        match *self {
            Self::Failed(failure) => out.word("what", failure.name()),
            Self::Panicked(at) => {
                out.word("what", "panicked");
                out.display("error", Some(&Place(at)));
            }
        }
    }
}

/// Writes the record to logcat.
#[cfg(target_os = "android")]
pub fn report(event: &PairingNative<'_>) {
    use log::{Logger, Process};
    Logger::logcat_only(Process::App, app_version()).write(Logger::begin(), event);
}

/// The app's version, which AGP's `CMake` passes to cargo (../CMakeLists.txt); the library is the app's own.
#[cfg(target_os = "android")]
fn app_version() -> Option<log::AppVersion> {
    let name = option_env!("KIRIZUKU_VERSION_NAME")?;
    let code = option_env!("KIRIZUKU_VERSION_CODE")?.parse().ok()?;
    Some(log::AppVersion { name, code })
}

#[cfg(test)]
mod tests {
    use log::{AppVersion, ElapsedMs, Environment, Process, Prop, RecordId, Stamp, WallMs, render};
    use serde_json::{Map, Value};

    use super::*;

    fn environment() -> Environment {
        Environment {
            process: Process::App,
            pid: 4242,
            app: Some(AppVersion { name: "1.4.6", code: 1234 }),
            api_level: Some(36),
            abi: Prop::new(b"arm64-v8a"),
            device: Prop::new(b"Test Phone"),
            build_fingerprint: Prop::new(b"test/fp"),
        }
    }

    fn line(id: u64, event: &PairingNative<'_>) -> String {
        let stamp = Stamp {
            id: RecordId::from_random(id),
            parent: None,
            time: WallMs(1_800_000_000_000),
            uptime: ElapsedMs(9_000),
            duration_ms: Some(0),
            user_unlocked: Some(true),
        };
        String::from_utf8(render(&environment(), &stamp, event).body().to_vec()).expect("UTF-8")
    }

    fn fields(event: &PairingNative<'_>) -> Map<String, Value> {
        serde_json::from_str(&line(1, event)).expect("a JSON object")
    }

    #[test]
    fn a_failure_names_only_what_failed() {
        let record = fields(&PairingNative::Failed(Failure::NotDecrypted));
        assert_eq!(record["event"], "pairing_native");
        assert_eq!(record["level"], "error");
        assert_eq!(record["process"], "app");
        assert_eq!(record["what"], "not_decrypted");
        assert!(!record.contains_key("error"));
    }

    #[test]
    fn a_panic_names_its_place() {
        let at = PanicAt { file: "pairing/src/natives.rs", line: 7 };
        let record = fields(&PairingNative::Panicked(Some(at)));
        assert_eq!(record["what"], "panicked");
        assert_eq!(record["error"], "panic: pairing/src/natives.rs:7");
        assert_eq!(fields(&PairingNative::Panicked(None))["error"], "panic");
    }

    /// kirizuku checks these lines against its schema file and reads them back as its `PairingNativeEvent`s (its
    /// `PairingNativeRecordsTest`). `KIRIZUKU_WRITE_PAIRING_SAMPLE=1` writes them.
    #[test]
    fn kirizukus_tests_read_what_pairing_writes() {
        let sample = concat!(env!("CARGO_MANIFEST_DIR"), "/pairing-records.jsonl");
        let at = PanicAt { file: "pairing/src/natives.rs", line: 7 };
        let text: String = Failure::ALL
            .into_iter()
            .map(PairingNative::Failed)
            .chain([PairingNative::Panicked(Some(at)), PairingNative::Panicked(None)])
            .zip(61..)
            .map(|(event, id)| line(id, &event) + "\n")
            .collect();
        if std::env::var("KIRIZUKU_WRITE_PAIRING_SAMPLE").as_deref() == Ok("1") {
            std::fs::write(sample, &text).expect("the sample written");
        }
        assert_eq!(std::fs::read_to_string(sample).expect("the sample; write it (see above)"), text);
    }
}
