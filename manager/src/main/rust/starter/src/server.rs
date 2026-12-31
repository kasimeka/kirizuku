use core::ffi::CStr;

use crate::identity::Powers;
use crate::paths::{PATH_MAX, Path, dirname};
use crate::text::CText;

pub const APP_PROCESS: &CStr = c"/system/bin/app_process";

/// The server's process name; an old server is recognised by it.
const SERVER_NAME: &[u8] = b"shizuku_server";

/// [`SERVER_NAME`] as the kernel's 15-byte `comm` cuts it.
const SERVER_COMM: &[u8] = b"shizuku_serve";

const SERVER_CLASS: &CStr = c"rikka.shizuku.server.ShizukuService";

/// The ABI this starter was built for, which names the server's native library directory.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[allow(dead_code, reason = "each ABI's build constructs only its own")]
pub enum Abi {
    Arm,
    Arm64,
    X86,
    X86_64,
}

impl Abi {
    #[cfg(target_arch = "arm")]
    pub const CURRENT: Self = Self::Arm;
    #[cfg(target_arch = "aarch64")]
    pub const CURRENT: Self = Self::Arm64;
    #[cfg(target_arch = "x86")]
    pub const CURRENT: Self = Self::X86;
    #[cfg(target_arch = "x86_64")]
    pub const CURRENT: Self = Self::X86_64;

    const fn lib_dir(self) -> &'static [u8] {
        match self {
            Self::Arm => b"arm",
            Self::Arm64 => b"arm64",
            Self::X86 => b"x86",
            Self::X86_64 => b"x86_64",
        }
    }
}

/// Which build of kirizuku this is. Only a debug build gives the server a debugger port: it is a listening socket,
/// which a release has no business offering.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Build {
    Release,
    /// With the device's API level, which picks how ART takes the debugger.
    Debug {
        api_level: Option<u32>,
    },
}

/// One argument of `app_process`'s command line: a prefix and a path, with room for any path that fits [`Path`].
type Arg = CText<{ PATH_MAX + 64 }>;

/// The most arguments there are: a dropped debug build's on API 28 and later, whose debugger takes two.
pub const MAX_ARGS: usize = 18;

/// The server's command line, built from typed parts: nothing is formatted, so nothing can be cut.
pub struct AppProcess {
    class_path: Arg,
    library_path: Arg,
    build: Build,
    powers: Powers,
}

/// The hidden APIs in every build. ART refuses them to a process not marked debuggable, and calling them is the
/// whole of what the server is for. The compiler filter goes back to speed with it, since a debuggable process
/// otherwise runs its code in the interpreter.
const DEBUGGABLE: [&CStr; 4] =
    [c"-Xcompiler-option", c"--debuggable", c"-Xcompiler-option", c"--compiler-filter=speed"];

const NICE_NAME: &CStr = c"--nice-name=shizuku_server";

/// Tells the server that root started it (`ServerConstants.STARTED_BY`), which its uid does not say after a drop.
const STARTED_BY_ROOT: &CStr = c"-Dkirizuku.started.by=root";

/// The shell user's domain is entered only by running a shell, which then becomes the program it is given.
const THROUGH_SHELL: [&CStr; 4] = [c"/system/bin/sh", c"-c", c"exec \"$@\"", c"sh"];

impl AppProcess {
    pub fn new(apk: &Path, abi: Abi, build: Build, powers: Powers) -> Self {
        let apk = apk.as_bytes();
        // A Path is under PATH_MAX bytes, and an Arg holds that and 64 more.
        let class_path = Arg::concat(&[b"-Djava.class.path=", apk]).expect("an Arg holds any Path");
        let library_path = Arg::concat(&[b"-Dshizuku.library.path=", dirname(apk), b"/lib/", abi.lib_dir()])
            .expect("an Arg holds any Path");
        Self { class_path, library_path, build, powers }
    }

    pub const fn powers(&self) -> Powers {
        self.powers
    }

