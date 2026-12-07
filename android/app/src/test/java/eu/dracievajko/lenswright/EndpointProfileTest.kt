package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointProfileTest {

    private fun profile(
        name: String = "Home",
        url: String = "http://192.168.1.10:8101",
        auth: String = "none",
        tokenRef: String = "",
        headers: Map<String, String> = emptyMap(),
        timeout: Int = 600,
    ) = EndpointProfile(
        name = name, baseUrl = url, authMode = auth, tokenRef = tokenRef,
        headers = headers, timeoutSeconds = timeout,
    )

    @Test
    fun rejectsHeaderInjection() {
        assertFalse(profile(headers = mapOf("X-Test" to "ok\r\nInjected: yes")).isValid())
        assertFalse(profile(headers = mapOf("Bad Key" to "x")).isValid())
    }

    @Test
    fun validatesUrlAuthAndTimeout() {
        assertTrue(profile().isValid())
        assertEquals("http://host:8101", profile(url = " http://host:8101/ ").normalizedUrl())
        assertFalse(profile(url = "host:8101").isValid())
        assertFalse(profile(url = "ftp://host").isValid())
        assertFalse(profile(auth = "bearer").isValid())
        assertTrue(profile(auth = "bearer", tokenRef = "LENSWRIGHT_API_TOKEN").isValid())
        assertFalse(profile(timeout = 0).isValid())
        assertFalse(profile(name = "  ").isValid())
    }

    @Test
    fun publicViewNeverContainsATokenValue() {
        val view = profile(auth = "bearer", tokenRef = "LENSWRIGHT_API_TOKEN").publicView()
        assertEquals("LENSWRIGHT_API_TOKEN", view["token_ref"])
        assertFalse(view.keys.any { it == "token" || it.contains("secret") })
        assertFalse(view.values.joinToString().contains("abc123"))
    }

    @Test
    fun encodeDecodeRoundTrip() {
        val list = listOf(profile(), profile(name = "Work", url = "http://10.0.0.5:8101"))
        val decoded = EndpointProfiles.decode(EndpointProfiles.encode(list))
        assertEquals(list.map { it.name to it.baseUrl }, decoded.map { it.name to it.baseUrl })
    }

    @Test
    fun upsertKeepsExactlyOneDefaultAndRemoveFallsBack() {
        var list = EndpointProfiles.upsert(emptyList(), profile(name = "A"))
        list = EndpointProfiles.upsert(list, profile(name = "B"))
        list = EndpointProfiles.upsert(list, list.first().copy(isDefault = true))
        assertEquals(1, list.count { it.isDefault })
        assertEquals("A", EndpointProfiles.active(list, "")!!.name)

        list = EndpointProfiles.remove(list, list.first { it.name == "A" }.id)
        assertEquals("B", EndpointProfiles.active(list, "")!!.name)
        assertNull(EndpointProfiles.active(EndpointProfiles.remove(list, list.first().id), ""))
    }
}
