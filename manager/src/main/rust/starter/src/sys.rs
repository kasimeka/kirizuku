//! The starter's system calls, and C's `main`, which bionic's start-up code calls.
#![allow(unsafe_code, reason = "this module is the crate's only boundary with bionic")]

use core::ffi::{CStr, c_char, c_int};

use log::Errno;

use crate::identity::{DropStep, ROOT_UID, SHELL_CONTEXT, SHELL_GROUPS, SHELL_UID, shell_may_regain};
use crate::run::WatchEnd;
use crate::say::Stream;
use crate::server::MAX_ARGS;

#[unsafe(no_mangle)]
pub extern "C" fn main(count: c_int, values: *const *const c_char) -> c_int {
    let count = usize::try_from(count).unwrap_or(0);
    // SAFETY: the C runtime passes `count` pointers to C strings that live as long as the process.
    let arguments = (0..count).map(|index| unsafe { CStr::from_ptr(*values.add(index)) });
    crate::shell::run(arguments)
}

fn errno() -> Errno {
    // SAFETY: bionic's errno location is valid for the calling thread for its whole life.
    Errno(unsafe { *libc::__errno() })
}

fn check(result: c_int) -> Result<(), Errno> {
    if result == 0 { Ok(()) } else { Err(errno()) }
}

pub fn uid() -> u32 {
    // SAFETY: getuid has no preconditions.
    unsafe { libc::getuid() }
}

fn effective_uid() -> u32 {
    // SAFETY: geteuid has no preconditions.
    unsafe { libc::geteuid() }
}

/// Does `work` as the shell user, as far as files go: what it makes is the shell's, and a link that another process
/// of the shell's left in its folders leads root nowhere. None, with nothing done, when root cannot step aside.
pub fn as_shell<T>(work: impl FnOnce() -> T) -> Option<T> {
    if uid() != ROOT_UID {
        return Some(work());
    }
    // SAFETY: these calls have no memory preconditions, and the process has one thread.
    let stepped = unsafe { libc::setegid(SHELL_UID) == 0 && libc::seteuid(SHELL_UID) == 0 };
    let done = stepped.then(work);
    // SAFETY: as above; the real uid is still root's, so both are allowed.
    let back = unsafe { libc::seteuid(ROOT_UID) == 0 && libc::setegid(ROOT_UID) == 0 };
    assert!(back, "root comes back");
    done
}

/// Takes root's process out of the app that called `su`, so that ending the app does not end the server: out of its
/// process groups and its view of the storage, and as hard to kill as what adbd starts. Each is best effort: which of
/// them exist depends on the device and on the root manager, which may have done it already.
pub fn leave_app() {
    const GROUPS: [&CStr; 7] = [
        c"/sys/fs/cgroup/cgroup.procs",
        c"/acct/cgroup.procs",
        c"/dev/cg2_bpf/cgroup.procs",
        c"/dev/memcg/apps/cgroup.procs",
        c"/dev/cpuset/cgroup.procs",
        c"/dev/cpuctl/cgroup.procs",
        c"/dev/blkio/cgroup.procs",
    ];
    for group in GROUPS {
        // 0 is the process that writes it.
        let _ = write_file(group, b"0");
    }
    let _ = write_file(c"/proc/self/oom_score_adj", b"-1000");
    // SAFETY: the path is a C string.
    let init = unsafe { libc::open(c"/proc/1/ns/mnt".as_ptr(), libc::O_RDONLY | libc::O_CLOEXEC) };
    if init >= 0 {
        let init = Fd(init);
        // SAFETY: `init.0` is an open descriptor.
        unsafe { libc::setns(init.0, libc::CLONE_NEWNS) };
    }
}

fn write_file(path: &CStr, bytes: &[u8]) -> Result<(), Errno> {
    // SAFETY: `path` is a C string.
    let fd = unsafe { libc::open(path.as_ptr(), libc::O_WRONLY | libc::O_CLOEXEC) };
    if fd < 0 { Err(errno()) } else { Fd(fd).write_all(bytes) }
}

