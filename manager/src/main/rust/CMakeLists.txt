cmake_minimum_required(VERSION 3.22.1)
project(shizuku LANGUAGES C)

# The native code is this directory's Rust workspace: Corrosion runs cargo for this ABI with the workspace's own
# .cargo/config.toml and profiles, and each crate's static library is linked into the file the app loads or runs. AGP
# packages only CMake's own targets, so those are executables and libraries of an empty C file each.
# From the dev shell (Corrosion_ROOT), which is the host's, so the NDK's re-rooting of package searches is off for it.
find_package(Corrosion REQUIRED NO_CMAKE_FIND_ROOT_PATH)
corrosion_import_crate(MANIFEST_PATH Cargo.toml CRATES lua pairing starter LOCKED NO_STD)
# The version is written by Gradle (writeNativeVersion) into a generated file rather than passed as -D arguments
# on CMake's command line, so AGP's .cxx/<hash> cache (Rust crates + BoringSSL) survives commits and version bumps.
set(KIRIZUKU_VERSION_FILE "${CMAKE_CURRENT_LIST_DIR}/../../../build/generated/nativeVersion/version.cmake")
if (NOT DEFINED KIRIZUKU_VERSION_NAME AND EXISTS "${KIRIZUKU_VERSION_FILE}")
    include("${KIRIZUKU_VERSION_FILE}")
endif ()
# The version goes into both crates' records.
corrosion_set_env_vars(starter
        "KIRIZUKU_VERSION_NAME=${KIRIZUKU_VERSION_NAME}" "KIRIZUKU_VERSION_CODE=${KIRIZUKU_VERSION_CODE}")
# Lua's build script compiles Lua 5.4.9 and the C shim with this ABI's NDK.
corrosion_set_env_vars(lua "ANDROID_NDK_ROOT=${ANDROID_NDK}")
# Pairing's build script builds BoringSSL with this ABI's NDK.
corrosion_set_env_vars(pairing
        "KIRIZUKU_VERSION_NAME=${KIRIZUKU_VERSION_NAME}" "KIRIZUKU_VERSION_CODE=${KIRIZUKU_VERSION_CODE}"
        "ANDROID_NDK_ROOT=${ANDROID_NDK}")
if (CMAKE_BUILD_TYPE STREQUAL "Debug")
    corrosion_set_features(starter FEATURES jdwp)
endif ()

# The starter, under the executable name the app and adb run; its main is the library's.
file(WRITE "${CMAKE_CURRENT_BINARY_DIR}/empty.c" "")
add_executable(libshizuku.so "${CMAKE_CURRENT_BINARY_DIR}/empty.c")
target_link_libraries(libshizuku.so PRIVATE starter log)
target_link_options(libshizuku.so PRIVATE -Wl,--gc-sections -Wl,--as-needed)

# Pairing's natives, libadb.so. JNI_OnLoad is the one symbol kept from the crate, and the only one exported
# (libadb.map); BoringSSL, linked into the crate, stays hidden inside.
set(ADB_EXPORTS "${CMAKE_CURRENT_LIST_DIR}/pairing/libadb.map")
add_library(adb SHARED "${CMAKE_CURRENT_BINARY_DIR}/empty.c")
set_target_properties(adb PROPERTIES LINK_DEPENDS "${ADB_EXPORTS}")
target_link_libraries(adb PRIVATE pairing log)
target_link_options(adb PRIVATE
        -Wl,--undefined=JNI_OnLoad
        "-Wl,--version-script=${ADB_EXPORTS}"
        -Wl,--gc-sections
        -Wl,--as-needed
)

# Sandboxed Lua 5.4.9 VM and TLV codec, libkirilua.so.
set(LUA_EXPORTS "${CMAKE_CURRENT_LIST_DIR}/lua/libkirilua.map")
add_library(kirilua SHARED "${CMAKE_CURRENT_BINARY_DIR}/empty.c")
set_target_properties(kirilua PROPERTIES LINK_DEPENDS "${LUA_EXPORTS}")
target_link_libraries(kirilua PRIVATE lua m log)
target_link_options(kirilua PRIVATE
        -Wl,--undefined=JNI_OnLoad
        "-Wl,--version-script=${LUA_EXPORTS}"
        -Wl,--gc-sections
        -Wl,--as-needed
)
