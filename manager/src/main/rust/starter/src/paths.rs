use core::ffi::CStr;

use crate::text::CText;

/// Linux's `PATH_MAX`, the terminating NUL included.
pub const PATH_MAX: usize = 4096;

/// A path that a system call can take as it is.
pub type Path = CText<PATH_MAX>;

/// The arguments the starter reads: only `--apk=<path>`, the last one winning. An empty one counts as none.
pub fn apk_argument<'a>(args: impl Iterator<Item = &'a CStr>) -> Option<&'a CStr> {
    args.filter_map(|arg| CStr::from_bytes_with_nul(arg.to_bytes_with_nul().strip_prefix(b"--apk=")?).ok())
        .last()
        .filter(|path| !path.is_empty())
}

/// Whether root's server is to run without root's powers, which `--drop` asks for.
pub fn drop_argument<'a>(mut args: impl Iterator<Item = &'a CStr>) -> bool {
    args.any(|arg| arg == c"--drop")
}

/// The manager's package name, from a path inside its own directories: an APK (`/data/app/<id>/base.apk`) or this
/// executable (`/data/app/<id>/lib/arm64/libshizuku.so`). The directory is `<package>-<hash>`, and a package name
/// cannot contain a dash, so the first one ends it. Android 11 and later put each install one level further down,
/// in `/data/app/~~<token>/<package>-<hash>/`.
pub fn package_from_path(path: &[u8]) -> Option<&[u8]> {
    const APPS: &[u8] = b"/data/app/";
    let at = path.windows(APPS.len()).position(|window| window == APPS)? + APPS.len();
    let mut rest = &path[at..];
    if rest.starts_with(b"~~") {
        let level = rest.iter().position(|&b| b == b'/')?;
        rest = &rest[level + 1..];
    }
    let dir = rest.split(|&b| b == b'/').next()?;
    let package = dir.split(|&b| b == b'-').next()?;
    (!package.is_empty()).then_some(package)
}

/// The base APK beside this executable, whose path has `/lib/<abi>/` in it.
pub fn apk_from_exe(exe: &[u8]) -> Option<Path> {
    const LIB: &[u8] = b"/lib/";
    let at = exe.windows(LIB.len()).position(|window| window == LIB)?;
    Path::concat(&[&exe[..at], b"/base.apk"])
}

/// POSIX `dirname` for the paths the starter sees: the path without its last component.
pub fn dirname(path: &[u8]) -> &[u8] {
    let trimmed = trim_slashes(path);
    if trimmed.is_empty() {
        return if path.is_empty() { b"." } else { b"/" };
    }
    match trimmed.iter().rposition(|&b| b == b'/') {
        None => b".",
        Some(at) => match trim_slashes(&trimmed[..at]) {
            [] => b"/",
            parent => parent,
        },
    }
}

fn trim_slashes(path: &[u8]) -> &[u8] {
    let end = path.iter().rposition(|&b| b != b'/').map_or(0, |at| at + 1);
    &path[..end]
}

/// Where the plain starter log goes: the manager's external files directory, else its media directory, which the
/// storage layer and `SELinux` deny less often. Every directory is made first, since the app only makes them on first
/// use.
pub struct LogPlan {
    pub dirs: [Path; 3],
    pub candidates: [Path; 2],
}

impl LogPlan {
    pub fn new(package: &[u8]) -> Option<Self> {
        const DATA: &[u8] = b"/storage/emulated/0/Android/data/";
        const MEDIA: &[u8] = b"/storage/emulated/0/Android/media/";
        Some(Self {
            dirs: [
                Path::concat(&[DATA, package])?,
                Path::concat(&[DATA, package, b"/files"])?,
                Path::concat(&[MEDIA, package])?,
            ],
            candidates: [
                Path::concat(&[DATA, package, b"/files/starter.log"])?,
                Path::concat(&[MEDIA, package, b"/starter.log"])?,
            ],
        })
    }

