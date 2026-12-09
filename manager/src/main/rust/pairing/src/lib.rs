//! Wireless debugging pairing's natives, `libadb.so`: the SPAKE2 exchange and the AES-128-GCM cipher that
//! `AdbPairingClient.kt` pairs with, over `BoringSSL`'s own, the same code adbd runs. `JNI_OnLoad` registers them.
#![cfg_attr(not(test), no_std)]
#![cfg_attr(
    not(target_os = "android"),
    allow(dead_code, reason = "the host builds only the core, for its tests, without the natives that use it")
)]

mod failure;
#[cfg(target_os = "android")]
mod natives;
mod pairing;
mod record;
mod sys;

/// The one registration list: every class whose natives this library provides.
#[cfg(target_os = "android")]
const NATIVES: sys::android::Natives<6> = natives::NATIVES;

#[cfg(all(target_os = "android", not(test)))]
#[panic_handler]
fn panic(info: &core::panic::PanicInfo<'_>) -> ! {
    use core::sync::atomic::{AtomicBool, Ordering};
    static PANICKING: AtomicBool = AtomicBool::new(false);
    if !PANICKING.swap(true, Ordering::Relaxed) {
        let at = info.location().map(|at| record::PanicAt { file: at.file(), line: at.line() });
        record::report(&record::PairingNative::Panicked(at));
    }
    sys::android::abort()
}
