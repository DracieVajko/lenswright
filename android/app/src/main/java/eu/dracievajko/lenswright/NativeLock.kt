package eu.dracievajko.lenswright

import java.util.concurrent.locks.ReentrantLock
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher

/**
 * One process-wide gate between native inference and native engine release.
 *
 * Without it, `onTrimMemory` (or the idle unloader) can free an ONNX session
 * while another thread is still inside a native call, which shows up as
 * `Scudo ERROR: invalid chunk state when deallocating` and a SIGABRT.
 * Reentrant, because a release can happen inside an inference block.
 */
object NativeLock {
    val lock = ReentrantLock()

    fun <T> withLock(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }
}

/** Runs each dispatched block while holding [NativeLock]. */
class LockedDispatcher(
    private val delegate: CoroutineDispatcher,
) : CoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        delegate.dispatch(context, Runnable {
            NativeLock.withLock { block.run() }
        })
    }
}
