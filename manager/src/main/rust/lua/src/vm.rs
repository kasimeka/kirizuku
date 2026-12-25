//! Safe `#![no_std]` wrapper over `kiri_lua_shim.h`.
#![allow(unsafe_code, reason = "thin wrapper around generated C shim bindings")]

use core::ptr;
use core::slice;

use crate::sys::lua_c;

pub struct Buf {
    raw: lua_c::kiri_buf_t,
}

impl Buf {
    pub fn empty() -> Self {
        // SAFETY: pure constructor returning zeroed struct.
        Self { raw: unsafe { lua_c::kiri_buf_empty() } }
    }

    pub fn push(&mut self, bytes: &[u8]) -> bool {
        if bytes.is_empty() {
            return true;
        }
        // SAFETY: `self.raw` is initialized and `bytes` is readable for `bytes.len()`.
        unsafe { lua_c::kiri_buf_push(&raw mut self.raw, bytes.as_ptr().cast(), bytes.len()) != 0 }
    }

    pub const fn as_bytes(&self) -> &[u8] {
        if self.raw.data.is_null() || self.raw.len == 0 {
            &[]
        } else {
            // SAFETY: `self.raw.data` is valid for `self.raw.len` initialized bytes.
            unsafe { slice::from_raw_parts(self.raw.data, self.raw.len) }
        }
    }

    pub const fn as_ptr(&self) -> *const u8 {
        self.raw.data
    }

    pub const fn raw_mut(&mut self) -> &mut lua_c::kiri_buf_t {
        &mut self.raw
    }
}

impl Drop for Buf {
    fn drop(&mut self) {
        // SAFETY: `self.raw` is exclusively owned by this `Buf`.
        unsafe { lua_c::kiri_buf_free(&raw mut self.raw) };
    }
}

pub struct Vm {
    ptr: *mut lua_c::kiri_vm_t,
}

impl Vm {
    pub fn new(bytes_max: usize, instructions_max: u64) -> Option<Self> {
        // SAFETY: `kiri_vm_new` handles zero/allocation failures by returning null.
        let ptr = unsafe { lua_c::kiri_vm_new(bytes_max, instructions_max) };
        if ptr.is_null() { None } else { Some(Self { ptr }) }
    }

    /// Wraps an already-allocated raw handle (from JNI `jlong`) without taking ownership on error.
    ///
    /// # Safety
    /// `ptr` must be a live handle returned by `kiri_vm_new` and exclusively accessed for this call.
    pub const unsafe fn from_raw_borrowed(ptr: *mut lua_c::kiri_vm_t) -> Self {
        Self { ptr }
    }

    pub const fn into_raw(self) -> *mut lua_c::kiri_vm_t {
        let ptr = self.ptr;
        core::mem::forget(self);
        ptr
    }

    pub fn stats(&self) -> lua_c::kiri_vm_stats_t {
        let mut out = lua_c::kiri_vm_stats_t { bytes_used: 0, bytes_peak: 0, bytes_max: 0, instructions_used: 0 };
        // SAFETY: `self.ptr` and `out` are valid.
        unsafe { lua_c::kiri_vm_stats(self.ptr, &raw mut out) };
        out
    }

    pub fn load_chunk(&mut self, name: &[u8], src: &[u8], err: &mut Buf) -> lua_c::kiri_status_t {
        // SAFETY: `self.ptr` is valid; buffers are valid for their lengths.
        unsafe {
            lua_c::kiri_vm_load_chunk(
                self.ptr,
                name.as_ptr().cast(),
                name.len(),
                src.as_ptr(),
                src.len(),
                err.raw_mut(),
            )
        }
    }

