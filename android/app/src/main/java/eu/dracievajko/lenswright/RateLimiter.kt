package eu.dracievajko.lenswright

/**
 * Thread-safe token bucket for the local HTTP API. The clock is injectable so
 * refill behavior is unit-testable without sleeping.
 */
class TokenBucket(
    ratePerMinute: Int,
    burst: Int = ratePerMinute,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val rate = ratePerMinute.coerceAtLeast(1)
    private val capacity = burst.coerceIn(1, rate)
    private var tokens = capacity.toDouble()
    private var last = now()

    @Synchronized
    fun tryAcquire(): Boolean {
        refill()
        if (tokens < 1.0) return false
        tokens -= 1.0
        return true
    }

    @Synchronized
    fun remaining(): Int {
        refill()
        return tokens.toInt()
    }

    private fun refill() {
        val t = now()
        val elapsed = (t - last).coerceAtLeast(0)
        if (elapsed > 0) {
            tokens = (tokens + elapsed * rate / 60_000.0).coerceAtMost(capacity.toDouble())
            last = t
        }
    }
}
