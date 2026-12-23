package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Test

class ApiBindTest {
    @Test
    fun withoutATokenOnlyLoopbackIsExposed() {
        assertEquals("127.0.0.1", ApiBind.hostFor(""))
        assertEquals("127.0.0.1", ApiBind.hostFor("   "))
    }

    @Test
    fun withATokenTheLanCanConnect() {
        assertEquals("0.0.0.0", ApiBind.hostFor("s3cret"))
    }
}
