cmake_minimum_required(VERSION 3.22.1)

project("shizuku")

set(CMAKE_CXX_STANDARD 17)

add_compile_options(-Werror=format -fdata-sections -ffunction-sections -fno-exceptions -fno-rtti -fno-threadsafe-statics)

if (NOT CMAKE_BUILD_TYPE STREQUAL "Debug")
    message("Builing Release...")

    add_compile_options(-Os -flto -fvisibility=hidden -fvisibility-inlines-hidden)
else ()
    message("Builing Debug...")

    add_definitions(-DDEBUG)
endif ()

find_package(boringssl REQUIRED CONFIG)
find_package(cxx REQUIRED CONFIG)

# The starter, in Rust (../rust/starter): Corrosion runs cargo for this ABI, with the workspace's own .cargo/config.toml
# and profiles, and its static library is linked into an executable under the name the app and adb run.
# From the dev shell (Corrosion_ROOT), which is the host's, so the NDK's re-rooting of package searches is off for it.
find_package(Corrosion REQUIRED NO_CMAKE_FIND_ROOT_PATH)
corrosion_import_crate(MANIFEST_PATH ../rust/Cargo.toml CRATES starter LOCKED NO_STD)
corrosion_set_env_vars(starter
        "KIRIZUKU_VERSION_NAME=${KIRIZUKU_VERSION_NAME}" "KIRIZUKU_VERSION_CODE=${KIRIZUKU_VERSION_CODE}")
if (CMAKE_BUILD_TYPE STREQUAL "Debug")
    corrosion_set_features(starter FEATURES jdwp)
endif ()

# The executable's main is the library's; CMake wants a source for every executable, so it gets an empty one.
file(WRITE "${CMAKE_CURRENT_BINARY_DIR}/starter_main.c" "")
add_executable(libshizuku.so "${CMAKE_CURRENT_BINARY_DIR}/starter_main.c")
target_link_libraries(libshizuku.so PRIVATE starter log)
target_link_options(libshizuku.so PRIVATE -Wl,--gc-sections -Wl,--as-needed)

add_library(adb SHARED
        adb_pairing.cpp misc.cpp)

target_link_libraries(adb log boringssl::crypto_static cxx::cxx)

if (NOT CMAKE_BUILD_TYPE STREQUAL "Debug")
    # The C++'s own; the starter keeps its line tables in obj/, and AGP strips the APK's copy.
    target_link_options(adb PRIVATE -flto -Wl,--exclude-libs,ALL -Wl,--gc-sections -Wl,--strip-all)
    add_custom_command(TARGET adb POST_BUILD
            COMMAND ${CMAKE_STRIP} --remove-section=.comment "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}/libadb.so")
endif ()
