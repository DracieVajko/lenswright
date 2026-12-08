package eu.dracievajko.lenswright

import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeLockTest {

    @Test
    fun isReentrant() {
        NativeLock.withLock {
            assertTrue(NativeLock.withLock { true })
        }
    }

    @Test
    fun excludesOtherThreads() {
        val inside = AtomicInteger()
        val peak = AtomicInteger()
        val work = Runnable {
            NativeLock.withLock {
                val n = inside.incrementAndGet()
                peak.updateAndGet { current -> maxOf(current, n) }
                Thread.sleep(20)
                inside.decrementAndGet()
            }
        }
        val threads = (1..4).map { Thread(work) }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(1, peak.get())
    }
}