    pub fn call(
        &mut self,
        fn_name: &[u8],
        args_tlv: &[u8],
        host_cb: lua_c::kiri_host_cb_t,
        host_ctx: *mut core::ffi::c_void,
        out_tlv: &mut Buf,
        err: &mut Buf,
    ) -> lua_c::kiri_status_t {
        let args_ptr = if args_tlv.is_empty() { ptr::null() } else { args_tlv.as_ptr() };
        // SAFETY: `self.ptr` is valid; slices and out buffers are valid for the duration of the call.
        unsafe {
            lua_c::kiri_vm_call(
                self.ptr,
                fn_name.as_ptr().cast(),
                fn_name.len(),
                args_ptr,
                args_tlv.len(),
                host_cb,
                host_ctx,
                out_tlv.raw_mut(),
                err.raw_mut(),
            )
        }
    }
}

impl Drop for Vm {
    fn drop(&mut self) {
        if !self.ptr.is_null() {
            // SAFETY: `self.ptr` is exclusively owned by this `Vm`.
            unsafe { lua_c::kiri_vm_destroy(self.ptr) };
            self.ptr = ptr::null_mut();
        }
    }
}

#[cfg(test)]
mod tests {
    use core::ffi::c_void;
    use core::slice;

    use super::*;

    unsafe extern "C" fn ok_cb(
        _ctx: *mut c_void,
        slice_ptr: *const core::ffi::c_char,
        slice_len: usize,
        method_ptr: *const core::ffi::c_char,
        method_len: usize,
        _args_tlv: *const u8,
        _args_len: usize,
        out_tlv: *mut lua_c::kiri_buf_t,
        out_err: *mut lua_c::kiri_buf_t,
    ) -> lua_c::kiri_status_t {
        unsafe {
            let s = slice::from_raw_parts(slice_ptr.cast::<u8>(), slice_len);
            let m = slice::from_raw_parts(method_ptr.cast::<u8>(), method_len);
            if s == b"echo" && m == b"ping" {
                let tag = lua_c::kiri_tlv_tag::KIRI_TLV_STR as u8;
                let msg = b"pong";
                let len = u32::try_from(msg.len()).expect("pong fits").to_le_bytes();
                lua_c::kiri_buf_push(out_tlv, (&raw const tag).cast(), 1);
                lua_c::kiri_buf_push(out_tlv, len.as_ptr().cast(), 4);
                lua_c::kiri_buf_push(out_tlv, msg.as_ptr().cast(), msg.len());
                lua_c::kiri_status::KIRI_OK
            } else {
                let err = b"denied";
                lua_c::kiri_buf_push(out_err, err.as_ptr().cast(), err.len());
                lua_c::kiri_status::KIRI_ERR_RUNTIME
            }
        }
    }

    #[test]
    fn executes_lua_and_round_trips_tlv() {
        let mut vm = Vm::new(1024 * 1024, 100_000).expect("vm");
        let mut err = Buf::empty();
        let src = br"
            function add(a)
                return a.x + a.y
            end
        ";
        assert_eq!(vm.load_chunk(b"test", src, &mut err), lua_c::kiri_status::KIRI_OK);
        // MAP(2): "x" -> 19, "y" -> 23
        let mut args = vec![lua_c::kiri_tlv_tag::KIRI_TLV_MAP as u8];
        args.extend_from_slice(&2u32.to_le_bytes());
        args.push(lua_c::kiri_tlv_tag::KIRI_TLV_STR as u8);
        args.extend_from_slice(&1u32.to_le_bytes());
        args.push(b'x');
        args.push(lua_c::kiri_tlv_tag::KIRI_TLV_INT64 as u8);
        args.extend_from_slice(&19i64.to_le_bytes());
        args.push(lua_c::kiri_tlv_tag::KIRI_TLV_STR as u8);
        args.extend_from_slice(&1u32.to_le_bytes());
        args.push(b'y');
        args.push(lua_c::kiri_tlv_tag::KIRI_TLV_INT64 as u8);
        args.extend_from_slice(&23i64.to_le_bytes());

        let mut out = Buf::empty();
        assert_eq!(vm.call(b"add", &args, None, ptr::null_mut(), &mut out, &mut err), lua_c::kiri_status::KIRI_OK);
        let mut expected = vec![lua_c::kiri_tlv_tag::KIRI_TLV_INT64 as u8];
        expected.extend_from_slice(&42i64.to_le_bytes());
        assert_eq!(out.as_bytes(), expected.as_slice());
    }

