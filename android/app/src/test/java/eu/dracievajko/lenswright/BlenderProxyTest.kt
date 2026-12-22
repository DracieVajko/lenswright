package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BlenderProxyTest {
    @Test
    fun onlyHttpEndpointsAreForwarded() {
        assertEquals("http://127.0.0.1:8101", BlenderProxy.target("http://127.0.0.1:8101/"))
        assertEquals("https://pc.tailnet:8101", BlenderProxy.target(" https://pc.tailnet:8101 "))
        assertNull(BlenderProxy.target(""))
        assertNull(BlenderProxy.target("127.0.0.1:8101"))
    }
}
