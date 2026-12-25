//! JNI native methods registered on `moe.shizuku.manager.ext.vm.NativeLuaVm`.

use core::ffi::c_void;
use core::ptr;
use core::slice;

use jni_sys::{jbyteArray, jclass, jlong, jlongArray, jmethodID, jobject, jstring};

use crate::sys::android::{Env, Native, Natives};
use crate::sys::lua_c;
use crate::vm::{Buf, Vm};

/// `NativeLuaVm` registration table.
#[expect(unsafe_code, reason = "JNI registration table matching Kotlin external signatures")]
pub const NATIVES: Natives<5> = Natives {
    class: c"moe/shizuku/manager/ext/vm/NativeLuaVm",
    // SAFETY: each function below matches its JNI descriptor after `env` and `class`/`this`.
    methods: unsafe {
        [
            Native::new(c"nativeCreate", c"(JJ)J", create as *const c_void),
            Native::new(c"nativeDestroy", c"(J)V", destroy as *const c_void),
            Native::new(c"nativeLoadChunk", c"(JLjava/lang/String;[B)[B", load_chunk as *const c_void),
            Native::new(
                c"nativeCall",
                c"(JLjava/lang/String;[BLmoe/shizuku/manager/ext/vm/HostBridge;)[B",
                call as *const c_void,
            ),
            Native::new(c"nativeStats", c"(J)[J", stats as *const c_void),
        ]
    },
};

struct BridgeCtx {
    env: Env,
    bridge: jobject,
    invoke_id: jmethodID,
}

#[expect(unsafe_code, reason = "C callback bridging Lua host calls back into Kotlin HostBridge")]
unsafe extern "C" fn host_callback(
    ctx_ptr: *mut c_void,
    slice_ptr: *const core::ffi::c_char,
    slice_len: usize,
    method_ptr: *const core::ffi::c_char,
    method_len: usize,
    args_ptr: *const u8,
    args_len: usize,
    out_tlv: *mut lua_c::kiri_buf_t,
    out_err: *mut lua_c::kiri_buf_t,
) -> lua_c::kiri_status_t {
    if ctx_ptr.is_null() {
        return lua_c::kiri_status::KIRI_ERR_RUNTIME;
    }
    // SAFETY: `ctx_ptr` points to the stack-allocated `BridgeCtx` for the duration of `nativeCall`.
    let ctx = unsafe { &*ctx_ptr.cast::<BridgeCtx>() };
    // SAFETY: Lua shim passes valid pointers for the declared lengths.
    let s = unsafe { slice::from_raw_parts(slice_ptr.cast::<u8>(), slice_len) };
    let m = unsafe { slice::from_raw_parts(method_ptr.cast::<u8>(), method_len) };
    let args =
        if args_ptr.is_null() || args_len == 0 { &[] } else { unsafe { slice::from_raw_parts(args_ptr, args_len) } };

    let result = ctx.env.call_bridge_invoke(ctx.bridge, ctx.invoke_id, s, m, args);
    // SAFETY: `out_err` is valid for the duration of the callback.
    if unsafe { ctx.env.take_exception_message(&mut *out_err) } {
        return lua_c::kiri_status::KIRI_ERR_RUNTIME;
    }
    if result.is_null() {
        return lua_c::kiri_status::KIRI_OK;
    }
    // SAFETY: `out_tlv` is valid for the duration of the callback.
    if !unsafe { ctx.env.read_bytes(result, &mut *out_tlv) } {
        let msg = b"host response exceeded TLV limit";
        unsafe {
            let _ = lua_c::kiri_buf_push(out_err, msg.as_ptr().cast(), msg.len());
        }
        return lua_c::kiri_status::KIRI_ERR_CODEC;
    }
    lua_c::kiri_status::KIRI_OK
}

pub extern "system" fn create(_env: Env, _class: jclass, bytes_max: jlong, instructions_max: jlong) -> jlong {
    let Ok(bytes) = usize::try_from(bytes_max) else {
        return 0;
    };
    let Ok(instr) = u64::try_from(instructions_max) else {
        return 0;
    };
    Vm::new(bytes, instr).map_or(0, |vm| vm.into_raw() as jlong)
}

#[expect(unsafe_code, reason = "JNI handle teardown")]
pub extern "system" fn destroy(_env: Env, _class: jclass, handle: jlong) {
    if handle == 0 {
        return;
    }
    // SAFETY: `handle` was returned by `create` and is destroyed once by Kotlin `LuaVm.close`.
    let _vm = unsafe { Vm::from_raw_borrowed(handle as *mut lua_c::kiri_vm_t) };
}

