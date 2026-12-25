//! Minimal JNI helpers for `NativeLuaVm` and `HostBridge`.

use core::ffi::{CStr, c_void};
use core::ptr;

#[cfg(not(test))]
use jni_sys::{JNI_ERR, JNI_OK, JNI_VERSION_1_6, JNINativeMethod, JavaVM};
use jni_sys::{JNIEnv, jbyteArray, jclass, jint, jlongArray, jmethodID, jobject, jstring};

#[repr(transparent)]
#[derive(Clone, Copy)]
pub struct Env(pub *mut JNIEnv);

impl Env {
    /// Reads a Java `byte[]` into a newly allocated C buffer via `kiri_buf_push`.
    pub fn read_bytes(self, array: jbyteArray, out: &mut crate::sys::lua_c::kiri_buf_t) -> bool {
        if array.is_null() {
            return true;
        }
        // SAFETY: `self.0` is valid for this JNI call and `array` is a Java byte[].
        let len = unsafe { ((**self.0).v1_1.GetArrayLength)(self.0, array) };
        if len <= 0 {
            return len == 0;
        }
        let n = usize::try_from(len).unwrap_or(0);
        // SAFETY: `out` is initialized and `kiri_buf_reserve` checks the hard TLV size cap.
        if unsafe { crate::sys::lua_c::kiri_buf_reserve(out, n) } == 0 {
            return false;
        }
        // SAFETY: `out.data` has room for `n` bytes at `out.len`.
        unsafe {
            let dst = out.data.add(out.len).cast();
            ((**self.0).v1_1.GetByteArrayRegion)(self.0, array, 0, len, dst);
            out.len += n;
        }
        true
    }

    /// Reads a Java `String`'s UTF-8 bytes into `out` via `kiri_buf_push`.
    pub fn read_utf8(self, string: jstring, out: &mut crate::sys::lua_c::kiri_buf_t) -> bool {
        if string.is_null() {
            return true;
        }
        // SAFETY: `self.0` is valid for this JNI call and `string` is a Java String.
        let chars = unsafe { ((**self.0).v1_1.GetStringUTFChars)(self.0, string, ptr::null_mut()) };
        if chars.is_null() {
            return false;
        }
        // SAFETY: `GetStringUTFChars` returns a NUL-terminated UTF-8 string until released.
        let len = unsafe { libc::strlen(chars) };
        // SAFETY: `chars` is valid for `len` bytes.
        let ok = unsafe { crate::sys::lua_c::kiri_buf_push(out, chars.cast(), len) != 0 };
        // SAFETY: matches the `GetStringUTFChars` call above.
        unsafe { ((**self.0).v1_1.ReleaseStringUTFChars)(self.0, string, chars) };
        ok
    }

    /// Creates a new Java `byte[]` from a slice.
    pub fn new_bytes(self, bytes: &[u8]) -> jbyteArray {
        let Ok(len) = jint::try_from(bytes.len()) else {
            return ptr::null_mut();
        };
        // SAFETY: `self.0` is valid for this JNI call.
        let array = unsafe { ((**self.0).v1_1.NewByteArray)(self.0, len) };
        if array.is_null() {
            return ptr::null_mut();
        }
        if !bytes.is_empty() {
            // SAFETY: `array` has room for `len` bytes matching `bytes.len()`.
            unsafe { ((**self.0).v1_1.SetByteArrayRegion)(self.0, array, 0, len, bytes.as_ptr().cast()) };
        }
        array
    }

    /// Creates a new Java `long[]` from a slice.
    pub fn new_longs(self, values: &[i64]) -> jlongArray {
        let Ok(len) = jint::try_from(values.len()) else {
            return ptr::null_mut();
        };
        // SAFETY: `self.0` is valid for this JNI call.
        let array = unsafe { ((**self.0).v1_1.NewLongArray)(self.0, len) };
        if array.is_null() {
            return ptr::null_mut();
        }
        if !values.is_empty() {
            // SAFETY: `array` has room for `len` longs matching `values.len()`.
            unsafe { ((**self.0).v1_1.SetLongArrayRegion)(self.0, array, 0, len, values.as_ptr()) };
        }
        array
    }

    /// Creates a new Java `String` from raw UTF-8 bytes (replaces invalid sequences via NUL-terminated copy).
    pub fn new_utf8(self, bytes: &[u8]) -> jstring {
        let mut buf = crate::vm::Buf::empty();
        if !buf.push(bytes) || !buf.push(&[0]) {
            return ptr::null_mut();
        }
        // SAFETY: `buf.as_ptr()` is NUL-terminated and valid for this call.
        unsafe { ((**self.0).v1_1.NewStringUTF)(self.0, buf.as_ptr().cast()) }
    }

    /// Checks and clears any pending Java exception, returning true if one was thrown.
    pub fn clear_exception(self) -> bool {
        // SAFETY: `self.0` is valid for this JNI call.
        unsafe {
            let pending = ((**self.0).v1_2.ExceptionCheck)(self.0);
            if pending {
                ((**self.0).v1_1.ExceptionClear)(self.0);
            }
            pending
        }
    }

