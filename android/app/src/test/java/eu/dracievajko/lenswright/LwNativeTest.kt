package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LwNativeTest {

    @Test
    fun `fallback cache math matches the Rust bridge`() {
        // In a JVM unit test the arm64 library cannot load, so this exercises
        // the fallback; the Rust side has its own unit test for the same value.
        assertEquals(896_000_000L, LwNative.expertCacheBytes(40, 16, 1_400_000))
        assertEquals(0L, LwNative.expertCacheBytes(0, 16, 100))
        assertEquals(0L, LwNative.expertCacheBytes(40, 0, 100))
        assertEquals(0L, LwNative.expertCacheBytes(40, 16, 0))
    }

    @Test
    fun `fallback saturates instead of overflowing`() {
        assertEquals(
            Long.MAX_VALUE,
            LwNative.expertCacheBytes(Int.MAX_VALUE, Int.MAX_VALUE, Long.MAX_VALUE),
        )
    }

    @Test
    fun `abi version is honest when the library is absent`() {
        // Either the real library answered (1) or it is not loaded (-1).
        assertTrue(LwNative.abiVersion() in setOf(1, -1))
    }
}