    #[test]
    fn blocks_binary_bytecode() {
        let mut vm = Vm::new(1024 * 1024, 100_000).expect("vm");
        let mut err = Buf::empty();
        assert_eq!(vm.load_chunk(b"evil", b"\x1bLuaT\x00", &mut err), lua_c::kiri_status::KIRI_ERR_BYTECODE);
    }

    #[test]
    fn enforces_memory_limit() {
        let mut vm = Vm::new(128 * 1024, 500_000).expect("vm");
        let mut err = Buf::empty();
        let src = br#"
            function blow()
                local t = {}
                for i = 1, 100000 do t[i] = string.rep("x", 1024) end
            end
        "#;
        assert_eq!(vm.load_chunk(b"oom", src, &mut err), lua_c::kiri_status::KIRI_OK);
        let mut out = Buf::empty();
        let rc = vm.call(b"blow", &[], None, ptr::null_mut(), &mut out, &mut err);
        assert_eq!(rc, lua_c::kiri_status::KIRI_ERR_MEMORY);
    }

    #[test]
    fn enforces_instruction_budget() {
        let mut vm = Vm::new(1024 * 1024, 20_000).expect("vm");
        let mut err = Buf::empty();
        let src = br"function spin() while true do end end";
        assert_eq!(vm.load_chunk(b"spin", src, &mut err), lua_c::kiri_status::KIRI_OK);
        let mut out = Buf::empty();
        let rc = vm.call(b"spin", &[], None, ptr::null_mut(), &mut out, &mut err);
        assert_eq!(rc, lua_c::kiri_status::KIRI_ERR_BUDGET);
    }

    #[test]
    fn strips_unsafe_globals() {
        let mut vm = Vm::new(1024 * 1024, 100_000).expect("vm");
        let mut err = Buf::empty();
        let src = br"
            function check()
                return {
                    os = os == nil,
                    io = io == nil,
                    debug = debug == nil,
                    package = package == nil,
                    load = load == nil,
                    dofile = dofile == nil,
                    loadfile = loadfile == nil,
                    collectgarbage = collectgarbage == nil,
                }
            end
        ";
        assert_eq!(vm.load_chunk(b"sandbox", src, &mut err), lua_c::kiri_status::KIRI_OK);
        let mut out = Buf::empty();
        assert_eq!(vm.call(b"check", &[], None, ptr::null_mut(), &mut out, &mut err), lua_c::kiri_status::KIRI_OK);
        // Every entry value in the returned map must be TRUE (tag 2) and never FALSE (tag 1).
        assert_ne!(out.as_bytes(), []);
        assert!(!out.as_bytes().contains(&(lua_c::kiri_tlv_tag::KIRI_TLV_FALSE as u8)));
    }

    #[test]
    fn dispatches_host_callback() {
        let mut vm = Vm::new(1024 * 1024, 100_000).expect("vm");
        let mut err = Buf::empty();
        let src = br#"
            function ping()
                return kiri._host_call("echo", "ping", nil)
            end
        "#;
        assert_eq!(vm.load_chunk(b"cb", src, &mut err), lua_c::kiri_status::KIRI_OK);
        let mut out = Buf::empty();
        assert_eq!(
            vm.call(b"ping", &[], Some(ok_cb), ptr::null_mut(), &mut out, &mut err),
            lua_c::kiri_status::KIRI_OK
        );
        let mut expected = vec![lua_c::kiri_tlv_tag::KIRI_TLV_STR as u8];
        expected.extend_from_slice(&4u32.to_le_bytes());
        expected.extend_from_slice(b"pong");
        assert_eq!(out.as_bytes(), expected.as_slice());
    }
}
