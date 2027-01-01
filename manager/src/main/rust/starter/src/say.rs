//! The starter's output lines. They are a protocol, not a log: kirizuku's start code reads them from the `adb shell`
//! stream (`StarterOutputFilter.kt`), and a person starting Shizuku over USB reads them too. Their wording, their
//! stream and whether the plain starter log gets a copy are fixed by that parser and by the tests below.

use core::fmt::{self, Write};

use crate::paths::PATH_MAX;

/// Which of the starter's own streams a line goes to.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Stream {
    Stdout,
    Stderr,
}

#[derive(Clone, Copy, Debug)]
pub enum Say<'a> {
    LogStart,
    LogIs(&'a [u8]),
    NoLogPlace(&'a [u8]),
    WrongUid(u32),
    AlreadyLocked,
    LockFailed(i32),
    Begin,
    Checking,
    Found(i32),
    Killed(i32),
    CannotKill(i32),
    FailedToKill(i32),
    NoneRunning,
    Terminated(u32),
    ApkFromArgv,
    /// `perror("readlink")`: the call, then libc's message.
    Readlink(&'a [u8]),
    NoManagerPath,
    ApkIs(&'a [u8]),
    CannotAccess(&'a [u8]),
    Starting,
    NoPipe,
    NoFork,
    /// The call that failed, and its errno: the server was to run without root's powers, and none was started.
    CannotDrop {
        call: &'static str,
        errno: i32,
    },
    CannotExec {
        path: &'a [u8],
        errno: i32,
        message: &'a [u8],
    },
    GaveUp(u32),
    ServerPid(i32),
    Signalled {
        signal: i32,
        after_ms: u32,
    },
    Exited {
        code: i32,
        after_ms: u32,
    },
    Running(u32),
    Done,
}

impl Say<'_> {
    pub const fn stream(&self) -> Stream {
        match self {
            Self::NoLogPlace(_)
            | Self::WrongUid(_)
            | Self::LockFailed(_)
            | Self::CannotKill(_)
            | Self::Readlink(_)
            | Self::NoManagerPath
            | Self::CannotAccess(_)
            | Self::NoPipe
            | Self::NoFork
            | Self::CannotDrop { .. }
            | Self::CannotExec { .. }
            | Self::GaveUp(_)
            | Self::Signalled { .. }
            | Self::Exited { .. } => Stream::Stderr,
            Self::LogStart
            | Self::LogIs(_)
            | Self::AlreadyLocked
            | Self::Begin
            | Self::Checking
            | Self::Found(_)
            | Self::Killed(_)
            | Self::FailedToKill(_)
            | Self::NoneRunning
            | Self::Terminated(_)
            | Self::ApkFromArgv
            | Self::ApkIs(_)
            | Self::Starting
            | Self::ServerPid(_)
            | Self::Running(_)
            | Self::Done => Stream::Stdout,
        }
    }

    /// Whether the plain starter log gets the line too: not the old-server scan's progress, nor `perror`'s line.
    pub const fn copied(&self) -> bool {
        match self {
            Self::Checking
            | Self::Found(_)
            | Self::Killed(_)
            | Self::FailedToKill(_)
            | Self::NoneRunning
            | Self::Terminated(_)
            | Self::ApkFromArgv
            | Self::Readlink(_) => false,
            Self::LogStart
            | Self::LogIs(_)
            | Self::NoLogPlace(_)
            | Self::WrongUid(_)
            | Self::AlreadyLocked
            | Self::LockFailed(_)
            | Self::Begin
            | Self::CannotKill(_)
            | Self::NoManagerPath
            | Self::ApkIs(_)
            | Self::CannotAccess(_)
            | Self::Starting
            | Self::NoPipe
            | Self::NoFork
            | Self::CannotDrop { .. }
            | Self::CannotExec { .. }
            | Self::GaveUp(_)
            | Self::ServerPid(_)
            | Self::Signalled { .. }
            | Self::Exited { .. }
            | Self::Running(_)
            | Self::Done => true,
        }
    }

    pub fn render(&self, out: &mut Line) {
        // A line cut to fit has its marker already; nothing more is written to it.
        let _ = self.write(out);
    }

    fn write(&self, out: &mut Line) -> fmt::Result {
        match *self {
            Self::LogStart => out.text("info: ---- start ----\n"),
            Self::LogIs(path) => out.around("info: starter log is ", path, "\n"),
            Self::NoLogPlace(dir) => out.around("warn: no writable place for the starter's log in ", dir, "\n"),
            Self::WrongUid(uid) => writeln!(out, "fatal: run Shizuku as root or from the adb shell user (uid={uid})."),
            Self::AlreadyLocked => out.text("info: another starter is already running, exiting\n"),
            Self::LockFailed(errno) => {
                writeln!(out, "warn: could not acquire starter lock (errno={errno}), continuing")
            }
            Self::Begin => out.text("info: starter begin\n"),
            Self::Checking => out.text("info: checking for existing server processes...\n"),
            Self::Found(pid) => writeln!(out, "info: found active server process {pid}"),
            Self::Killed(pid) => writeln!(out, "info: killed process {pid}"),
            Self::CannotKill(pid) => writeln!(out, "warn: can't kill {pid} (owned by another uid), starting anyway"),
            Self::FailedToKill(pid) => writeln!(out, "warn: failed to kill {pid}"),
            Self::NoneRunning => out.text("info: no existing server process running\n"),
            Self::Terminated(count) => writeln!(out, "info: cleanly terminated {count} existing process(es)"),
            Self::ApkFromArgv => out.text("info: use apk path from argv\n"),
            Self::Readlink(message) => out.around("readlink: ", message, "\n"),
            Self::NoManagerPath => out.text("fatal: can't get path of manager\n"),
            Self::ApkIs(path) => out.around("info: apk path is ", path, "\n"),
            Self::CannotAccess(path) => out.around("fatal: can't access manager ", path, "\n"),
            Self::Starting => out.text("info: starting server...\n"),
            Self::NoPipe => out.text("fatal: can't create pipe\n"),
            Self::NoFork => out.text("fatal: can't fork\n"),
            Self::CannotDrop { call, errno } => writeln!(out, "fatal: can't drop root's powers ({call}: {errno})"),
            Self::CannotExec { path, errno, message } => {
                out.around("warn: can't exec ", path, "")?;
                write!(out, " ({errno}: ")?;
                out.around("", message, ")\n")
            }
            Self::GaveUp(attempts) => writeln!(out, "fatal: can't start the server after {attempts} attempts"),
            Self::ServerPid(pid) => writeln!(out, "info: shizuku_server pid is {pid}"),
            Self::Signalled { signal, after_ms } => {
                writeln!(out, "warn: the server was killed by signal {signal}, {after_ms} ms after it started")
            }
            Self::Exited { code, after_ms } => {
                writeln!(out, "warn: the server exited with {code}, {after_ms} ms after it started")
            }
            Self::Running(after_ms) => {
                writeln!(out, "info: the server is still running {after_ms} ms after it was started")
            }
            Self::Done => out.text("info: shizuku_starter exit with 0\n"),
        }
    }
}

/// The longest line: the longest path and the words around it.
const LINE_MAX: usize = PATH_MAX + 128;

/// What marks a line cut to fit, newline included.
const CUT: &[u8] = b"...\n";

/// One output line in a fixed buffer; one that would not fit ends in [`CUT`] instead.
pub struct Line {
    buf: [u8; LINE_MAX],
    len: usize,
    cut: bool,
}

impl Line {
    pub const fn new() -> Self {
        Self { buf: [0; LINE_MAX], len: 0, cut: false }
    }

    pub fn as_bytes(&self) -> &[u8] {
        &self.buf[..self.len]
    }

    fn text(&mut self, text: &str) -> fmt::Result {
        self.bytes(text.as_bytes())
    }

    fn around(&mut self, before: &str, bytes: &[u8], after: &str) -> fmt::Result {
        self.text(before)?;
        self.bytes(bytes)?;
        self.text(after)
    }

    fn bytes(&mut self, bytes: &[u8]) -> fmt::Result {
        if self.cut {
            return Err(fmt::Error);
        }
        let room = LINE_MAX - CUT.len() - self.len;
        if bytes.len() > room {
            self.buf[self.len..self.len + room].copy_from_slice(&bytes[..room]);
            self.buf[LINE_MAX - CUT.len()..].copy_from_slice(CUT);
            self.len = LINE_MAX;
            self.cut = true;
            return Err(fmt::Error);
        }
        self.buf[self.len..self.len + bytes.len()].copy_from_slice(bytes);
        self.len += bytes.len();
        Ok(())
    }
}

impl Write for Line {
    fn write_str(&mut self, text: &str) -> fmt::Result {
        self.text(text)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn said(say: Say<'_>) -> String {
        let mut line = Line::new();
        say.render(&mut line);
        String::from_utf8(line.as_bytes().to_vec()).expect("UTF-8")
    }

    /// Every line, worded as the C++ starter printed it and kirizuku's `StarterOutputFilter` reads it.
    #[test]
    fn every_line_as_the_app_reads_it() {
        let lines = [
            (Say::LogStart, "info: ---- start ----\n"),
            (Say::LogIs(b"/s/starter.log"), "info: starter log is /s/starter.log\n"),
            (Say::NoLogPlace(b"/s/files"), "warn: no writable place for the starter's log in /s/files\n"),
            (Say::WrongUid(10_123), "fatal: run Shizuku as root or from the adb shell user (uid=10123).\n"),
            (Say::AlreadyLocked, "info: another starter is already running, exiting\n"),
            (Say::LockFailed(13), "warn: could not acquire starter lock (errno=13), continuing\n"),
            (Say::Begin, "info: starter begin\n"),
            (Say::Checking, "info: checking for existing server processes...\n"),
            (Say::Found(42), "info: found active server process 42\n"),
            (Say::Killed(42), "info: killed process 42\n"),
            (Say::CannotKill(42), "warn: can't kill 42 (owned by another uid), starting anyway\n"),
            (Say::FailedToKill(42), "warn: failed to kill 42\n"),
            (Say::NoneRunning, "info: no existing server process running\n"),
            (Say::Terminated(2), "info: cleanly terminated 2 existing process(es)\n"),
            (Say::ApkFromArgv, "info: use apk path from argv\n"),
            (Say::Readlink(b"No such file or directory"), "readlink: No such file or directory\n"),
            (Say::NoManagerPath, "fatal: can't get path of manager\n"),
            (Say::ApkIs(b"/a/base.apk"), "info: apk path is /a/base.apk\n"),
            (Say::CannotAccess(b"/a/base.apk"), "fatal: can't access manager /a/base.apk\n"),
            (Say::Starting, "info: starting server...\n"),
            (Say::NoPipe, "fatal: can't create pipe\n"),
            (Say::NoFork, "fatal: can't fork\n"),
            (Say::CannotDrop { call: "setresuid", errno: 1 }, "fatal: can't drop root's powers (setresuid: 1)\n"),
            (
                Say::CannotExec { path: b"/system/bin/app_process", errno: 2, message: b"No such file or directory" },
                "warn: can't exec /system/bin/app_process (2: No such file or directory)\n",
            ),
            (Say::GaveUp(16), "fatal: can't start the server after 16 attempts\n"),
            (Say::ServerPid(9876), "info: shizuku_server pid is 9876\n"),
            (
                Say::Signalled { signal: 9, after_ms: 200 },
                "warn: the server was killed by signal 9, 200 ms after it started\n",
            ),
            (Say::Exited { code: 1, after_ms: 0 }, "warn: the server exited with 1, 0 ms after it started\n"),
            (Say::Running(3000), "info: the server is still running 3000 ms after it was started\n"),
            (Say::Done, "info: shizuku_starter exit with 0\n"),
        ];
        for (say, text) in lines {
            assert_eq!(said(say), text);
        }
    }

    #[test]
    fn streams_and_copies_as_before() {
        assert_eq!(Say::WrongUid(0).stream(), Stream::Stderr);
        assert_eq!(Say::Signalled { signal: 9, after_ms: 0 }.stream(), Stream::Stderr);
        assert_eq!(Say::Running(0).stream(), Stream::Stdout);
        assert_eq!(Say::Found(1).stream(), Stream::Stdout);
        assert!(Say::CannotKill(1).copied());
        assert!(!Say::Found(1).copied());
        assert!(!Say::Readlink(b"").copied());
        assert!(Say::ServerPid(1).copied());
    }

    #[test]
    fn a_line_too_long_is_cut_and_marked() {
        let long = [b'p'; LINE_MAX];
        let text = said(Say::ApkIs(&long));
        assert_eq!(text.len(), LINE_MAX);
        assert!(text.starts_with("info: apk path is ppp") && text.ends_with("p...\n"));
    }
}