    /// Throws a Java `IllegalStateException` with a static C message.
    pub fn throw_state(self, message: &CStr) {
        // SAFETY: `self.0` is valid; class name and message are static C strings.
        unsafe {
            let cls = ((**self.0).v1_1.FindClass)(self.0, c"java/lang/IllegalStateException".as_ptr());
            if !cls.is_null() {
                ((**self.0).v1_1.ThrowNew)(self.0, cls, message.as_ptr());
            }
        }
    }

    /// Resolves `HostBridge.invoke(String, String, byte[]) -> byte[]` method ID on `bridge`.
    pub fn bridge_invoke_method(self, bridge: jobject) -> Option<jmethodID> {
        if bridge.is_null() {
            return None;
        }
        // SAFETY: `self.0` is valid and `bridge` is a non-null Java object.
        let cls: jclass = unsafe { ((**self.0).v1_1.GetObjectClass)(self.0, bridge) };
        if cls.is_null() {
            return None;
        }
        // SAFETY: signature matches `HostBridge.invoke(String, String, byte[]): byte[]`.
        let mid = unsafe {
            ((**self.0).v1_1.GetMethodID)(
                self.0,
                cls,
                c"invoke".as_ptr(),
                c"(Ljava/lang/String;Ljava/lang/String;[B)[B".as_ptr(),
            )
        };
        if mid.is_null() { None } else { Some(mid) }
    }

    /// Calls `bridge.invoke(slice, method, args)` and returns the resulting `byte[]`.
    pub fn call_bridge_invoke(
        self,
        bridge: jobject,
        method_id: jmethodID,
        slice: &[u8],
        method: &[u8],
        args: &[u8],
    ) -> jbyteArray {
        let j_slice = self.new_utf8(slice);
        let j_method = self.new_utf8(method);
        let j_args = self.new_bytes(args);
        if j_slice.is_null() || j_method.is_null() || j_args.is_null() {
            return ptr::null_mut();
        }
        let params = [jni_sys::jvalue { l: j_slice }, jni_sys::jvalue { l: j_method }, jni_sys::jvalue { l: j_args }];
        // SAFETY: `bridge` and `method_id` match `(String, String, byte[]) -> byte[]`.
        let result = unsafe { ((**self.0).v1_1.CallObjectMethodA)(self.0, bridge, method_id, params.as_ptr()) };
        result.cast()
    }

    /// Reads the message from a pending exception into `out`, clearing the exception.
    pub fn take_exception_message(self, out: &mut crate::sys::lua_c::kiri_buf_t) -> bool {
        // SAFETY: `self.0` is valid for this JNI call.
        unsafe {
            let ex = ((**self.0).v1_1.ExceptionOccurred)(self.0);
            if ex.is_null() {
                return false;
            }
            ((**self.0).v1_1.ExceptionClear)(self.0);
            let cls = ((**self.0).v1_1.GetObjectClass)(self.0, ex);
            let mid =
                ((**self.0).v1_1.GetMethodID)(self.0, cls, c"getMessage".as_ptr(), c"()Ljava/lang/String;".as_ptr());
            if !mid.is_null() {
                let msg: jstring = ((**self.0).v1_1.CallObjectMethodA)(self.0, ex, mid, ptr::null()).cast();
                if !msg.is_null() {
                    let _ = self.read_utf8(msg, out);
                    return true;
                }
            }
            let _ = crate::sys::lua_c::kiri_buf_push(out, b"host exception".as_ptr().cast(), 14);
            true
        }
    }
}

#[derive(Clone, Copy)]
pub struct Native {
    name: &'static CStr,
    signature: &'static CStr,
    function: *const c_void,
}

impl Native {
    /// # Safety
    /// `function` must match the JNI signature in `signature`.
    pub const unsafe fn new(name: &'static CStr, signature: &'static CStr, function: *const c_void) -> Self {
        Self { name, signature, function }
    }
}

pub struct Natives<const N: usize> {
    pub class: &'static CStr,
    pub methods: [Native; N],
}

#[cfg(not(test))]
#[unsafe(no_mangle)]
#[allow(non_snake_case, reason = "the name the JVM looks up")]
pub extern "system" fn JNI_OnLoad(vm: *mut JavaVM, _reserved: *mut c_void) -> jint {
    let mut env: *mut JNIEnv = ptr::null_mut();
    // SAFETY: the JVM passes itself for the duration of `JNI_OnLoad`.
    if unsafe { ((**vm).v1_2.GetEnv)(vm, (&raw mut env).cast(), JNI_VERSION_1_6) } != JNI_OK {
        return JNI_ERR;
    }
    let natives = &crate::NATIVES;
    let table = natives.methods.map(|native| JNINativeMethod {
        name: native.name.as_ptr().cast_mut(),
        signature: native.signature.as_ptr().cast_mut(),
        fnPtr: native.function.cast_mut(),
    });
    let count = jint::try_from(table.len()).expect("a handful of natives");
    // SAFETY: static strings and matching function signatures.
    let registered = unsafe {
        let functions = &(**env).v1_1;
        let class = (functions.FindClass)(env, natives.class.as_ptr());
        !class.is_null() && (functions.RegisterNatives)(env, class, table.as_ptr(), count) == JNI_OK
    };
    if registered { JNI_VERSION_1_6 } else { JNI_ERR }
}

pub fn abort() -> ! {
    // SAFETY: abort has no preconditions.
    unsafe { libc::abort() }
}