    /// The command line in order: `app_process` and its arguments, behind a shell when root drops its powers.
    pub fn args(&self) -> ArgList<'_> {
        let mut list = ArgList { args: [c""; MAX_ARGS], len: 0 };
        if self.powers == Powers::DroppedToShell {
            for arg in THROUGH_SHELL {
                list.push(arg);
            }
        }
        list.push(APP_PROCESS);
        list.push(self.class_path.as_cstr());
        list.push(self.library_path.as_cstr());
        match self.powers {
            Powers::Shell => {}
            Powers::ShellFromRoot | Powers::Root | Powers::DroppedToShell => list.push(STARTED_BY_ROOT),
        }
        for arg in DEBUGGABLE {
            list.push(arg);
        }
        if let Build::Debug { api_level } = self.build {
            for arg in jdwp(api_level) {
                list.push(arg);
            }
        }
        list.push(c"/system/bin");
        list.push(NICE_NAME);
        list.push(SERVER_CLASS);
        if let Build::Debug { .. } = self.build {
            list.push(c"--debug");
        }
        list
    }
}

/// How ART takes a debugger, by API level; an unknown level gets the oldest form.
const fn jdwp(api_level: Option<u32>) -> &'static [&'static CStr] {
    match api_level {
        Some(30..) => &[c"-XjdwpProvider:adbconnection", c"-XjdwpOptions:suspend=n,server=y"],
        Some(28..) => &[c"-XjdwpProvider:internal", c"-XjdwpOptions:transport=dt_android_adb,suspend=n,server=y"],
        _ => &[c"-agentlib:jdwp=transport=dt_android_adb,suspend=n,server=y"],
    }
}

/// A command line in a fixed array; [`MAX_ARGS`] bounds it.
pub struct ArgList<'a> {
    args: [&'a CStr; MAX_ARGS],
    len: usize,
}

impl<'a> ArgList<'a> {
    fn push(&mut self, arg: &'a CStr) {
        assert!(self.len < MAX_ARGS, "app_process takes at most {MAX_ARGS} arguments");
        self.args[self.len] = arg;
        self.len += 1;
    }

    pub fn as_slice(&self) -> &[&'a CStr] {
        &self.args[..self.len]
    }
}

/// What `/proc/<pid>` says about a process.
pub struct ProcFiles<'a> {
    pub comm: &'a [u8],
    pub cmdline: &'a [u8],
    pub stat: &'a [u8],
}

