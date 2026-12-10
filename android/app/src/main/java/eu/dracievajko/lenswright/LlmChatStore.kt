package eu.dracievajko.lenswright

import android.content.Context
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

data class ChatTurnRecord(
    val role: String,
    val content: String,
    val done: Boolean = true,
    val thinking: String = "",
    val imageBase64: String? = null,
)

data class ChatConversation(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val messages: List<ChatTurnRecord>,
)

/**
 * Conversation persistence for the local chat. One JSON file per conversation
 * so a crash never truncates the whole history.
 */
object LlmChatStore {
    private const val DIR = "llm-chats"

    private fun dir(ctx: Context): File = File(ctx.filesDir, DIR).apply { mkdirs() }

    @Synchronized
    fun list(ctx: Context): List<ChatConversation> =
        dir(ctx).listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.mapNotNull { runCatching { readFile(it) }.getOrNull() }
            ?.sortedByDescending { it.updatedAt }
            ?: emptyList()

    @Synchronized
    fun load(ctx: Context, id: String): ChatConversation? {
        val file = File(dir(ctx), "${safeId(id)}.json")
        if (!file.isFile) return null
        return runCatching { readFile(file) }.getOrNull()
    }

    @Synchronized
    fun save(ctx: Context, conversation: ChatConversation) {
        val file = File(dir(ctx), "${safeId(conversation.id)}.json")
        val obj = JSONObject()
            .put("id", conversation.id)
            .put("title", conversation.title)
            .put("updated_at", conversation.updatedAt)
            .put("messages", JSONArray().also { arr ->
                for (m in conversation.messages) {
                    arr.put(
                        JSONObject()
                            .put("role", m.role)
                            .put("content", m.content)
                            .put("done", m.done)
                            .put("thinking", m.thinking),
                    )
                }
            })
        file.writeText(obj.toString())
    }

    @Synchronized
    fun delete(ctx: Context, id: String) {
        File(dir(ctx), "${safeId(id)}.json").delete()
    }

    fun newId(): String = UUID.randomUUID().toString().take(8)

    fun titleOf(messages: List<ChatTurnRecord>): String =
        messages.firstOrNull { it.role == "user" }?.content
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.take(60)
            ?.ifBlank { "Untitled chat" }
            ?: "Untitled chat"

    private fun readFile(file: File): ChatConversation {
        val obj = JSONObject(file.readText())
        val messages = obj.optJSONArray("messages") ?: JSONArray()
        val out = ArrayList<ChatTurnRecord>(messages.length())
        for (i in 0 until messages.length()) {
            val m = messages.optJSONObject(i) ?: continue
            out.add(
                ChatTurnRecord(
                    role = m.optString("role", "assistant"),
                    content = m.optString("content", ""),
                    done = m.optBoolean("done", true),
                    thinking = m.optString("thinking", ""),
                ),
            )
        }
        return ChatConversation(
            id = obj.optString("id", file.nameWithoutExtension),
            title = obj.optString("title", "Untitled chat"),
            updatedAt = obj.optLong("updated_at", file.lastModified()),
            messages = out,
        )
    }

    private fun safeId(id: String): String =
        id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifBlank { "chat" }
}
