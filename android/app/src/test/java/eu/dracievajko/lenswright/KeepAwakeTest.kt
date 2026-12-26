package eu.dracievajko.lenswright

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class KeepAwakeTest {
    private val log = mutableListOf<String>()

    private fun attach() = KeepAwake.attach(object : KeepAwake.Hold {
        override fun take() { log += "take" }
        override fun release() { log += "release" }
    })

    @After fun detach() = KeepAwake.attach(null)

    @Test fun parallelJobsShareOneHold() {
        attach()
        KeepAwake.during { KeepAwake.during { log += "work" } }
        assertEquals(listOf("take", "work", "release"), log)
    }

    @Test fun failedJobReleases() {
        attach()
        runCatching { KeepAwake.during { error("broken") } }
        KeepAwake.end()
        KeepAwake.during { }
        assertEquals(listOf("take", "release", "take", "release"), log)
    }
}
