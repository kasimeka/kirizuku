//! Builds vendored Lua 5.4.9 and the C sandbox/TLV shim via `CMake`, then generates `core`-only bindings.
#![allow(clippy::print_stdout, reason = "cargo reads a build script's directives from its stdout")]

use std::env;
use std::path::{Path, PathBuf};

const ANDROID_API: u32 = 30;

const FUNCTIONS: &str = "kiri_buf_empty|kiri_buf_reserve|kiri_buf_push|kiri_buf_free\
|kiri_vm_new|kiri_vm_destroy|kiri_vm_set_budget|kiri_vm_stats\
|kiri_vm_load_chunk|kiri_vm_call";

const TYPES: &str = "kiri_status_t|kiri_tlv_tag|kiri_buf_t|kiri_vm_stats_t|kiri_host_cb_t|kiri_vm_t";

const VARS: &str = "KIRI_TLV_.*|KIRI_HOOK_STEP";

fn android_abi(arch: &str) -> (&'static str, &'static str) {
    match arch {
        "aarch64" => ("arm64-v8a", "aarch64-linux-android"),
        "arm" => ("armeabi-v7a", "armv7a-linux-androideabi"),
        "x86" => ("x86", "i686-linux-android"),
        "x86_64" => ("x86_64", "x86_64-linux-android"),
        other => panic!("no Android ABI for {other}"),
    }
}

fn var(name: &str) -> String {
    env::var(name).unwrap_or_else(|_| panic!("{name} is not set"))
}

fn sysroot(ndk: &Path) -> PathBuf {
    let host = if cfg!(target_os = "macos") { "darwin-x86_64" } else { "linux-x86_64" };
    ndk.join("toolchains/llvm/prebuilt").join(host).join("sysroot")
}

fn main() {
    println!("cargo::rerun-if-env-changed=ANDROID_NDK_ROOT");
    println!("cargo::rerun-if-changed=CMakeLists.txt");
    println!("cargo::rerun-if-changed=cshim/kiri_lua_shim.h");
    println!("cargo::rerun-if-changed=cshim/kiri_lua_shim.c");

    let manifest = PathBuf::from(var("CARGO_MANIFEST_DIR"));
    let android = (var("CARGO_CFG_TARGET_OS") == "android").then(|| {
        let (abi, triple) = android_abi(&var("CARGO_CFG_TARGET_ARCH"));
        (PathBuf::from(var("ANDROID_NDK_ROOT")), abi, triple)
    });

    let mut cmake = cmake::Config::new(&manifest);
    cmake
        .generator("Ninja")
        .build_target("kirilua_c")
        .profile(if var("OPT_LEVEL") == "0" { "Debug" } else { "Release" })
        .define("CMAKE_POSITION_INDEPENDENT_CODE", "ON");
    if let Some((ndk, abi, _)) = &android {
        cmake
            .define("CMAKE_TOOLCHAIN_FILE", ndk.join("build/cmake/android.toolchain.cmake"))
            .define("ANDROID_ABI", abi)
            .define("ANDROID_PLATFORM", format!("android-{ANDROID_API}"));
    }
    let built = cmake.build().join("build");
    println!("cargo::rustc-link-search=native={}", built.display());
    println!("cargo::rustc-link-lib=static=kirilua_c");
    println!("cargo::rustc-link-lib=m");

    let header = manifest.join("cshim/kiri_lua_shim.h");
    let bindings = android
        .as_ref()
        .map_or_else(bindgen::Builder::default, |(ndk, _, triple)| {
            bindgen::Builder::default()
                .detect_include_paths(false)
                .clang_arg(format!("--target={triple}{ANDROID_API}"))
                .clang_arg(format!("--sysroot={}", sysroot(ndk).display()))
        })
        .header(header.to_string_lossy())
        .use_core()
        .allowlist_function(FUNCTIONS)
        .allowlist_type(TYPES)
        .allowlist_var(VARS)
        .rustified_enum("kiri_status")
        .rustified_enum("kiri_tlv_tag")
        .opaque_type("kiri_vm")
        .layout_tests(false)
        .generate_comments(false)
        .formatter(bindgen::Formatter::None)
        .generate()
        .expect("kiri_lua_shim.h binds");
    bindings.write_to_file(Path::new(&var("OUT_DIR")).join("kirilua.rs")).expect("bindings written");
}
