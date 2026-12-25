#include "kiri_lua_shim.h"

#include <limits.h>
#include <stdlib.h>
#include <string.h>

#include "lauxlib.h"
#include "lua.h"
#include "lualib.h"

struct kiri_vm {
    lua_State *L;
    size_t bytes_used;
    size_t bytes_peak;
    size_t bytes_max;
    uint64_t instructions_max;
    uint64_t instructions_used;
    int budget_exceeded;
    kiri_host_cb_t host_cb;
    void *host_ctx;
};

static const char *const BUDGET_ERROR_MSG = "instruction budget exceeded";
static const char *const HOST_DISABLED_MSG = "host calls disabled in this context";
static const char *const LOADED_REG_KEY = "kiri.loaded";
static const char *const LOADING_REG_KEY = "kiri.loading";
static const char *const VM_REG_KEY = "kiri.vm";

kiri_buf_t kiri_buf_empty(void) {
    kiri_buf_t b = { NULL, 0, 0 };
    return b;
}

int kiri_buf_reserve(kiri_buf_t *buf, size_t extra) {
    if (buf == NULL) return 0;
    if (extra > (size_t)KIRI_TLV_BYTES_MAX || buf->len > (size_t)KIRI_TLV_BYTES_MAX - extra) {
        return 0;
    }
    size_t needed = buf->len + extra;
    if (needed <= buf->cap) return 1;
    size_t new_cap = buf->cap == 0 ? 128 : buf->cap;
    while (new_cap < needed) {
        if (new_cap > (size_t)KIRI_TLV_BYTES_MAX / 2) {
            new_cap = (size_t)KIRI_TLV_BYTES_MAX;
            break;
        }
        new_cap *= 2;
    }
    uint8_t *next = (uint8_t *)realloc(buf->data, new_cap);
    if (next == NULL) return 0;
    buf->data = next;
    buf->cap = new_cap;
    return 1;
}

int kiri_buf_push(kiri_buf_t *buf, const void *src, size_t n) {
    if (n == 0) return 1;
    if (!kiri_buf_reserve(buf, n)) return 0;
    memcpy(buf->data + buf->len, src, n);
    buf->len += n;
    return 1;
}

void kiri_buf_free(kiri_buf_t *buf) {
    if (buf == NULL) return;
    free(buf->data);
    buf->data = NULL;
    buf->len = 0;
    buf->cap = 0;
}

static void set_err(kiri_buf_t *out_err, const char *msg, size_t len) {
    if (out_err == NULL) return;
    out_err->len = 0;
    (void)kiri_buf_push(out_err, msg, len);
}

static void set_err_cstr(kiri_buf_t *out_err, const char *msg) {
    if (msg == NULL) {
        set_err(out_err, "unknown lua error", 17);
        return;
    }
    set_err(out_err, msg, strlen(msg));
}

static void *kiri_alloc(void *ud, void *ptr, size_t osize, size_t nsize) {
    kiri_vm_t *vm = (kiri_vm_t *)ud;
    if (nsize == 0) {
        if (ptr != NULL) {
            if (vm->bytes_used >= osize) {
                vm->bytes_used -= osize;
            } else {
                vm->bytes_used = 0;
            }
            free(ptr);
        }
        return NULL;
    }
    /* When ptr is NULL, Lua passes the object type tag in osize rather than byte size. */
    size_t old_bytes = (ptr == NULL) ? 0 : osize;
    if (nsize > old_bytes) {
        size_t delta = nsize - old_bytes;
        if (delta > vm->bytes_max || vm->bytes_used > vm->bytes_max - delta) {
            return NULL;
        }
    }
    void *next = realloc(ptr, nsize);
    if (next == NULL) return NULL;
    if (nsize >= old_bytes) {
        vm->bytes_used += (nsize - old_bytes);
    } else {
        size_t freed = old_bytes - nsize;
        vm->bytes_used = (vm->bytes_used >= freed) ? (vm->bytes_used - freed) : 0;
    }
    if (vm->bytes_used > vm->bytes_peak) {
        vm->bytes_peak = vm->bytes_used;
    }
    return next;
}

