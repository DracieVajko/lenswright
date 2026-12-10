//! JNI entry points for the Android app (`eu.dracievajko.lenswright.LwNative`).
//!
//! Written against the raw JNI C ABI on purpose: the bridge stays small, has no
//! runtime of its own beyond `lw-moe`, and can be built with the NDK linker.
//! Java exceptions must not cross the boundary, so every entry point is total.

use std::os::raw::{c_int, c_longlong};

use jni::objects::{JByteArray, JClass, JString};
use jni::sys::jstring;
use jni::JNIEnv;

/// Bump when the Kotlin `LwNative` declarations change shape.
pub const ABI_VERSION: c_int = 2;

/// Resident expert-cache bytes for a slot bank. Pure, so it is testable on the
/// host as well as through JNI.
pub fn expert_cache_bytes(layers: c_int, slots: c_int, expert_bytes: c_longlong) -> c_longlong {
    if layers <= 0 || slots <= 0 || expert_bytes <= 0 {
        return 0;
    }
    (layers as i64)
        .saturating_mul(slots as i64)
        .saturating_mul(expert_bytes as i64)
}

#[no_mangle]
pub extern "system" fn Java_eu_dracievajko_lenswright_LwNative_nativeAbiVersion(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
) -> c_int {
    ABI_VERSION
}

#[no_mangle]
pub extern "system" fn Java_eu_dracievajko_lenswright_LwNative_nativeExpertCacheBytes(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
    layers: c_int,
    slots: c_int,
    expert_bytes: c_longlong,
) -> c_longlong {
    expert_cache_bytes(layers, slots, expert_bytes)
}

fn java_string(env: &mut JNIEnv, value: &str) -> jstring {
    env.new_string(value)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

/// Extract text from an uploaded document.
///
/// Wire format (one Java String):
///   OK\n<method>\n<text>   on success
///   ERR\n<message>        when the type is unsupported or parsing fails
///
/// Kotlin falls back to its own extractor on ERR, so an unknown format is
/// never reported as a native crash.
#[no_mangle]
pub extern "system" fn Java_eu_dracievajko_lenswright_LwNative_nativeExtractDocument<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    bytes: JByteArray<'local>,
    filename: JString<'local>,
) -> jstring {
    let name = match env.get_string(&filename) {
        Ok(value) => value.to_string_lossy().into_owned(),
        Err(e) => return java_string(&mut env, &format!("ERR\nbad filename: {e}")),
    };
    let data = match env.convert_byte_array(&bytes) {
        Ok(value) => value,
        Err(e) => return java_string(&mut env, &format!("ERR\nbad bytes: {e}")),
    };
    match lw_doc::extract(&data, &name) {
        Ok(extracted) => java_string(
            &mut env,
            &format!("OK\n{}\n{}", extracted.method, extracted.text),
        ),
        Err(message) => java_string(&mut env, &format!("ERR\n{message}")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cache_bytes_follows_the_slot_bank() {
        assert_eq!(expert_cache_bytes(40, 16, 1_400_000), 896_000_000);
        assert_eq!(expert_cache_bytes(0, 16, 100), 0);
        assert_eq!(expert_cache_bytes(40, 0, 100), 0);
        assert_eq!(expert_cache_bytes(40, 16, 0), 0);
    }

    #[test]
    fn cache_bytes_saturates_instead_of_overflowing() {
        assert_eq!(expert_cache_bytes(i32::MAX, i32::MAX, i64::MAX), i64::MAX);
    }
}