/// Has `KernelSU` refuse this process, and all that it starts, a way back to root: its `su` goes by the app that started
/// the server, whatever user that became. None when the kernel has no `KernelSU` to ask, else whether it agreed, which one
/// older than its version 3 does not. `run-as` keeps working.
pub fn give_up_kernelsu() -> Option<bool> {
    /// `KSU_INSTALL_MAGIC1` and `2` of `KernelSU`'s `uapi/supercall.h`. Any other kernel refuses a reboot it does not
    /// know the first number of.
    const MAGIC: [libc::c_ulong; 2] = [0xDEAD_BEEF, 0xCAFE_BABE];
    /// `KSU_IOCTL_DISABLE_ESCAPE_TO_ROOT`, which is `_IO('K', 21)`.
    const DISABLE_ESCAPE_TO_ROOT: c_int = 0x4B15;
    let mut driver: c_int = -1;
    // SAFETY: KernelSU writes one descriptor to `driver`, and no other kernel writes anything.
    unsafe { libc::syscall(libc::SYS_reboot, MAGIC[0], MAGIC[1], 0 as libc::c_ulong, &raw mut driver) };
    if driver < 0 {
        return None;
    }
    let driver = Fd(driver);
    // SAFETY: `driver.0` is an open descriptor, and the request takes no memory.
    Some(unsafe { libc::ioctl(driver.0, DISABLE_ESCAPE_TO_ROOT, 0) } == 0)
}

/// Takes one step from root to the shell user.
pub fn take_drop_step(step: DropStep) -> Result<(), Errno> {
    match step {
        DropStep::Context => write_file(c"/proc/self/attr/exec", SHELL_CONTEXT),
        DropStep::BoundingSet => drop_bounding_set(),
        // SAFETY: the call reads `SHELL_GROUPS.len()` group ids from `SHELL_GROUPS`.
        DropStep::Groups => check(unsafe { libc::setgroups(SHELL_GROUPS.len(), SHELL_GROUPS.as_ptr()) }),
        // SAFETY: setresgid has no memory preconditions.
        DropStep::Gid => check(unsafe { libc::setresgid(SHELL_UID, SHELL_UID, SHELL_UID) }),
        // SAFETY: setresuid has no memory preconditions.
        DropStep::Uid => check(unsafe { libc::setresuid(SHELL_UID, SHELL_UID, SHELL_UID) }),
        DropStep::Capabilities => clear_capabilities(),
    }
}

fn drop_bounding_set() -> Result<(), Errno> {
    for capability in 0..64 {
        // SAFETY: prctl's bounding-set calls take a number and touch no memory.
        if unsafe { libc::prctl(libc::PR_CAPBSET_READ, capability, 0, 0, 0) } < 0 {
            // Past the last capability this kernel knows.
            break;
        }
        if !shell_may_regain(capability) {
            // SAFETY: as above.
            check(unsafe { libc::prctl(libc::PR_CAPBSET_DROP, capability, 0, 0, 0) })?;
        }
    }
    Ok(())
}

fn clear_capabilities() -> Result<(), Errno> {
    /// `_LINUX_CAPABILITY_VERSION_3`, whose sets are two of [`Sets`].
    const VERSION_3: u32 = 0x2008_0522;
    #[repr(C)]
    struct Header {
        version: u32,
        pid: c_int,
    }
    #[repr(C)]
    struct Sets {
        effective: u32,
        permitted: u32,
        inheritable: u32,
    }
    let mut header = Header { version: VERSION_3, pid: 0 };
    let none = [const { Sets { effective: 0, permitted: 0, inheritable: 0 } }; 2];
    // SAFETY: version 3 takes a header and two sets, laid out as the kernel's; it writes only to the header.
    let result = unsafe { libc::syscall(libc::SYS_capset, &raw mut header, none.as_ptr()) };
    if result == 0 { Ok(()) } else { Err(errno()) }
}

