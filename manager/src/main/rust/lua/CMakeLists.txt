cmake_minimum_required(VERSION 3.22.1)
project(kirilua_c C)

set(LUA_SRC_DIR "${CMAKE_CURRENT_LIST_DIR}/vendor/lua-5.4.9/src")
set(SHIM_DIR "${CMAKE_CURRENT_LIST_DIR}/cshim")

set(LUA_SOURCES
    "${LUA_SRC_DIR}/lapi.c"
    "${LUA_SRC_DIR}/lauxlib.c"
    "${LUA_SRC_DIR}/lbaselib.c"
    "${LUA_SRC_DIR}/lcode.c"
    "${LUA_SRC_DIR}/lcorolib.c"
    "${LUA_SRC_DIR}/lctype.c"
    "${LUA_SRC_DIR}/ldebug.c"
    "${LUA_SRC_DIR}/ldo.c"
    "${LUA_SRC_DIR}/ldump.c"
    "${LUA_SRC_DIR}/lfunc.c"
    "${LUA_SRC_DIR}/lgc.c"
    "${LUA_SRC_DIR}/llex.c"
    "${LUA_SRC_DIR}/lmathlib.c"
    "${LUA_SRC_DIR}/lmem.c"
    "${LUA_SRC_DIR}/lobject.c"
    "${LUA_SRC_DIR}/lopcodes.c"
    "${LUA_SRC_DIR}/lparser.c"
    "${LUA_SRC_DIR}/lstate.c"
    "${LUA_SRC_DIR}/lstring.c"
    "${LUA_SRC_DIR}/lstrlib.c"
    "${LUA_SRC_DIR}/ltable.c"
    "${LUA_SRC_DIR}/ltablib.c"
    "${LUA_SRC_DIR}/ltm.c"
    "${LUA_SRC_DIR}/lundump.c"
    "${LUA_SRC_DIR}/lutf8lib.c"
    "${LUA_SRC_DIR}/lvm.c"
    "${LUA_SRC_DIR}/lzio.c"
)

add_library(kirilua_c STATIC ${LUA_SOURCES} "${SHIM_DIR}/kiri_lua_shim.c")
target_include_directories(kirilua_c PUBLIC "${LUA_SRC_DIR}" "${SHIM_DIR}")
target_compile_definitions(kirilua_c PUBLIC LUA_USE_POSIX)
set_target_properties(kirilua_c PROPERTIES POSITION_INDEPENDENT_CODE ON C_STANDARD 99)
target_compile_options(kirilua_c PRIVATE -ffunction-sections -fdata-sections -Wall -Wextra)