/// Whether a process is a Shizuku server, started by any path, so a stale one can be cleaned up: by its `comm`,
/// any of its arguments, or the name in its `stat`.
pub fn is_old_server(proc: &ProcFiles<'_>) -> bool {
    let named = |name: &[u8]| name == SERVER_NAME || name == SERVER_COMM;
    let contains = |haystack: &[u8], needle: &[u8]| haystack.windows(needle.len()).any(|window| window == needle);
    let stat_name = proc
        .stat
        .iter()
        .position(|&b| b == b'(')
        .zip(proc.stat.iter().rposition(|&b| b == b')'))
        .filter(|(open, close)| open < close)
        .map(|(open, close)| &proc.stat[open + 1..close]);
    named(proc.comm.trim_ascii())
        || contains(proc.cmdline, SERVER_CLASS.to_bytes())
        || contains(proc.cmdline, SERVER_NAME)
        || stat_name.is_some_and(named)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn args(apk: &[u8], abi: Abi, build: Build) -> Vec<String> {
        args_with(apk, abi, build, Powers::Shell)
    }

    fn args_with(apk: &[u8], abi: Abi, build: Build, powers: Powers) -> Vec<String> {
        let apk = Path::concat(&[apk]).expect("fits");
        let process = AppProcess::new(&apk, abi, build, powers);
        process.args().as_slice().iter().map(|arg| arg.to_str().expect("UTF-8").to_owned()).collect()
    }

    const APK: &[u8] = b"/data/app/~~t/moe.shizuku.privileged.api-h/base.apk";

    #[test]
    fn a_release_build_has_no_debugger() {
        assert_eq!(
            args(APK, Abi::Arm64, Build::Release),
            [
                "/system/bin/app_process",
                "-Djava.class.path=/data/app/~~t/moe.shizuku.privileged.api-h/base.apk",
                "-Dshizuku.library.path=/data/app/~~t/moe.shizuku.privileged.api-h/lib/arm64",
                "-Xcompiler-option",
                "--debuggable",
                "-Xcompiler-option",
                "--compiler-filter=speed",
                "/system/bin",
                "--nice-name=shizuku_server",
                "rikka.shizuku.server.ShizukuService",
            ]
        );
    }

    #[test]
    fn a_debug_build_adds_the_debugger_for_its_api_level() {
        assert_eq!(
            args(APK, Abi::X86_64, Build::Debug { api_level: Some(36) }),
            [
                "/system/bin/app_process",
                "-Djava.class.path=/data/app/~~t/moe.shizuku.privileged.api-h/base.apk",
                "-Dshizuku.library.path=/data/app/~~t/moe.shizuku.privileged.api-h/lib/x86_64",
                "-Xcompiler-option",
                "--debuggable",
                "-Xcompiler-option",
                "--compiler-filter=speed",
                "-XjdwpProvider:adbconnection",
                "-XjdwpOptions:suspend=n,server=y",
                "/system/bin",
                "--nice-name=shizuku_server",
                "rikka.shizuku.server.ShizukuService",
                "--debug",
            ]
        );
        let older = args(APK, Abi::Arm, Build::Debug { api_level: Some(28) });
        assert_eq!(
            older[7..9],
            ["-XjdwpProvider:internal", "-XjdwpOptions:transport=dt_android_adb,suspend=n,server=y"]
        );
        let unknown = args(APK, Abi::X86, Build::Debug { api_level: None });
        assert_eq!(unknown[7], "-agentlib:jdwp=transport=dt_android_adb,suspend=n,server=y");
        assert_eq!(unknown[2], "-Dshizuku.library.path=/data/app/~~t/moe.shizuku.privileged.api-h/lib/x86");
    }

    #[test]
    fn a_server_that_root_started_is_told_so() {
        let built = args_with(APK, Abi::Arm64, Build::Release, Powers::Root);
        assert_eq!(built[0], "/system/bin/app_process");
        assert_eq!(built[3], "-Dkirizuku.started.by=root");
        assert_eq!(built.len(), 11);
    }

    #[test]
    fn a_dropped_server_starts_through_a_shell() {
        let built = args_with(APK, Abi::Arm64, Build::Debug { api_level: Some(36) }, Powers::DroppedToShell);
        assert_eq!(built[..5], ["/system/bin/sh", "-c", "exec \"$@\"", "sh", "/system/bin/app_process"]);
        assert_eq!(built[7], "-Dkirizuku.started.by=root");
        assert_eq!(built.len(), MAX_ARGS);
    }

    #[test]
    fn the_longest_path_still_fits_whole() {
        let apk = [b'a'; PATH_MAX - 1];
        let built = args(&apk, Abi::X86_64, Build::Debug { api_level: Some(36) });
        assert_eq!(built[1].len(), "-Djava.class.path=".len() + PATH_MAX - 1);
        assert_eq!(built[2], "-Dshizuku.library.path=./lib/x86_64");
    }

    #[test]
    fn old_servers_are_recognised_by_comm_cmdline_or_stat() {
        let server = |comm: &[u8], cmdline: &[u8], stat: &[u8]| is_old_server(&ProcFiles { comm, cmdline, stat });
        assert!(server(b"shizuku_server\n", b"", b""));
        assert!(server(b"shizuku_serve\n", b"", b""));
        assert!(server(b"app_process\n", b"app_process\0/system/bin\0rikka.shizuku.server.ShizukuService\0", b""));
        assert!(server(b"main\n", b"/system/bin/app_process\0--nice-name=shizuku_server\0", b""));
        assert!(server(b"", b"", b"1234 (shizuku_serve) S 1 1234"));
        assert!(!server(b"sh\n", b"sh\0-c\0libshizuku.so --apk=/data/app/x/base.apk\0", b"1 (sh) S 0"));
        assert!(!server(b"app_process\n", b"com.example\0", b"99 (ex) ample) S 1"));
    }
}