    /// The directory a failure to open any candidate names.
    pub const fn files_dir(&self) -> &Path {
        &self.dirs[1]
    }
}

/// How large the plain log may grow before it is started over.
pub const LOG_MAX_BYTES: u64 = 256 * 1024;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_apk_argument_is_found_with_or_without_it() {
        let args = [c"/data/app/x/lib/arm64/libshizuku.so", c"--apk=/data/app/x/base.apk"];
        assert_eq!(apk_argument(args.into_iter()), Some(c"/data/app/x/base.apk"));
        assert_eq!(apk_argument([c"libshizuku.so"].into_iter()), None);
        assert_eq!(apk_argument([c"--apk="].into_iter()), None);
        assert_eq!(apk_argument([c"--apk=/a", c"--apk=/b"].into_iter()), Some(c"/b"));
    }

    #[test]
    fn root_drops_its_powers_only_when_told() {
        assert!(drop_argument([c"libshizuku.so", c"--apk=/a", c"--drop"].into_iter()));
        assert!(!drop_argument([c"libshizuku.so", c"--apk=--drop", c"--dropped"].into_iter()));
    }

    #[test]
    fn the_package_comes_from_the_install_directory() {
        let package = package_from_path;
        assert_eq!(
            package(b"/data/app/moe.shizuku.privileged.api-1A2b/lib/arm64/libshizuku.so"),
            Some(&b"moe.shizuku.privileged.api"[..])
        );
        assert_eq!(
            package(b"/data/app/~~Zx9_aQ==/moe.shizuku.privileged.api-Qw3r/base.apk"),
            Some(&b"moe.shizuku.privileged.api"[..])
        );
        assert_eq!(package(b"/data/local/tmp/kirizuku"), None);
        assert_eq!(package(b"/data/app/nodash/base.apk"), Some(&b"nodash"[..]));
        assert_eq!(package(b"/data/app/~~token"), None);
        assert_eq!(package(b"/data/app/"), None);
    }

    #[test]
    fn the_apk_sits_beside_the_lib_directory() {
        let apk = apk_from_exe(b"/data/app/~~t/p-h/lib/arm64/libshizuku.so").expect("an apk");
        assert_eq!(apk.as_bytes(), b"/data/app/~~t/p-h/base.apk");
        assert!(apk_from_exe(b"/data/local/tmp/kirizuku").is_none());
    }

    #[test]
    fn dirname_as_posix_has_it() {
        assert_eq!(dirname(b"/data/app/p-h/base.apk"), b"/data/app/p-h");
        assert_eq!(dirname(b"/data/app/p-h/"), b"/data/app");
        assert_eq!(dirname(b"/base.apk"), b"/");
        assert_eq!(dirname(b"base.apk"), b".");
        assert_eq!(dirname(b"//a//b"), b"//a");
        assert_eq!(dirname(b"/"), b"/");
        assert_eq!(dirname(b""), b".");
    }

    #[test]
    fn the_log_candidates_in_order() {
        let plan = LogPlan::new(b"moe.shizuku.privileged.api").expect("fits");
        let text = |path: &Path| core::str::from_utf8(path.as_bytes()).expect("UTF-8").to_owned();
        assert_eq!(
            plan.dirs.iter().map(text).collect::<Vec<_>>(),
            [
                "/storage/emulated/0/Android/data/moe.shizuku.privileged.api",
                "/storage/emulated/0/Android/data/moe.shizuku.privileged.api/files",
                "/storage/emulated/0/Android/media/moe.shizuku.privileged.api",
            ]
        );
        assert_eq!(
            plan.candidates.iter().map(text).collect::<Vec<_>>(),
            [
                "/storage/emulated/0/Android/data/moe.shizuku.privileged.api/files/starter.log",
                "/storage/emulated/0/Android/media/moe.shizuku.privileged.api/starter.log",
            ]
        );
        assert_eq!(text(plan.files_dir()), "/storage/emulated/0/Android/data/moe.shizuku.privileged.api/files");
    }
}