pub fn pid() -> i32 {
    // SAFETY: getpid has no preconditions.
    unsafe { libc::getpid() }
}

pub fn readlink<'a>(path: &CStr, buf: &'a mut [u8]) -> Result<&'a [u8], Errno> {
    // One byte is left for the NUL a later C string needs.
    // SAFETY: the call writes at most `buf.len() - 1` bytes into `buf`.
    let len = unsafe { libc::readlink(path.as_ptr(), buf.as_mut_ptr().cast(), buf.len() - 1) };
    usize::try_from(len).map(|len| &buf[..len]).map_err(|_| errno())
}

pub fn access(path: &CStr) -> Result<(), Errno> {
    // SAFETY: `path` is a C string.
    check(unsafe { libc::access(path.as_ptr(), libc::R_OK) })
}

pub fn mkdir(path: &CStr) -> Result<(), Errno> {
    // SAFETY: `path` is a C string.
    check(unsafe { libc::mkdir(path.as_ptr(), 0o775) })
}

/// libc's own words for an errno, for the lines a person reads.
pub fn strerror(errno: Errno) -> &'static CStr {
    // SAFETY: bionic returns a pointer to a static message for every errno, or to a thread-local buffer for an
    // unknown one, which nothing here overwrites before the line using it is written.
    unsafe { CStr::from_ptr(libc::strerror(errno.0)) }
}

#[allow(clippy::unnecessary_fallible_conversions, reason = "time_t and long are 32 bits on the 32-bit ABIs")]
pub fn sleep_ms(ms: u32) {
    let time = libc::timespec {
        tv_sec: libc::time_t::try_from(ms / 1000).unwrap_or(libc::time_t::MAX),
        tv_nsec: libc::c_long::try_from((ms % 1000) * 1_000_000).expect("under a second's nanoseconds"),
    };
    // SAFETY: `time` is a valid timespec; an interrupted sleep is only a shorter wait.
    unsafe { libc::nanosleep(&raw const time, core::ptr::null_mut()) };
}

/// An open file, closed when dropped.
pub struct Fd(c_int);

impl Drop for Fd {
    fn drop(&mut self) {
        // SAFETY: this value owns the descriptor, so nothing else closes or uses it.
        unsafe { libc::close(self.0) };
    }
}

impl Fd {
    pub fn write_all(&self, bytes: &[u8]) -> Result<(), Errno> {
        write_all(self.0, bytes)
    }

    /// Everything until end of file, or until `buf` is full.
    pub fn read_all<'a>(&self, buf: &'a mut [u8]) -> &'a [u8] {
        let mut filled = 0;
        while filled < buf.len() {
            // SAFETY: the call writes at most `buf.len() - filled` bytes, all inside `buf`.
            let read = unsafe { libc::read(self.0, buf[filled..].as_mut_ptr().cast(), buf.len() - filled) };
            match usize::try_from(read) {
                Ok(0) => break,
                Ok(read) => filled += read,
                Err(_) if errno() == Errno(libc::EINTR) => {}
                Err(_) => break,
            }
        }
        &buf[..filled]
    }
}

fn write_all(fd: c_int, mut bytes: &[u8]) -> Result<(), Errno> {
    while !bytes.is_empty() {
        // SAFETY: the call reads at most `bytes.len()` bytes from `bytes`.
        let written = unsafe { libc::write(fd, bytes.as_ptr().cast(), bytes.len()) };
        match usize::try_from(written) {
            Ok(written) => bytes = &bytes[written..],
            Err(_) if errno() == Errno(libc::EINTR) => {}
            Err(_) => return Err(errno()),
        }
    }
    Ok(())
}

