package eu.dracievajko.lenswright

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * A configured MCP server. The MCP client itself is not bundled yet, so the
 * API can store and validate configurations but cannot execute tools.
 */
data class McpServerConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    /** http | stdio */
    val transport: String,
    val url: String = "",
    val command: String = "",
    val args: List<String> = emptyList(),
    val enabled: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
) {
    fun isValid(): Boolean {
        if (name.isBlank()) return false
        return when (transport) {
            "http" -> url.startsWith("http://") || url.startsWith("https://")
            "stdio" -> command.isNotBlank()
            else -> false
        }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("transport", transport)
        .put("url", url).put("command", command)
        .put("args", JSONArray(args)).put("enabled", enabled)
        .put("created_at", createdAt)
}

object McpServers {
    fun decode(raw: String?): List<McpServerConfig> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { o ->
                    val args = mutableListOf<String>()
                    o.optJSONArray("args")?.let { a ->
                        for (j in 0 until a.length()) args.add(a.optString(j))
                    }
                    McpServerConfig(
                        id = o.optString("id"),
                        name = o.optString("name"),
                        transport = o.optString("transport"),
                        url = o.optString("url"),
                        command = o.optString("command"),
                        args = args,
                        enabled = o.optBoolean("enabled"),
                        createdAt = o.optLong("created_at"),
                    ).takeIf { it.isValid() }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun encode(servers: List<McpServerConfig>): String {
        val arr = JSONArray()
        servers.filter { it.isValid() }.forEach { arr.put(it.toJson()) }
        return arr.toString()
    }

    fun upsert(servers: List<McpServerConfig>, server: McpServerConfig): List<McpServerConfig> {
        require(server.isValid()) { "invalid MCP server configuration" }
        val index = servers.indexOfFirst { it.id == server.id }
        return if (index >= 0) {
            servers.toMutableList().also { it[index] = server }
        } else {
            servers + server
        }
    }

    fun remove(servers: List<McpServerConfig>, id: String): List<McpServerConfig> =
        servers.filterNot { it.id == id }
}
