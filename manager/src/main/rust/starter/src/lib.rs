//! The starter that `adb shell` or `su` runs to launch kirizuku's Shizuku server: it kills an old server, forks
//! `app_process` with the server's command line, watches its first seconds, and leaves one `starter_run` record. AGP's
//! `CMake` links this library into the `libshizuku.so` executable, whose `main` is [`sys`]'s.
#![cfg_attr(not(test), no_std)]
#![cfg_attr(
    not(target_os = "android"),
    allow(dead_code, reason = "the host builds only the core, for its tests, without the shell that uses all of it")
)]

mod child;
mod exit;
mod identity;
mod paths;
mod run;
mod say;
mod server;
#[cfg(target_os = "android")]
mod shell;
mod shutdown;
#[cfg(target_os = "android")]
mod sys;
mod text;
