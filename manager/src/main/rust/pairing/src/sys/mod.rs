//! Pairing's boundaries, and all of the crate's `unsafe` but the natives table's promise that each function matches
//! its JNI signature: `BoringSSL` ([`crypto`]), and the JVM and bionic ([`android`]).
#![allow(unsafe_code, reason = "this module is the crate's only boundary with BoringSSL, the JVM and bionic")]

#[cfg(target_os = "android")]
pub mod android;
pub mod crypto;