static kiri_vm_t *get_vm(lua_State *L) {
    lua_getfield(L, LUA_REGISTRYINDEX, VM_REG_KEY);
    kiri_vm_t *vm = (kiri_vm_t *)lua_touserdata(L, -1);
    lua_pop(L, 1);
    return vm;
}

static void kiri_hook(lua_State *L, lua_Debug *ar) {
    (void)ar;
    kiri_vm_t *vm = get_vm(L);
    if (vm == NULL) return;
    vm->instructions_used += (uint64_t)KIRI_HOOK_STEP;
    if (vm->instructions_max > 0 && vm->instructions_used >= vm->instructions_max) {
        vm->budget_exceeded = 1;
        luaL_error(L, "%s", BUDGET_ERROR_MSG);
    }
}

static void arm_hook(kiri_vm_t *vm) {
    vm->instructions_used = 0;
    vm->budget_exceeded = 0;
    if (vm->instructions_max > 0) {
        int step = (vm->instructions_max < (uint64_t)KIRI_HOOK_STEP)
            ? (int)vm->instructions_max
            : KIRI_HOOK_STEP;
        if (step < 1) step = 1;
        lua_sethook(vm->L, kiri_hook, LUA_MASKCOUNT, step);
    } else {
        lua_sethook(vm->L, NULL, 0, 0);
    }
}

static void write_u32_le(uint8_t out[4], uint32_t v) {
    out[0] = (uint8_t)(v & 0xFFu);
    out[1] = (uint8_t)((v >> 8) & 0xFFu);
    out[2] = (uint8_t)((v >> 16) & 0xFFu);
    out[3] = (uint8_t)((v >> 24) & 0xFFu);
}

static void write_u64_le(uint8_t out[8], uint64_t v) {
    for (int i = 0; i < 8; i++) {
        out[i] = (uint8_t)((v >> (i * 8)) & 0xFFu);
    }
}

static uint32_t read_u32_le(const uint8_t in[4]) {
    return (uint32_t)in[0]
        | ((uint32_t)in[1] << 8)
        | ((uint32_t)in[2] << 16)
        | ((uint32_t)in[3] << 24);
}

static uint64_t read_u64_le(const uint8_t in[8]) {
    uint64_t v = 0;
    for (int i = 0; i < 8; i++) {
        v |= ((uint64_t)in[i]) << (i * 8);
    }
    return v;
}

typedef struct tlv_enc_state {
    kiri_buf_t *out;
    uint32_t nodes;
} tlv_enc_state_t;

typedef struct tlv_dec_state {
    const uint8_t *data;
    size_t len;
    size_t pos;
    uint32_t nodes;
} tlv_dec_state_t;

static int is_dense_array(lua_State *L, int idx, uint32_t *out_count) {
    int abs_idx = lua_absindex(L, idx);
    lua_Integer max_idx = 0;
    uint32_t count = 0;
    lua_pushnil(L);
    while (lua_next(L, abs_idx) != 0) {
        lua_pop(L, 1);
        if (lua_type(L, -1) != LUA_TNUMBER || !lua_isinteger(L, -1)) {
            lua_pop(L, 1);
            return 0;
        }
        lua_Integer k = lua_tointeger(L, -1);
        if (k < 1) {
            lua_pop(L, 1);
            return 0;
        }
        if (k > max_idx) max_idx = k;
        count++;
        if (count > (uint32_t)KIRI_TLV_NODES_MAX) {
            lua_pop(L, 1);
            return 0;
        }
    }
    if (count == 0) {
        *out_count = 0;
        return 1;
    }
    if (max_idx != (lua_Integer)count) {
        return 0;
    }
    *out_count = count;
    return 1;
}

