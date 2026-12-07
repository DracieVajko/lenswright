package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpServersTest {

    @Test
    fun `http needs a url, stdio needs a command`() {
        assertTrue(McpServerConfig(name = "Blender", transport = "http",
            url = "http://127.0.0.1:9876").isValid())
        assertFalse(McpServerConfig(name = "Blender", transport = "http", url = "").isValid())
        assertTrue(McpServerConfig(name = "Local", transport = "stdio",
            command = "node", args = listOf("server.js")).isValid())
        assertFalse(McpServerConfig(name = "Local", transport = "stdio").isValid())
        assertFalse(McpServerConfig(name = "", transport = "http",
            url = "http://x").isValid())
    }

    @Test
    fun `round trip and upsert keep one entry per id`() {
        val a = McpServerConfig(name = "A", transport = "http", url = "http://a:1")
        val b = McpServerConfig(name = "B", transport = "stdio", command = "npx")
        var list = McpServers.upsert(emptyList(), a)
        list = McpServers.upsert(list, b)
        list = McpServers.upsert(list, a.copy(url = "http://a:2"))
        assertEquals(2, list.size)
        val decoded = McpServers.decode(McpServers.encode(list))
        assertEquals("http://a:2", decoded.first { it.name == "A" }.url)
    }

    @Test
    fun `remove drops the entry`() {
        val a = McpServerConfig(name = "A", transport = "http", url = "http://a:1")
        assertEquals(emptyList<McpServerConfig>(), McpServers.remove(listOf(a), a.id))
    }
}
