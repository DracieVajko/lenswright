package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RateLimiterTest {

    private var now = 0L
    private fun limiter(rate: Int = 60, burst: Int = 3) =
        TokenBucket(ratePerMinute = rate, burst = burst, now = { now })

    @Test
    fun `allows the burst then refuses`() {
        val l = limiter()
        assertTrue(l.tryAcquire())
        assertTrue(l.tryAcquire())
        assertTrue(l.tryAcquire())
        assertFalse(l.tryAcquire())
        assertEquals(0, l.remaining())
    }

    @Test
    fun `refills at the configured rate`() {
        val l = limiter(rate = 60, burst = 3)
        repeat(3) { l.tryAcquire() }
        assertFalse(l.tryAcquire())
        now += 1000 // 60/min = 1 per second
        assertTrue(l.tryAcquire())
        assertFalse(l.tryAcquire())
    }

    @Test
    fun `invalid settings fall back to safe values`() {
        val l = TokenBucket(ratePerMinute = 0, burst = 0, now = { now })
        assertTrue(l.tryAcquire())
    }
}