static int tlv_encode_value(lua_State *L, int idx, tlv_enc_state_t *st, uint32_t depth) {
    if (depth > (uint32_t)KIRI_TLV_DEPTH_MAX) return 0;
    if (++st->nodes > (uint32_t)KIRI_TLV_NODES_MAX) return 0;
    int abs_idx = lua_absindex(L, idx);
    int type = lua_type(L, abs_idx);
    uint8_t tag;
    switch (type) {
        case LUA_TNIL:
            tag = (uint8_t)KIRI_TLV_NIL;
            return kiri_buf_push(st->out, &tag, 1);
        case LUA_TBOOLEAN:
            tag = lua_toboolean(L, abs_idx) ? (uint8_t)KIRI_TLV_TRUE : (uint8_t)KIRI_TLV_FALSE;
            return kiri_buf_push(st->out, &tag, 1);
        case LUA_TNUMBER:
            if (lua_isinteger(L, abs_idx)) {
                uint8_t buf[9];
                buf[0] = (uint8_t)KIRI_TLV_INT64;
                write_u64_le(buf + 1, (uint64_t)(int64_t)lua_tointeger(L, abs_idx));
                return kiri_buf_push(st->out, buf, sizeof(buf));
            } else {
                uint8_t buf[9];
                double d = (double)lua_tonumber(L, abs_idx);
                uint64_t bits = 0;
                memcpy(&bits, &d, sizeof(bits));
                buf[0] = (uint8_t)KIRI_TLV_F64;
                write_u64_le(buf + 1, bits);
                return kiri_buf_push(st->out, buf, sizeof(buf));
            }
        case LUA_TSTRING: {
            size_t len = 0;
            const char *s = lua_tolstring(L, abs_idx, &len);
            if (len > (size_t)KIRI_TLV_BYTES_MAX) return 0;
            uint8_t hdr[5];
            hdr[0] = (uint8_t)KIRI_TLV_STR;
            write_u32_le(hdr + 1, (uint32_t)len);
            return kiri_buf_push(st->out, hdr, sizeof(hdr)) && kiri_buf_push(st->out, s, len);
        }
        case LUA_TTABLE: {
            if (!lua_checkstack(L, 6)) return 0;
            uint32_t arr_len = 0;
            if (is_dense_array(L, abs_idx, &arr_len)) {
                uint8_t hdr[5];
                hdr[0] = (uint8_t)KIRI_TLV_ARRAY;
                write_u32_le(hdr + 1, arr_len);
                if (!kiri_buf_push(st->out, hdr, sizeof(hdr))) return 0;
                for (uint32_t i = 1; i <= arr_len; i++) {
                    lua_rawgeti(L, abs_idx, (lua_Integer)i);
                    int ok = tlv_encode_value(L, -1, st, depth + 1);
                    lua_pop(L, 1);
                    if (!ok) return 0;
                }
                return 1;
            }
            /* Map: write placeholder count, encode entries, then patch count in place. */
            size_t hdr_pos = st->out->len;
            uint8_t hdr[5] = { (uint8_t)KIRI_TLV_MAP, 0, 0, 0, 0 };
            if (!kiri_buf_push(st->out, hdr, sizeof(hdr))) return 0;
            uint32_t count = 0;
            lua_pushnil(L);
            while (lua_next(L, abs_idx) != 0) {
                if (count == (uint32_t)KIRI_TLV_NODES_MAX) {
                    lua_pop(L, 2);
                    return 0;
                }
                if (!tlv_encode_value(L, -2, st, depth + 1) || !tlv_encode_value(L, -1, st, depth + 1)) {
                    lua_pop(L, 2);
                    return 0;
                }
                lua_pop(L, 1);
                count++;
            }
            write_u32_le(st->out->data + hdr_pos + 1, count);
            return 1;
        }
        default:
            return 0;
    }
}

static int tlv_read_bytes(tlv_dec_state_t *st, const uint8_t **out_ptr, size_t n) {
    if (st->len - st->pos < n) return 0;
    *out_ptr = st->data + st->pos;
    st->pos += n;
    return 1;
}

