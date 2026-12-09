//! `PairingContext`'s natives, whose Java side is `AdbPairingClient.kt`: start a pairing from a role and password, read
//! this side's message, start the cipher from the other side's, encrypt, decrypt, and destroy. Java calls them under
//! one lock per pairing; the pairings share [`PAIRINGS`]' lock besides.

use core::ffi::c_void;

use jni_sys::{jboolean, jbyteArray, jclass, jlong, jobject};

use crate::failure::Failure;
use crate::pairing::{Handle, PASSWORD_MAX, PEER_INFO_MAX, Pairings, SEALED_MAX};
use crate::record::{PairingNative, report};
use crate::sys::android::{Env, Locked, Native, Natives};
use crate::sys::crypto::{MESSAGE_MAX, Role, Secret};

/// `PairingContext`, a private class in `AdbPairingClient.kt`.
#[expect(unsafe_code, reason = "the slice's own registration table, where each function meets its JNI signature")]
pub const NATIVES: Natives<6> = Natives {
    class: c"moe/shizuku/manager/adb/PairingContext",
    // SAFETY: each function below takes and returns what its signature names, after the env and the class or object.
    methods: unsafe {
        [
            Native::new(c"nativeConstructor", c"(Z[B)J", construct as *const c_void),
            Native::new(c"nativeMsg", c"(J)[B", message as *const c_void),
            Native::new(c"nativeInitCipher", c"(J[B)Z", start_cipher as *const c_void),
            Native::new(c"nativeEncrypt", c"(J[B)[B", encrypt as *const c_void),
            Native::new(c"nativeDecrypt", c"(J[B)[B", decrypt as *const c_void),
            Native::new(c"nativeDestroy", c"(J)V", destroy as *const c_void),
        ]
    },
};

static PAIRINGS: Locked<Pairings> = Locked::new(Pairings::new());

/// `result`'s value, or `none` once its failure is recorded.
fn reported<T>(result: Result<T, Failure>, none: T) -> T {
    result.unwrap_or_else(|failure| {
        report(&PairingNative::Failed(failure));
        none
    })
}

/// `bytes` as a new Java array, or null with the JVM's `OutOfMemoryError` pending.
fn array(env: &Env, bytes: &[u8]) -> jbyteArray {
    env.byte_array(bytes).unwrap_or_default()
}

fn handle(raw: jlong) -> Result<Handle, Failure> {
    Handle::of(raw).ok_or(Failure::NotRunning)
}

pub extern "system" fn construct(env: Env, _class: jclass, client: jboolean, password: jbyteArray) -> jlong {
    let role = if client { Role::Client } else { Role::Server };
    let mut secret = Secret::<PASSWORD_MAX>::new();
    let begun = secret
        .fill(|bytes| env.copy(password, bytes).ok_or(Failure::PasswordTooLong))
        .and_then(|()| PAIRINGS.with(|pairings| pairings.begin(role, secret.as_bytes())));
    reported(begun.map(Handle::raw), 0)
}

pub extern "system" fn message(env: Env, _this: jobject, raw: jlong) -> jbyteArray {
    let message = handle(raw).and_then(|handle| PAIRINGS.with(|pairings| pairings.message(handle)));
    reported(message.map(|message| array(&env, message.as_bytes())), core::ptr::null_mut())
}

pub extern "system" fn start_cipher(env: Env, _this: jobject, raw: jlong, theirs: jbyteArray) -> jboolean {
    let mut bytes = [0; MESSAGE_MAX];
    let started = env.copy(theirs, &mut bytes).ok_or(Failure::MessageTooLong).and_then(|len| {
        let handle = handle(raw)?;
        PAIRINGS.with(|pairings| pairings.start_cipher(handle, &bytes[..len]))
    });
    reported(started.map(|()| true), false)
}

/// [`Pairings::seal`] or [`Pairings::open`].
type Crypt = fn(&mut Pairings, Handle, &mut [u8; SEALED_MAX], usize) -> Result<usize, Failure>;

/// `input`, at most `room` bytes, through `crypt` in a buffer sized for either way.
fn crypt(env: &Env, raw: jlong, input: jbyteArray, room: usize, crypt: Crypt) -> jbyteArray {
    let mut buffer = [0; SEALED_MAX];
    let done = env.copy(input, &mut buffer[..room]).ok_or(Failure::InputTooLong).and_then(|len| {
        let handle = handle(raw)?;
        PAIRINGS.with(|pairings| crypt(pairings, handle, &mut buffer, len))
    });
    reported(done.map(|len| array(env, &buffer[..len])), core::ptr::null_mut())
}

pub extern "system" fn encrypt(env: Env, _this: jobject, raw: jlong, input: jbyteArray) -> jbyteArray {
    crypt(&env, raw, input, PEER_INFO_MAX, Pairings::seal)
}

pub extern "system" fn decrypt(env: Env, _this: jobject, raw: jlong, input: jbyteArray) -> jbyteArray {
    crypt(&env, raw, input, SEALED_MAX, Pairings::open)
}

pub extern "system" fn destroy(_env: Env, _this: jobject, raw: jlong) {
    reported(handle(raw).and_then(|handle| PAIRINGS.with(|pairings| pairings.end(handle))), ());
}
