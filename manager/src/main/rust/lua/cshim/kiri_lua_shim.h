#ifndef KIRI_LUA_SHIM_H
#define KIRI_LUA_SHIM_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef enum kiri_status {
    KIRI_OK = 0,
    KIRI_ERR_MEMORY = 1,
    KIRI_ERR_SYNTAX = 2,
    KIRI_ERR_RUNTIME = 3,
    KIRI_ERR_BUDGET = 4,
    KIRI_ERR_CODEC = 5,
    KIRI_ERR_BYTECODE = 6,
} kiri_status_t;

enum kiri_tlv_tag {
    KIRI_TLV_NIL = 0,
    KIRI_TLV_FALSE = 1,
    KIRI_TLV_TRUE = 2,
    KIRI_TLV_INT64 = 3,
    KIRI_TLV_F64 = 4,
    KIRI_TLV_STR = 5,
    KIRI_TLV_BYTES = 6,
    KIRI_TLV_ARRAY = 7,
    KIRI_TLV_MAP = 8,
};

enum {
    KIRI_TLV_DEPTH_MAX = 32,
    KIRI_TLV_NODES_MAX = 65536,
    KIRI_TLV_BYTES_MAX = 4 * 1024 * 1024,
    KIRI_HOOK_STEP = 4096,
};

typedef struct kiri_buf {
    uint8_t *data;
    size_t len;
    size_t cap;
} kiri_buf_t;

typedef struct kiri_vm_stats {
    size_t bytes_used;
    size_t bytes_peak;
    size_t bytes_max;
    uint64_t instructions_used;
} kiri_vm_stats_t;

typedef kiri_status_t (*kiri_host_cb_t)(
    void *ctx,
    const char *slice,
    size_t slice_len,
    const char *method,
    size_t method_len,
    const uint8_t *args_tlv,
    size_t args_len,
    kiri_buf_t *out_tlv,
    kiri_buf_t *out_err
);

typedef struct kiri_vm kiri_vm_t;

kiri_buf_t kiri_buf_empty(void);
int kiri_buf_reserve(kiri_buf_t *buf, size_t extra);
int kiri_buf_push(kiri_buf_t *buf, const void *src, size_t n);
void kiri_buf_free(kiri_buf_t *buf);

kiri_vm_t *kiri_vm_new(size_t bytes_max, uint64_t instructions_max);
void kiri_vm_destroy(kiri_vm_t *vm);
void kiri_vm_set_budget(kiri_vm_t *vm, uint64_t instructions_max);
void kiri_vm_stats(const kiri_vm_t *vm, kiri_vm_stats_t *out);

kiri_status_t kiri_vm_load_chunk(
    kiri_vm_t *vm,
    const char *name,
    size_t name_len,
    const uint8_t *src,
    size_t src_len,
    kiri_buf_t *out_err
);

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
);

#ifdef __cplusplus
}
#endif

#endif