static int tlv_decode_value(lua_State *L, tlv_dec_state_t *st, uint32_t depth) {
    if (depth > (uint32_t)KIRI_TLV_DEPTH_MAX) return 0;
    if (++st->nodes > (uint32_t)KIRI_TLV_NODES_MAX) return 0;
    if (!lua_checkstack(L, 4)) return 0;
    const uint8_t *tag_ptr = NULL;
    if (!tlv_read_bytes(st, &tag_ptr, 1)) return 0;
    switch (*tag_ptr) {
        case KIRI_TLV_NIL:
            lua_pushnil(L);
            return 1;
        case KIRI_TLV_FALSE:
            lua_pushboolean(L, 0);
            return 1;
        case KIRI_TLV_TRUE:
            lua_pushboolean(L, 1);
            return 1;
        case KIRI_TLV_INT64: {
            const uint8_t *p = NULL;
            if (!tlv_read_bytes(st, &p, 8)) return 0;
            lua_pushinteger(L, (lua_Integer)(int64_t)read_u64_le(p));
            return 1;
        }
        case KIRI_TLV_F64: {
            const uint8_t *p = NULL;
            if (!tlv_read_bytes(st, &p, 8)) return 0;
            uint64_t bits = read_u64_le(p);
            double d = 0.0;
            memcpy(&d, &bits, sizeof(d));
            lua_pushnumber(L, (lua_Number)d);
            return 1;
        }
        case KIRI_TLV_STR:
        case KIRI_TLV_BYTES: {
            const uint8_t *len_p = NULL;
            if (!tlv_read_bytes(st, &len_p, 4)) return 0;
            uint32_t n = read_u32_le(len_p);
            if (n > (uint32_t)KIRI_TLV_BYTES_MAX) return 0;
            const uint8_t *p = NULL;
            if (!tlv_read_bytes(st, &p, n)) return 0;
            lua_pushlstring(L, (const char *)p, n);
            return 1;
        }
        case KIRI_TLV_ARRAY: {
            const uint8_t *len_p = NULL;
            if (!tlv_read_bytes(st, &len_p, 4)) return 0;
            uint32_t n = read_u32_le(len_p);
            if (n > (uint32_t)KIRI_TLV_NODES_MAX) return 0;
            int narr = (n > (uint32_t)INT_MAX) ? INT_MAX : (int)n;
            lua_createtable(L, narr, 0);
            for (uint32_t i = 1; i <= n; i++) {
                if (!tlv_decode_value(L, st, depth + 1)) {
                    lua_pop(L, 1);
                    return 0;
                }
                lua_rawseti(L, -2, (lua_Integer)i);
            }
            return 1;
        }
        case KIRI_TLV_MAP: {
            const uint8_t *len_p = NULL;
            if (!tlv_read_bytes(st, &len_p, 4)) return 0;
            uint32_t n = read_u32_le(len_p);
            if (n > (uint32_t)KIRI_TLV_NODES_MAX) return 0;
            int nrec = (n > (uint32_t)INT_MAX) ? INT_MAX : (int)n;
            lua_createtable(L, 0, nrec);
            for (uint32_t i = 0; i < n; i++) {
                if (!tlv_decode_value(L, st, depth + 1)) {
                    lua_pop(L, 1);
                    return 0;
                }
                if (lua_isnil(L, -1)) {
                    lua_pop(L, 2);
                    return 0;
                }
                if (!tlv_decode_value(L, st, depth + 1)) {
                    lua_pop(L, 2);
                    return 0;
                }
                lua_rawset(L, -3);
            }
            return 1;
        }
        default:
            return 0;
    }
}

static int l_host_call(lua_State *L) {
    kiri_vm_t *vm = get_vm(L);
    if (vm == NULL || vm->host_cb == NULL) {
        return luaL_error(L, "%s", HOST_DISABLED_MSG);
    }
    size_t slice_len = 0;
    const char *slice = luaL_checklstring(L, 1, &slice_len);
    size_t method_len = 0;
    const char *method = luaL_checklstring(L, 2, &method_len);

    kiri_buf_t args_buf = kiri_buf_empty();
    if (lua_gettop(L) >= 3 && !lua_isnoneornil(L, 3)) {
        tlv_enc_state_t enc = { &args_buf, 0 };
        if (!tlv_encode_value(L, 3, &enc, 0)) {
            kiri_buf_free(&args_buf);
            return luaL_error(L, "failed to encode host call arguments");
        }
    } else {
        uint8_t nil_tag = (uint8_t)KIRI_TLV_NIL;
        if (!kiri_buf_push(&args_buf, &nil_tag, 1)) {
            kiri_buf_free(&args_buf);
            return luaL_error(L, "failed to allocate host call arguments");
        }
    }

    kiri_buf_t res_buf = kiri_buf_empty();
    kiri_buf_t err_buf = kiri_buf_empty();
    kiri_status_t st = vm->host_cb(
        vm->host_ctx,
        slice,
        slice_len,
        method,
        method_len,
        args_buf.data,
        args_buf.len,
        &res_buf,
        &err_buf
    );
    kiri_buf_free(&args_buf);

    if (st != KIRI_OK) {
        lua_pushlstring(
            L,
            err_buf.len > 0 ? (const char *)err_buf.data : "host call failed",
            err_buf.len > 0 ? err_buf.len : 16
        );
        kiri_buf_free(&res_buf);
        kiri_buf_free(&err_buf);
        return lua_error(L);
    }
    kiri_buf_free(&err_buf);

    if (res_buf.len == 0) {
        kiri_buf_free(&res_buf);
        lua_pushnil(L);
        return 1;
    }
    tlv_dec_state_t dec = { res_buf.data, res_buf.len, 0, 0 };
    int ok = tlv_decode_value(L, &dec, 0) && (dec.pos == dec.len);
    kiri_buf_free(&res_buf);
    if (!ok) {
        return luaL_error(L, "invalid host call response TLV");
    }
    return 1;
}

