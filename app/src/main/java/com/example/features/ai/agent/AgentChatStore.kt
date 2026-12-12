package com.example.features.ai.agent

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One saved Yosan AI conversation: what the user saw, and the model context to continue it. */
data class SavedChat(
    val id: String,
    val title: String,
    val updatedAt: Long,
    /** Shown lines: role "user" or "assistant" (assistant lines include change-card summaries). */
    val lines: List<Pair<String, String>>,
    val history: List<AgentContent>
)

/**
 * Chat history for one user, kept only on this phone in the app's private storage (one folder per
 * user database key, so profiles never see each other's chats). Never sent to the server.
 */
class AgentChatStore(private val root: File) {

    companion object {
        const val MAX_CHATS = 30
        private val SAFE_KEY = Regex("[^a-zA-Z0-9_]")

        fun forUser(context: Context, userKey: String): AgentChatStore =
            AgentChatStore(File(File(context.filesDir, "ai_chats"), SAFE_KEY.replace(userKey, "_").ifBlank { "guest" }))
    }

    private fun fileFor(id: String) = File(root, SAFE_KEY.replace(id, "_") + ".json")

    @Synchronized
    fun save(chat: SavedChat) {
        root.mkdirs()
        val json = JSONObject()
            .put("id", chat.id)
            .put("title", chat.title)
            .put("updatedAt", chat.updatedAt)
            .put("lines", JSONArray(chat.lines.map { JSONObject().put("role", it.first).put("text", it.second) }))
            .put("history", JSONArray(chat.history.map { AgentWire.contentJson(it) }))
        val target = fileFor(chat.id)
        val tmp = File(root, target.name + ".tmp")
        tmp.writeText(json.toString())
        if (!tmp.renameTo(target)) {
            target.delete()
            tmp.renameTo(target)
        }
        prune()
    }

    @Synchronized
    fun load(id: String): SavedChat? = runCatching {
        val json = JSONObject(fileFor(id).readText())
        val lines = json.optJSONArray("lines") ?: JSONArray()
        val history = json.optJSONArray("history") ?: JSONArray()
        SavedChat(
            id = json.getString("id"),
            title = json.optString("title"),
            updatedAt = json.optLong("updatedAt"),
            lines = (0 until lines.length()).mapNotNull { i -> lines.optJSONObject(i)?.let { it.optString("role") to it.optString("text") } },
            history = (0 until history.length()).mapNotNull { i -> history.optJSONObject(i)?.let { AgentWire.parseSaved(it) } }
        )
    }.getOrNull()

    /** Newest first, without loading the messages. */
    @Synchronized
    fun list(): List<SavedChat> = (root.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray())
        .mapNotNull { f ->
            runCatching {
                val json = JSONObject(f.readText())
                SavedChat(json.getString("id"), json.optString("title"), json.optLong("updatedAt"), emptyList(), emptyList())
            }.getOrNull()
        }
        .sortedByDescending { it.updatedAt }

    @Synchronized
    fun delete(id: String) {
        fileFor(id).delete()
    }

    private fun prune() {
        list().drop(MAX_CHATS).forEach { fileFor(it.id).delete() }
    }
}