pub fn write_stdio(stream: Stream, bytes: &[u8]) {
    let fd = match stream {
        Stream::Stdout => libc::STDOUT_FILENO,
        Stream::Stderr => libc::STDERR_FILENO,
    };
    let _ = write_all(fd, bytes);
}

/// The plain starter log, appended to, or started over once it has passed `max_bytes`.
pub fn open_log(path: &CStr, max_bytes: u64) -> Option<Fd> {
    // SAFETY: an all-zero stat is a valid value for stat to overwrite.
    let mut stat: libc::stat = unsafe { core::mem::zeroed() };
    // SAFETY: `path` is a C string and `stat` a stat the call may write.
    let size = (unsafe { libc::stat(path.as_ptr(), &raw mut stat) } == 0).then_some(stat.st_size);
    let full = size.is_some_and(|size| u64::try_from(size).unwrap_or(0) > max_bytes);
    let keep = if full { libc::O_TRUNC } else { libc::O_APPEND };
    // SAFETY: `path` is a C string; the mode is fopen's, which the C++ starter used.
    let fd = unsafe { libc::open(path.as_ptr(), libc::O_WRONLY | libc::O_CREAT | libc::O_CLOEXEC | keep, 0o666) };
    (fd >= 0).then_some(Fd(fd))
}

/// Acquires an exclusive non-blocking `flock` on `path` (`0600`, `O_CLOEXEC`, `O_NOFOLLOW`) after verifying
/// regular-file type and ownership so concurrent starter invocations cannot race or follow symlinks.
/// Returns `Ok(None)` when another starter already holds the lock.
pub fn try_lock_exclusive(path: &CStr) -> Result<Option<Fd>, Errno> {
    // SAFETY: `path` is a C string; `O_CLOEXEC` keeps the lock out of the forked server and `O_NOFOLLOW` refuses symlinks.
    let fd =
        unsafe { libc::open(path.as_ptr(), libc::O_RDWR | libc::O_CREAT | libc::O_CLOEXEC | libc::O_NOFOLLOW, 0o600) };
    if fd < 0 {
        return Err(errno());
    }
    let file = Fd(fd);
    // SAFETY: an all-zero stat is a valid value for fstat to overwrite.
    let mut stat: libc::stat = unsafe { core::mem::zeroed() };
    // SAFETY: `file.0` is an open descriptor owned by `file` and `stat` is writable.
    check(unsafe { libc::fstat(file.0, &raw mut stat) })?;
    #[allow(
        clippy::useless_conversion,
        reason = "mode_t is u16 on 32-bit Android, u32 on 64-bit; st_mode is u32 on both"
    )]
    let (format_mask, regular) = (u32::from(libc::S_IFMT), u32::from(libc::S_IFREG));
    if (stat.st_mode & format_mask) != regular || stat.st_uid != effective_uid() {
        return Err(Errno(libc::EPERM));
    }
    // SAFETY: `file.0` is an open descriptor owned by `file`.
    check(unsafe { libc::fchmod(file.0, 0o600) })?;
    // SAFETY: `file.0` is an open descriptor owned by `file`.
    if unsafe { libc::flock(file.0, libc::LOCK_EX | libc::LOCK_NB) } == 0 {
        return Ok(Some(file));
    }
    let err = errno();
    if err == Errno(libc::EWOULDBLOCK) || err == Errno(libc::EAGAIN) { Ok(None) } else { Err(err) }
}

/// Up to `buf.len()` bytes of a file under `dir`; nothing when it cannot be read.
pub fn read_at<'a>(dir: &Fd, name: &CStr, buf: &'a mut [u8]) -> &'a [u8] {
    // SAFETY: `name` is a C string and `dir` an open directory.
    let fd = unsafe { libc::openat(dir.0, name.as_ptr(), libc::O_RDONLY | libc::O_CLOEXEC) };
    if fd < 0 {
        return &[];
    }
    Fd(fd).read_all(buf)
}