static int l_require(lua_State *L) {
    size_t name_len = 0;
    const char *name = luaL_checklstring(L, 1, &name_len);
    kiri_vm_t *vm = get_vm(L);
    if (vm == NULL || vm->host_cb == NULL) {
        return luaL_error(L, "%s", HOST_DISABLED_MSG);
    }

    lua_getfield(L, LUA_REGISTRYINDEX, LOADED_REG_KEY);
    lua_pushvalue(L, 1);
    lua_rawget(L, -2);
    if (!lua_isnil(L, -1)) {
        return 1;
    }
    lua_pop(L, 1);

    lua_getfield(L, LUA_REGISTRYINDEX, LOADING_REG_KEY);
    lua_pushvalue(L, 1);
    lua_rawget(L, -2);
    if (lua_toboolean(L, -1)) {
        return luaL_error(L, "circular require detected for '%s'", name);
    }
    lua_pop(L, 1);

    kiri_buf_t args_buf = kiri_buf_empty();
    uint8_t tag_str = (uint8_t)KIRI_TLV_STR;
    uint8_t len_le[4];
    write_u32_le(len_le, (uint32_t)name_len);
    if (!kiri_buf_push(&args_buf, &tag_str, 1)
        || !kiri_buf_push(&args_buf, len_le, 4)
        || !kiri_buf_push(&args_buf, name, name_len)) {
        kiri_buf_free(&args_buf);
        return luaL_error(L, "failed to encode require name");
    }

    kiri_buf_t src_buf = kiri_buf_empty();
    kiri_buf_t err_buf = kiri_buf_empty();
    kiri_status_t st = vm->host_cb(
        vm->host_ctx,
        "_require",
        8,
        "load",
        4,
        args_buf.data,
        args_buf.len,
        &src_buf,
        &err_buf
    );
    kiri_buf_free(&args_buf);

    if (st != KIRI_OK) {
        lua_pushlstring(
            L,
            err_buf.len > 0 ? (const char *)err_buf.data : "module not found",
            err_buf.len > 0 ? err_buf.len : 16
        );
        kiri_buf_free(&src_buf);
        kiri_buf_free(&err_buf);
        return lua_error(L);
    }
    kiri_buf_free(&err_buf);

    tlv_dec_state_t dec = { src_buf.data, src_buf.len, 0, 0 };
    if (!tlv_decode_value(L, &dec, 0) || dec.pos != dec.len || lua_type(L, -1) != LUA_TSTRING) {
        kiri_buf_free(&src_buf);
        return luaL_error(L, "require loader did not return a string");
    }
    kiri_buf_free(&src_buf);

    size_t code_len = 0;
    const char *code = lua_tolstring(L, -1, &code_len);
    if (code_len > 0 && code[0] == '\x1b') {
        return luaL_error(L, "binary lua bytecode is forbidden");
    }
    int load_rc = luaL_loadbufferx(L, code, code_len, name, "t");
    if (load_rc != LUA_OK) {
        return lua_error(L);
    }
    lua_remove(L, -2);

    lua_pushvalue(L, 1);
    lua_pushboolean(L, 1);
    lua_rawset(L, -4);

    lua_pushvalue(L, 1);
    lua_call(L, 1, 1);
    if (lua_isnil(L, -1)) {
        lua_pop(L, 1);
        lua_pushboolean(L, 1);
    }

    lua_pushvalue(L, 1);
    lua_pushnil(L);
    lua_rawset(L, -4);

    lua_pushvalue(L, 1);
    lua_pushvalue(L, -2);
    lua_rawset(L, -5);
    return 1;
}

