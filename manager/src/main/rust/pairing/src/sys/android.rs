//! The JVM and bionic: JNI, `JNI_OnLoad`, the pairings' lock, and `abort`.

use core::cell::UnsafeCell;
use core::ffi::{CStr, c_void};

use jni_sys::{JNI_ERR, JNI_OK, JNI_VERSION_1_6, JNIEnv, JNINativeMethod, JavaVM, jbyteArray, jint};

use crate::pairing::fits;

/// The calling thread's JNI environment, as the JVM passes it to a native.
///
/// Only the JVM makes one, as a native's or `JNI_OnLoad`'s argument, so it is valid for the call on this thread.
#[repr(transparent)]
pub struct Env(*mut JNIEnv);

impl Env {
    /// Copies a Java byte array into the start of `into`, and returns its length; none when it does not fit.
    pub fn copy(&self, array: jbyteArray, into: &mut [u8]) -> Option<usize> {
        // SAFETY: the env is valid for this call, and `array` is a byte array the JVM passed to the native.
        let len = unsafe { ((**self.0).v1_1.GetArrayLength)(self.0, array) };
        let size = fits(len, into.len())?;
        // SAFETY: as above; the call writes `len` bytes, which `fits` bounded by `into`'s size.
        unsafe { ((**self.0).v1_1.GetByteArrayRegion)(self.0, array, 0, len, into.as_mut_ptr().cast()) };
        Some(size)
    }

    /// A new Java byte array of `bytes`; none, with an `OutOfMemoryError` pending, when the JVM has no room.
    pub fn byte_array(&self, bytes: &[u8]) -> Option<jbyteArray> {
        let len = jint::try_from(bytes.len()).expect("a pairing message");
        // SAFETY: the env is valid for this call.
        let array = unsafe { ((**self.0).v1_1.NewByteArray)(self.0, len) };
        if array.is_null() {
            return None;
        }
        // SAFETY: as above; `array` has room for exactly `bytes.len()` bytes, which the call reads from `bytes`.
        unsafe { ((**self.0).v1_1.SetByteArrayRegion)(self.0, array, 0, len, bytes.as_ptr().cast()) };
        Some(array)
    }
}

/// One native method: its Java name and signature, and the function, whose parameters must match the signature.
#[derive(Clone, Copy)]
pub struct Native {
    name: &'static CStr,
    signature: &'static CStr,
    function: *const c_void,
}

impl Native {
    /// # Safety
    ///
    /// `function` is an `extern "system"` function taking an [`Env`], the class or the object, then the parameters
    /// `signature` names, and returning what it names.
    pub const unsafe fn new(name: &'static CStr, signature: &'static CStr, function: *const c_void) -> Self {
        Self { name, signature, function }
    }
}

/// A class's natives, registered by `JNI_OnLoad`.
pub struct Natives<const N: usize> {
    pub class: &'static CStr,
    pub methods: [Native; N],
}

#[unsafe(no_mangle)]
#[allow(non_snake_case, reason = "the name the JVM looks up")]
pub extern "system" fn JNI_OnLoad(vm: *mut JavaVM, _reserved: *mut c_void) -> jint {
    let mut env: *mut JNIEnv = core::ptr::null_mut();
    // SAFETY: the JVM passes itself, valid for the call; GetEnv writes the calling thread's env.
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
    // SAFETY: the env is valid for this call; the table's strings are static C strings, which RegisterNatives only
    // reads, and each function matches its signature (`Native::new`'s contract).
    let registered = unsafe {
        let functions = &(**env).v1_1;
        let class = (functions.FindClass)(env, natives.class.as_ptr());
        !class.is_null() && (functions.RegisterNatives)(env, class, table.as_ptr(), count) == JNI_OK
    };
    if registered { JNI_VERSION_1_6 } else { JNI_ERR }
}

/// A value shared between threads, one at a time, under a pthread mutex; usable in a `static`.
pub struct Locked<T> {
    mutex: UnsafeCell<libc::pthread_mutex_t>,
    value: UnsafeCell<T>,
}

// SAFETY: the value is reached only through `with`, which holds the mutex for the whole access.
unsafe impl<T: Send> Sync for Locked<T> {}

impl<T> Locked<T> {
    pub const fn new(value: T) -> Self {
        Self { mutex: UnsafeCell::new(libc::PTHREAD_MUTEX_INITIALIZER), value: UnsafeCell::new(value) }
    }

    pub fn with<R>(&'static self, f: impl FnOnce(&mut T) -> R) -> R {
        // SAFETY: the mutex is initialised and never moved, since `self` is a static.
        assert_eq!(unsafe { libc::pthread_mutex_lock(self.mutex.get()) }, 0, "pthread_mutex_lock");
        // SAFETY: the mutex is held, so this is the only reference to the value until it is unlocked.
        let result = f(unsafe { &mut *self.value.get() });
        // SAFETY: this thread holds the mutex.
        unsafe { libc::pthread_mutex_unlock(self.mutex.get()) };
        result
    }
}

pub fn abort() -> ! {
    // SAFETY: abort has no preconditions.
    unsafe { libc::abort() }
}