/// Calls `visit` with every process's pid and its `/proc/<pid>` directory.
pub fn for_each_process(mut visit: impl FnMut(i32, &Fd)) {
    // SAFETY: the path is a C string.
    let proc = unsafe { libc::opendir(c"/proc".as_ptr()) };
    if proc.is_null() {
        return;
    }
    loop {
        // SAFETY: `proc` is an open directory stream, used by this thread alone.
        let entry = unsafe { libc::readdir(proc) };
        if entry.is_null() {
            break;
        }
        // SAFETY: readdir returned an entry that stays valid until the next readdir on the stream.
        let entry = unsafe { &*entry };
        if entry.d_type != libc::DT_DIR {
            continue;
        }
        // SAFETY: d_name is a NUL-terminated name inside the entry.
        let name = unsafe { CStr::from_ptr(entry.d_name.as_ptr()) };
        let Some(pid) = pid_of(name.to_bytes()) else { continue };
        // SAFETY: `proc` is open, and `name` is one of its entries.
        let dir = unsafe {
            libc::openat(libc::dirfd(proc), name.as_ptr(), libc::O_RDONLY | libc::O_DIRECTORY | libc::O_CLOEXEC)
        };
        if dir >= 0 {
            visit(pid, &Fd(dir));
        }
    }
    // SAFETY: `proc` is open and closed only here.
    unsafe { libc::closedir(proc) };
}

fn pid_of(name: &[u8]) -> Option<i32> {
    if name.is_empty() || !name.iter().all(u8::is_ascii_digit) {
        return None;
    }
    core::str::from_utf8(name).ok()?.parse().ok()
}

pub fn kill(pid: i32) -> Result<(), Errno> {
    // SAFETY: kill has no memory preconditions.
    check(unsafe { libc::kill(pid, libc::SIGKILL) })
}

/// A pipe whose ends close themselves on `exec`: the read end, then the write end.
pub fn pipe() -> Result<(Fd, Fd), Errno> {
    let mut fds = [0; 2];
    // SAFETY: `fds` has room for the two descriptors.
    check(unsafe { libc::pipe2(fds.as_mut_ptr(), libc::O_CLOEXEC) })?;
    Ok((Fd(fds[0]), Fd(fds[1])))
}

pub enum Forked {
    Child,
    Parent(i32),
}

pub fn fork() -> Result<Forked, Errno> {
    // SAFETY: the starter is single-threaded, so the child can go on calling anything.
    match unsafe { libc::fork() } {
        -1 => Err(errno()),
        0 => Ok(Forked::Child),
        pid => Ok(Forked::Parent(pid)),
    }
}

/// Makes the child its own session in `/`, with nothing on its standard streams.
pub fn detach() {
    // SAFETY: none of these calls has memory preconditions beyond its C string arguments.
    unsafe {
        libc::setsid();
        libc::chdir(c"/".as_ptr());
        let null = libc::open(c"/dev/null".as_ptr(), libc::O_RDWR);
        if null != -1 {
            libc::dup2(null, libc::STDIN_FILENO);
            libc::dup2(null, libc::STDOUT_FILENO);
            libc::dup2(null, libc::STDERR_FILENO);
            if null > libc::STDERR_FILENO {
                libc::close(null);
            }
        }
    }
}

/// adbd has none, so what its shells create has the mode that they ask for.
pub fn clear_umask() {
    // SAFETY: umask has no memory preconditions.
    unsafe { libc::umask(0) };
}

pub fn setenv(name: &CStr, value: &CStr) -> Result<(), Errno> {
    // SAFETY: both are C strings, and the process is single-threaded, so nothing reads the environment meanwhile.
    check(unsafe { libc::setenv(name.as_ptr(), value.as_ptr(), 1) })
}