static void open_safe_libs(lua_State *L) {
    static const luaL_Reg safe_libs[] = {
        { LUA_GNAME, luaopen_base },
        { LUA_COLIBNAME, luaopen_coroutine },
        { LUA_TABLIBNAME, luaopen_table },
        { LUA_STRLIBNAME, luaopen_string },
        { LUA_UTF8LIBNAME, luaopen_utf8 },
        { LUA_MATHLIBNAME, luaopen_math },
        { NULL, NULL },
    };
    for (const luaL_Reg *lib = safe_libs; lib->func != NULL; lib++) {
        luaL_requiref(L, lib->name, lib->func, 1);
        lua_pop(L, 1);
    }

    /* Strip base functions that can load arbitrary chunks or disturb host memory bounds. */
    static const char *const banned[] = { "dofile", "loadfile", "load", "collectgarbage", NULL };
    for (const char *const *name = banned; *name != NULL; name++) {
        lua_pushnil(L);
        lua_setglobal(L, *name);
    }

    lua_newtable(L);
    lua_pushcfunction(L, l_host_call);
    lua_setfield(L, -2, "_host_call");
    lua_setglobal(L, "kiri");

    lua_pushcfunction(L, l_require);
    lua_setglobal(L, "require");

    lua_newtable(L);
    lua_setfield(L, LUA_REGISTRYINDEX, LOADED_REG_KEY);
    lua_newtable(L);
    lua_setfield(L, LUA_REGISTRYINDEX, LOADING_REG_KEY);
}

kiri_vm_t *kiri_vm_new(size_t bytes_max, uint64_t instructions_max) {
    if (bytes_max == 0) return NULL;
    kiri_vm_t *vm = (kiri_vm_t *)calloc(1, sizeof(kiri_vm_t));
    if (vm == NULL) return NULL;
    vm->bytes_max = bytes_max;
    vm->instructions_max = instructions_max;
    lua_State *L = lua_newstate(kiri_alloc, vm);
    if (L == NULL) {
        free(vm);
        return NULL;
    }
    vm->L = L;
    lua_pushlightuserdata(L, vm);
    lua_setfield(L, LUA_REGISTRYINDEX, VM_REG_KEY);
    open_safe_libs(L);
    return vm;
}

void kiri_vm_destroy(kiri_vm_t *vm) {
    if (vm == NULL) return;
    if (vm->L != NULL) {
        lua_close(vm->L);
        vm->L = NULL;
    }
    free(vm);
}

void kiri_vm_set_budget(kiri_vm_t *vm, uint64_t instructions_max) {
    if (vm == NULL) return;
    vm->instructions_max = instructions_max;
}

void kiri_vm_stats(const kiri_vm_t *vm, kiri_vm_stats_t *out) {
    if (vm == NULL || out == NULL) return;
    out->bytes_used = vm->bytes_used;
    out->bytes_peak = vm->bytes_peak;
    out->bytes_max = vm->bytes_max;
    out->instructions_used = vm->instructions_used;
}

static kiri_status_t status_from_lua(kiri_vm_t *vm, int rc) {
    if (rc == LUA_OK) return KIRI_OK;
    if (vm->budget_exceeded) return KIRI_ERR_BUDGET;
    if (rc == LUA_ERRMEM) return KIRI_ERR_MEMORY;
    if (rc == LUA_ERRSYNTAX) return KIRI_ERR_SYNTAX;
    return KIRI_ERR_RUNTIME;
}

