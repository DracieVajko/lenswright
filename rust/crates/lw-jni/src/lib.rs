//! JNI entry points for the Android app (`eu.dracievajko.lenswright.LwNative`).
//!
//! Written against the raw JNI C ABI on purpose: the bridge stays small, has no
//! runtime of its own beyond `lw-moe`, and can be built with the NDK linker.
//! Java exceptions must not cross the boundary, so every entry point is total.

use std::os::raw::{c_int, c_longlong};

/// Bump when the Kotlin `LwNative` declarations change shape.
pub const ABI_VERSION: c_int = 1;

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
