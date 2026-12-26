package eu.dracievajko.lenswright

import android.content.Context
import android.os.PowerManager

/**
 * Keeps the processor on while real work runs.
 *
 * A foreground service is not enough: with the screen off the phone sleeps, and
 * some brands freeze the whole process, so a picture or a transcript stopped
 * until the screen was turned on again (seen on a vivo V2415).
 */
object KeepAwake {
    /** Longest single hold, so a stuck job cannot empty the battery. */
    private const val MAX_MS = 6 * 60 * 60 * 1000L

    internal interface Hold {
        fun take()
        fun release()
    }

    private var hold: Hold? = null
    private var users = 0

    fun attach(ctx: Context) {
        val power = ctx.applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager
        val lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lenswright:work")
        lock.setReferenceCounted(false)
        attach(object : Hold {
            override fun take() = lock.acquire(MAX_MS)
            override fun release() = lock.release()
        })
    }

    @Synchronized internal fun attach(value: Hold?) {
        hold = value
        users = 0
    }

    @Synchronized fun begin() {
        if (users++ == 0) runCatching { hold?.take() }
    }

    @Synchronized fun end() {
        if (users > 0 && --users == 0) runCatching { hold?.release() }
    }

    /** Works in suspending code too, because it is inlined. */
    inline fun <T> during(work: () -> T): T {
        begin()
        try {
            return work()
        } finally {
            end()
        }
    }
}
