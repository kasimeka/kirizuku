//! All `unsafe` in `kirilua` sits behind the safe wrappers in this module.
#![allow(unsafe_code, reason = "sole FFI boundary with Lua C shim, JNI, and libc")]

pub mod android;
pub mod lua_c;
