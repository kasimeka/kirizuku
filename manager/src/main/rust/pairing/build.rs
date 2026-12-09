//! Builds `BoringSSL`'s `crypto` library from the pinned source the dev shell names (`BORINGSSL_SOURCE`, flake.nix),
//! with the NDK for an Android target and the host's compiler for the host tests, and links it in statically. Then
//! generates `core`-only bindings for the calls pairing makes, and nothing else.
#![allow(clippy::print_stdout, reason = "cargo reads a build script's directives from its stdout")]

use std::env;
use std::path::{Path, PathBuf};

use bindgen::callbacks::{IntKind, ParseCallbacks};

/// The app's `minSdk` (manager/build.gradle), which `BoringSSL` is compiled for.
const ANDROID_API: u32 = 30;

/// The headers pairing's calls are declared in.
const HEADERS: &str = "#include <openssl/aead.h>
#include <openssl/curve25519.h>
#include <openssl/digest.h>
#include <openssl/hkdf.h>
";

/// SPAKE2, HKDF with SHA-256, and the AES-128-GCM AEAD: the calls adbd's pairing makes, and all bound here.
const FUNCTIONS: &str = "SPAKE2_CTX_new|SPAKE2_CTX_free|SPAKE2_generate_msg|SPAKE2_process_msg|HKDF|EVP_sha256\
|EVP_aead_aes_128_gcm|EVP_AEAD_CTX_new|EVP_AEAD_CTX_free|EVP_AEAD_CTX_seal|EVP_AEAD_CTX_open|EVP_AEAD_nonce_length\
|EVP_AEAD_max_overhead";

/// The sizes the headers define: SPAKE2's, which size pairing's own buffers, and the AEAD's default tag.
const SIZES: &str = "SPAKE2_MAX_MSG_SIZE|SPAKE2_MAX_KEY_SIZE|EVP_AEAD_DEFAULT_TAG_LENGTH";

/// An Android target's NDK ABI and the NDK clang's target triple, by Rust's architecture name.
fn android_abi(arch: &str) -> (&'static str, &'static str) {
    match arch {
        "aarch64" => ("arm64-v8a", "aarch64-linux-android"),
        "arm" => ("armeabi-v7a", "armv7a-linux-androideabi"),
        "x86" => ("x86", "i686-linux-android"),
        "x86_64" => ("x86_64", "x86_64-linux-android"),
        other => panic!("no Android ABI for {other}"),
    }
}

/// Sizes as `usize`, the type every buffer and length takes.
#[derive(Debug)]
struct Sizes;

impl ParseCallbacks for Sizes {
    fn int_macro(&self, _name: &str, _value: i64) -> Option<IntKind> {
        Some(IntKind::Custom { name: "usize", is_signed: false })
    }
}

fn var(name: &str) -> String {
    env::var(name).unwrap_or_else(|_| panic!("{name} is not set"))
}

fn main() {
    println!("cargo::rerun-if-env-changed=BORINGSSL_SOURCE");
    println!("cargo::rerun-if-env-changed=ANDROID_NDK_ROOT");
    let source = PathBuf::from(var("BORINGSSL_SOURCE"));
    let android = (var("CARGO_CFG_TARGET_OS") == "android").then(|| {
        let (abi, triple) = android_abi(&var("CARGO_CFG_TARGET_ARCH"));
        (PathBuf::from(var("ANDROID_NDK_ROOT")), abi, triple)
    });

    let mut cmake = cmake::Config::new(&source);
    cmake
        .generator("Ninja")
        .build_target("crypto")
        // Speed first, as the Rust's own release profile.
        .profile(if var("OPT_LEVEL") == "0" { "Debug" } else { "Release" })
        .define("BUILD_TESTING", "OFF")
        .define("CMAKE_POSITION_INDEPENDENT_CODE", "ON");
    if let Some((ndk, abi, _)) = &android {
        cmake
            .define("CMAKE_TOOLCHAIN_FILE", ndk.join("build/cmake/android.toolchain.cmake"))
            .define("ANDROID_ABI", abi)
            .define("ANDROID_PLATFORM", format!("android-{ANDROID_API}"));
    }
    let built = cmake.build().join("build");
    println!("cargo::rustc-link-search=native={}", built.display());
    println!("cargo::rustc-link-lib=static=crypto");

    let bindings = android
        .as_ref()
        .map_or_else(bindgen::Builder::default, |(ndk, _, triple)| {
            bindgen::Builder::default()
                .detect_include_paths(false)
                .clang_arg(format!("--target={triple}{ANDROID_API}"))
                .clang_arg(format!("--sysroot={}", sysroot(ndk).display()))
        })
        .header_contents("pairing.h", HEADERS)
        .clang_arg(format!("-I{}", source.join("include").display()))
        .use_core()
        .allowlist_function(FUNCTIONS)
        .allowlist_var(SIZES)
        // Only ever passed in, so a Rust enum's closed set of values holds.
        .rustified_enum("spake2_role_t")
        // Only ever behind a pointer: its fields are BoringSSL's.
        .opaque_type("evp_aead_ctx_st")
        .layout_tests(false)
        .generate_comments(false)
        .parse_callbacks(Box::new(Sizes))
        .formatter(bindgen::Formatter::None)
        .generate()
        .expect("BoringSSL's headers bind");
    bindings.write_to_file(Path::new(&var("OUT_DIR")).join("boringssl.rs")).expect("the bindings written");
}

/// The NDK's sysroot, under its prebuilt toolchain for this machine; the NDK ships x86_64 hosts only.
fn sysroot(ndk: &Path) -> PathBuf {
    let host = if cfg!(target_os = "macos") { "darwin-x86_64" } else { "linux-x86_64" };
    ndk.join("toolchains/llvm/prebuilt").join(host).join("sysroot")
}
