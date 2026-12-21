package eu.dracievajko.lenswright

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ParityFallbackTest {
    @Test
    fun exactAndParameterPatternsMatch() {
        assertTrue(ParityFallback.matches("/v1/ffmpeg/{op}", "/v1/ffmpeg/compress"))
        assertTrue(ParityFallback.matches("/v1/outputs/{...}", "/v1/outputs/a/b/c"))
        assertTrue(ParityFallback.matches("/v1/mcp/servers/{}", "/v1/mcp/servers/7"))
        assertFalse(ParityFallback.matches("/v1/ffmpeg/{op}", "/v1/ffmpeg"))
        assertFalse(ParityFallback.matches("/v1/mcp/servers", "/v1/mcp/servers/7"))
    }
}