/// Returns `null` on success or `[status_byte, ...utf8_error]` on failure.
#[expect(unsafe_code, reason = "JNI handle borrow")]
pub extern "system" fn load_chunk(
    env: Env,
    _class: jclass,
    handle: jlong,
    name: jstring,
    src: jbyteArray,
) -> jbyteArray {
    if handle == 0 {
        return frame_error(env, lua_c::kiri_status::KIRI_ERR_RUNTIME, b"VM closed");
    }
    let mut name_buf = Buf::empty();
    let mut src_buf = Buf::empty();
    if !env.read_utf8(name, name_buf.raw_mut()) || !env.read_bytes(src, src_buf.raw_mut()) {
        return frame_error(env, lua_c::kiri_status::KIRI_ERR_CODEC, b"input exceeds TLV limit");
    }
    // SAFETY: `handle` was returned by `create`, is non-zero, and is confined to one thread until `destroy`.
    let mut vm = unsafe { Vm::from_raw_borrowed(handle as *mut lua_c::kiri_vm_t) };
    let mut err = Buf::empty();
    let status = vm.load_chunk(name_buf.as_bytes(), src_buf.as_bytes(), &mut err);
    let _ = vm.into_raw();
    if status == lua_c::kiri_status::KIRI_OK { ptr::null_mut() } else { frame_error(env, status, err.as_bytes()) }
}

fn frame_error(env: Env, status: lua_c::kiri_status_t, message: &[u8]) -> jbyteArray {
    let mut framed = Buf::empty();
    let tag = [status as u8];
    if !framed.push(&tag) || !framed.push(message) {
        env.throw_state(c"response exceeds TLV limit");
        return ptr::null_mut();
    }
    env.new_bytes(framed.as_bytes())
}

/// Returns `[status_byte, ...payload_or_utf8_error]`.
#[expect(unsafe_code, reason = "JNI handle borrow and callback context")]
pub extern "system" fn call(
    env: Env,
    _class: jclass,
    handle: jlong,
    fn_name: jstring,
    args_tlv: jbyteArray,
    bridge: jobject,
) -> jbyteArray {
    if handle == 0 {
        env.throw_state(c"VM closed");
        return ptr::null_mut();
    }
    let mut fn_buf = Buf::empty();
    let mut args_buf = Buf::empty();
    if !env.read_utf8(fn_name, fn_buf.raw_mut()) || !env.read_bytes(args_tlv, args_buf.raw_mut()) {
        env.throw_state(c"input exceeds TLV limit");
        return ptr::null_mut();
    }

    let mut ctx_storage = env.bridge_invoke_method(bridge).map(|invoke_id| BridgeCtx { env, bridge, invoke_id });
    let (cb, ctx_ptr): (lua_c::kiri_host_cb_t, *mut c_void) =
        ctx_storage.as_mut().map_or((None, ptr::null_mut()), |ctx| (Some(host_callback), (&raw mut *ctx).cast()));

    // SAFETY: `handle` was returned by `create`, is non-zero, and is confined to one thread until `destroy`.
    let mut vm = unsafe { Vm::from_raw_borrowed(handle as *mut lua_c::kiri_vm_t) };
    let mut out_tlv = Buf::empty();
    let mut err = Buf::empty();
    let status = vm.call(fn_buf.as_bytes(), args_buf.as_bytes(), cb, ctx_ptr, &mut out_tlv, &mut err);
    let _ = vm.into_raw();
    let _ = env.clear_exception();

    let mut framed = Buf::empty();
    let tag = [status as u8];
    let payload = if status == lua_c::kiri_status::KIRI_OK { out_tlv.as_bytes() } else { err.as_bytes() };
    if !framed.push(&tag) || !framed.push(payload) {
        env.throw_state(c"response exceeds TLV limit");
        return ptr::null_mut();
    }
    env.new_bytes(framed.as_bytes())
}

#[expect(unsafe_code, reason = "JNI handle borrow")]
pub extern "system" fn stats(env: Env, _class: jclass, handle: jlong) -> jlongArray {
    if handle == 0 {
        return ptr::null_mut();
    }
    // SAFETY: `handle` was returned by `create`, is non-zero, and is confined to one thread until `destroy`.
    let vm = unsafe { Vm::from_raw_borrowed(handle as *mut lua_c::kiri_vm_t) };
    let st = vm.stats();
    let _ = vm.into_raw();
    let values = [
        i64::try_from(st.bytes_used).unwrap_or(i64::MAX),
        i64::try_from(st.bytes_peak).unwrap_or(i64::MAX),
        i64::try_from(st.bytes_max).unwrap_or(i64::MAX),
        i64::try_from(st.instructions_used).unwrap_or(i64::MAX),
    ];
    env.new_longs(&values)
}