kiri_status_t kiri_vm_load_chunk(
    kiri_vm_t *vm,
    const char *name,
    size_t name_len,
    const uint8_t *src,
    size_t src_len,
    kiri_buf_t *out_err
) {
    if (vm == NULL || vm->L == NULL) return KIRI_ERR_RUNTIME;
    if (src_len > 0 && src[0] == 0x1bu) {
        set_err_cstr(out_err, "binary lua bytecode is forbidden");
        return KIRI_ERR_BYTECODE;
    }
    lua_State *L = vm->L;
    int top = lua_gettop(L);
    char chunk_name[128];
    size_t copy_len = name_len < sizeof(chunk_name) - 1 ? name_len : sizeof(chunk_name) - 1;
    if (name != NULL && copy_len > 0) {
        memcpy(chunk_name, name, copy_len);
    }
    chunk_name[copy_len] = '\0';

    int rc = luaL_loadbufferx(L, (const char *)src, src_len, chunk_name, "t");
    if (rc != LUA_OK) {
        size_t elen = 0;
        const char *emsg = lua_tolstring(L, -1, &elen);
        set_err(out_err, emsg ? emsg : "syntax error", emsg ? elen : 12);
        lua_settop(L, top);
        return status_from_lua(vm, rc);
    }

    arm_hook(vm);
    vm->host_cb = NULL;
    vm->host_ctx = NULL;
    rc = lua_pcall(L, 0, 0, 0);
    lua_sethook(L, NULL, 0, 0);
    if (rc != LUA_OK) {
        size_t elen = 0;
        const char *emsg = lua_tolstring(L, -1, &elen);
        set_err(out_err, emsg ? emsg : "runtime error", emsg ? elen : 13);
        lua_settop(L, top);
        return status_from_lua(vm, rc);
    }
    lua_settop(L, top);
    return KIRI_OK;
}

kiri_status_t kiri_vm_call(
    kiri_vm_t *vm,
    const char *fn_name,
    size_t fn_len,
    const uint8_t *args_tlv,
    size_t args_len,
    kiri_host_cb_t host_cb,
    void *host_ctx,
    kiri_buf_t *out_tlv,
    kiri_buf_t *out_err
) {
    if (vm == NULL || vm->L == NULL || fn_name == NULL) return KIRI_ERR_RUNTIME;
    lua_State *L = vm->L;
    int top = lua_gettop(L);

    /* Walk dotted global names such as "kiri._dispatch". */
    lua_pushglobaltable(L);
    size_t start = 0;
    while (start <= fn_len) {
        size_t dot = start;
        while (dot < fn_len && fn_name[dot] != '.') dot++;
        size_t seg_len = dot - start;
        if (seg_len == 0 || !lua_istable(L, -1)) {
            lua_settop(L, top);
            set_err_cstr(out_err, "function not found");
            return KIRI_ERR_RUNTIME;
        }
        lua_pushlstring(L, fn_name + start, seg_len);
        lua_rawget(L, -2);
        lua_remove(L, -2);
        if (dot == fn_len) break;
        start = dot + 1;
    }

    if (!lua_isfunction(L, -1)) {
        lua_settop(L, top);
        set_err_cstr(out_err, "target is not a function");
        return KIRI_ERR_RUNTIME;
    }

    int nargs = 0;
    if (args_tlv != NULL && args_len > 0) {
        tlv_dec_state_t dec = { args_tlv, args_len, 0, 0 };
        if (!tlv_decode_value(L, &dec, 0) || dec.pos != dec.len) {
            lua_settop(L, top);
            set_err_cstr(out_err, "invalid argument TLV");
            return KIRI_ERR_CODEC;
        }
        nargs = 1;
    }

    arm_hook(vm);
    vm->host_cb = host_cb;
    vm->host_ctx = host_ctx;
    int rc = lua_pcall(L, nargs, 1, 0);
    vm->host_cb = NULL;
    vm->host_ctx = NULL;
    lua_sethook(L, NULL, 0, 0);

    if (rc != LUA_OK) {
        size_t elen = 0;
        const char *emsg = lua_tolstring(L, -1, &elen);
        set_err(out_err, emsg ? emsg : "runtime error", emsg ? elen : 13);
        lua_settop(L, top);
        return status_from_lua(vm, rc);
    }

    if (out_tlv != NULL) {
        out_tlv->len = 0;
        tlv_enc_state_t enc = { out_tlv, 0 };
        if (!tlv_encode_value(L, -1, &enc, 0)) {
            lua_settop(L, top);
            set_err_cstr(out_err, "failed to encode return TLV");
            return KIRI_ERR_CODEC;
        }
    }

    lua_settop(L, top);
    return KIRI_OK;
}