/// Whether this process is killed once the thread that started it ends. False when that could not be set, or when the
/// parent has ended already.
pub fn end_with_parent(ends: bool) -> bool {
    const INIT: c_int = 1;
    let signal = if ends { libc::SIGKILL } else { 0 };
    // SAFETY: both calls take and return numbers.
    unsafe { libc::prctl(libc::PR_SET_PDEATHSIG, signal, 0, 0, 0) == 0 && libc::getppid() != INIT }
}

/// Sleeps until the property `name` has a value.
pub fn wait_for_property(name: &CStr) {
    unsafe extern "C" {
        /// With no property, waits for a change of any: one that was never set is nothing to wait for.
        fn __system_property_wait(
            property: *const libc::c_void,
            old_serial: u32,
            new_serial: *mut u32,
            timeout: *const libc::timespec,
        ) -> bool;
    }
    let mut value = [0 as c_char; libc::PROP_VALUE_MAX as usize];
    let mut serial = 0;
    // SAFETY: `name` is a C string, and `value` has the room that the call may write.
    while unsafe { libc::__system_property_get(name.as_ptr(), value.as_mut_ptr()) } == 0 {
        // The first wait returns at once, as no serial is 0, so a value set since the look above is not missed.
        // SAFETY: `serial` is a number the call may write, and the two nulls are allowed.
        unsafe { __system_property_wait(core::ptr::null(), serial, &raw mut serial, core::ptr::null()) };
    }
}

/// Replaces this process with `args[0]`, or returns why it could not.
pub fn execvp(args: &[&CStr]) -> Errno {
    assert!(!args.is_empty() && args.len() <= MAX_ARGS);
    let mut pointers = [core::ptr::null(); MAX_ARGS + 1];
    for (slot, arg) in pointers.iter_mut().zip(args) {
        *slot = arg.as_ptr();
    }
    // SAFETY: `pointers` holds C strings that outlive the call, then the null that ends it.
    unsafe { libc::execvp(pointers[0], pointers.as_ptr()) };
    errno()
}

/// How `pid` ended, or none while it still runs.
pub fn try_wait(pid: i32) -> Option<WatchEnd> {
    let mut status = 0;
    // SAFETY: `status` is an int the call may write.
    if unsafe { libc::waitpid(pid, &raw mut status, libc::WNOHANG) } != pid {
        return None;
    }
    Some(if libc::WIFSIGNALED(status) {
        WatchEnd::Signalled(libc::WTERMSIG(status))
    } else {
        WatchEnd::Exited(libc::WEXITSTATUS(status))
    })
}

pub fn exit(code: i32) -> ! {
    // SAFETY: exit has no preconditions.
    unsafe { libc::exit(code) }
}

/// Ends the forked child without the parent's exit handlers.
pub fn exit_child(code: i32) -> ! {
    // SAFETY: _exit has no preconditions.
    unsafe { libc::_exit(code) }
}

pub fn abort() -> ! {
    // SAFETY: abort has no preconditions.
    unsafe { libc::abort() }
}

#[cfg(test)]
mod tests {
    use std::ffi::CString;

    use super::try_lock_exclusive;

    #[test]
    fn try_lock_exclusive_blocks_second_holder_until_dropped() {
        let path = std::env::temp_dir().join(format!("kirizuku-starter-lock-test-{}.lock", std::process::id()));
        let c_path = CString::new(path.to_str().expect("utf-8 temp path")).expect("no interior nul");

        let first = try_lock_exclusive(&c_path).expect("first lock call succeeds");
        assert!(first.is_some(), "first holder acquires exclusive lock");

        let second = try_lock_exclusive(&c_path).expect("second lock call succeeds");
        assert!(second.is_none(), "second holder sees EWOULDBLOCK");

        drop(first);

        let third = try_lock_exclusive(&c_path).expect("third lock call succeeds");
        assert!(third.is_some(), "lock is re-acquirable after drop");
        drop(third);
        let _ = std::fs::remove_file(path);
    }
}
