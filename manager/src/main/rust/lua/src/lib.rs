//! Sandboxed Lua 5.4.9 VM and TLV codec, `libkirilua.so`.
//! `JNI_OnLoad` registers `NativeLuaVm`'s native methods.
#![cfg_attr(not(test), no_std)]
#![cfg_attr(test, allow(dead_code, reason = "host unit tests exercise vm without JNI_OnLoad"))]

mod natives;
mod sys;
mod vm;

/// The one registration list: every native method this library provides.
#[cfg(not(test))]
const NATIVES: sys::android::Natives<5> = natives::NATIVES;

#[cfg(not(test))]
#[panic_handler]
fn panic(_info: &core::panic::PanicInfo<'_>) -> ! {
    sys::android::abort()
}
