//! What the forked child tells the starter about its `exec`s, over a pipe that closes itself when `exec` succeeds.

use log::Errno;

use crate::identity::{DropStep, Powers};
use crate::run::{Call, Failure};

/// How many times the child tries to exec the server before giving up, and how far apart.
pub const SERVER_ATTEMPTS: u32 = 16;
pub const SERVER_ATTEMPT_INTERVAL_MS: u32 = 16;

/// One report on the pipe: a kind and an errno, four bytes each.
pub const REPORT_LEN: usize = 8;

/// The most the child can write: one report per attempt, or the one that ends it before any.
pub const REPORTS_MAX: usize = SERVER_ATTEMPTS as usize * REPORT_LEN;

/// Linux's, which the host's tests have no `libc` for.
const EACCES: Errno = Errno(13);

/// The kinds from here on are [`Report::Drop`]'s, one for each step.
const FIRST_DROP_KIND: u32 = 2;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Report {
    /// The environment could not be set; the child exits without trying.
    Environment(Errno),
    /// A power of root's could not be given up; the child exits without trying.
    Drop(DropStep, Errno),
    /// One `exec` failed.
    Exec(Errno),
}

impl Report {
    pub fn encode(self) -> [u8; REPORT_LEN] {
        let (kind, Errno(errno)) = match self {
            Self::Environment(errno) => (0, errno),
            Self::Exec(errno) => (1, errno),
            Self::Drop(step, errno) => (FIRST_DROP_KIND + step.index(), errno),
        };
        let mut bytes = [0; REPORT_LEN];
        bytes[..4].copy_from_slice(&kind.to_le_bytes());
        bytes[4..].copy_from_slice(&errno.to_le_bytes());
        bytes
    }

    fn decode(bytes: [u8; REPORT_LEN]) -> Option<Self> {
        let (kind, errno) = bytes.split_at(4);
        let kind = u32::from_le_bytes(kind.try_into().ok()?);
        let errno = Errno(i32::from_le_bytes(errno.try_into().ok()?));
        match kind {
            0 => Some(Self::Environment(errno)),
            1 => Some(Self::Exec(errno)),
            _ => DropStep::from_index(kind - FIRST_DROP_KIND).map(|step| Self::Drop(step, errno)),
        }
    }
}

/// How the child's `exec`s went, read from everything it wrote before the pipe closed.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Execs {
    pub attempts: u32,
    /// Why no `exec` succeeded; none when one did.
    pub failure: Option<Failure>,
}

/// The pipe closes when `exec` succeeds, or when the child exits: after every attempt failed, or before the
/// first. So fewer failures than attempts means the last attempt was the server.
///
/// The shell's context, which the drop asks for, is only checked by `exec`: refused there, the drop failed.
pub fn execs(reports: &[u8], powers: Powers) -> Execs {
    let mut failed = 0;
    let mut last = None;
    for report in reports.as_chunks::<REPORT_LEN>().0.iter().filter_map(|report| Report::decode(*report)) {
        match report {
            Report::Environment(errno) => {
                return Execs { attempts: failed, failure: Some(Failure { call: Call::Setenv, errno }) };
            }
            Report::Drop(step, errno) => {
                return Execs { attempts: failed, failure: Some(Failure { call: Call::Drop(step), errno }) };
            }
            Report::Exec(errno) => {
                failed += 1;
                last = Some(errno);
            }
        }
    }
    match last {
        Some(errno) if failed >= SERVER_ATTEMPTS => {
            let is_drop = powers == Powers::DroppedToShell && errno == EACCES;
            let call = if is_drop { Call::Drop(DropStep::Context) } else { Call::Execvp };
            Execs { attempts: failed, failure: Some(Failure { call, errno }) }
        }
        _ => Execs { attempts: failed + 1, failure: None },
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn reports(reports: &[Report]) -> Vec<u8> {
        reports.iter().flat_map(|report| report.encode()).collect()
    }

    #[test]
    fn the_first_exec_succeeding() {
        assert_eq!(execs(&[], Powers::Shell), Execs { attempts: 1, failure: None });
    }

    #[test]
    fn an_exec_succeeding_after_failures() {
        let enoent = Report::Exec(Errno(2));
        assert_eq!(execs(&reports(&[enoent, enoent]), Powers::Shell), Execs { attempts: 3, failure: None });
    }

    #[test]
    fn every_exec_failing() {
        let all: Vec<Report> = (0..SERVER_ATTEMPTS).map(|_| Report::Exec(Errno(13))).collect();
        let failure = Some(Failure { call: Call::Execvp, errno: Errno(13) });
        assert_eq!(execs(&reports(&all), Powers::Root), Execs { attempts: SERVER_ATTEMPTS, failure });

        let drop = Some(Failure { call: Call::Drop(DropStep::Context), errno: Errno(13) });
        assert_eq!(execs(&reports(&all), Powers::DroppedToShell), Execs { attempts: SERVER_ATTEMPTS, failure: drop });
    }

    #[test]
    fn a_drop_failing_before_any_exec() {
        let failure = Some(Failure { call: Call::Drop(DropStep::Uid), errno: Errno(1) });
        assert_eq!(
            execs(&reports(&[Report::Drop(DropStep::Uid, Errno(1))]), Powers::DroppedToShell),
            Execs { attempts: 0, failure }
        );
    }

    #[test]
    fn the_environment_failing_before_any_exec() {
        let failure = Some(Failure { call: Call::Setenv, errno: Errno(12) });
        assert_eq!(execs(&reports(&[Report::Environment(Errno(12))]), Powers::Shell), Execs { attempts: 0, failure });
    }

    #[test]
    fn a_report_cut_short_is_ignored() {
        let mut bytes = reports(&[Report::Exec(Errno(2))]);
        bytes.extend_from_slice(&[1, 0, 0]);
        assert_eq!(execs(&bytes, Powers::Shell), Execs { attempts: 2, failure: None });
    }
}
