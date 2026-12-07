package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerModeTest {

    @Test
    fun `manual never starts at boot and never stops itself`() {
        assertFalse(ServerMode.MANUAL.shouldStartAtBoot(wasRunning = true))
        assertFalse(ServerMode.MANUAL.shouldStopAfterTask(startedByTask = true))
    }

    @Test
    fun `always starts at boot and keeps running`() {
        assertTrue(ServerMode.ALWAYS.shouldStartAtBoot(wasRunning = false))
        assertTrue(ServerMode.ALWAYS.shouldStartAtBoot(wasRunning = true))
        assertFalse(ServerMode.ALWAYS.shouldStopAfterTask(startedByTask = true))
    }

    @Test
    fun `sticky starts only if it was running`() {
        assertTrue(ServerMode.STICKY.shouldStartAtBoot(wasRunning = true))
        assertFalse(ServerMode.STICKY.shouldStartAtBoot(wasRunning = false))
        assertFalse(ServerMode.STICKY.shouldStopAfterTask(startedByTask = true))
    }

    @Test
    fun `scheduled starts for tasks and stops only what it started`() {
        assertFalse(ServerMode.SCHEDULED.shouldStartAtBoot(wasRunning = true))
        assertTrue(ServerMode.SCHEDULED.shouldStartForTask(serverRunning = false))
        assertFalse(ServerMode.SCHEDULED.shouldStartForTask(serverRunning = true))
        assertTrue(ServerMode.SCHEDULED.shouldStopAfterTask(startedByTask = true))
        assertFalse(ServerMode.SCHEDULED.shouldStopAfterTask(startedByTask = false))
    }

    @Test
    fun `unknown keys fall back to manual`() {
        assertEquals(ServerMode.MANUAL, ServerMode.fromKey("nonsense"))
        assertEquals(ServerMode.ALWAYS, ServerMode.fromKey("always"))
    }
}
