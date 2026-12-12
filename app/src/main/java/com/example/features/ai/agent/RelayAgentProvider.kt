package com.example.features.ai.agent

import android.content.Context
import com.example.data.remote.ApiClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Function calling through the Yosan server's /api/agent relay, with the user's own key for
 * Gemini, Claude or OpenAI. The server only forwards the turn; tools run in [AgentSession] on the phone.
 */
class RelayAgentProvider(
    private val context: Context,
    private val apiKey: String,
    private val provider: AiKeyProvider = AiKeyProvider.of(apiKey)
) : AiProvider {

    /** The model the server reported for the last turn, shown in the chat's step list. */
    @Volatile
    private var lastModel: String? = null

    override val displayName: String
        get() = lastModel?.let { "${provider.label} · $it" } ?: provider.label

    override suspend fun nextTurn(history: List<AgentContent>, tools: List<ToolSpec>): AgentContent {
        val body = AgentWire.request(apiKey, provider, history, tools).toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val response = try {
            ApiClient.getAuthApi(context).agentTurn(body)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            throw AiProviderException(
                if (e is java.io.InterruptedIOException) "${provider.label} took too long to answer. Try again, or ask a shorter question."
                else "Could not reach the Yosan server. Check your internet connection and try again."
            )
        }
        val text = (if (response.isSuccessful) response.body() else response.errorBody())?.use { it.string() }.orEmpty()
        val json = runCatching { JSONObject(text) }.getOrNull()
        if (!response.isSuccessful || json == null || !json.optBoolean("success", false)) {
            val message = json?.optString("message")?.takeIf { it.isNotBlank() }
                ?: when (response.code()) {
                    429 -> "Too many AI requests. Please wait a few minutes."
                    502, 503, 504 -> "The Yosan server is starting up or busy. Try again in a minute."
                    else -> "The AI is unavailable right now (${response.code()})."
                }
            // The provider's own words help with key and billing problems
            val detail = json?.optString("detail")?.takeIf { it.isNotBlank() }
            throw AiProviderException(if (detail != null) "$message\n\n${provider.label} said: $detail" else message)
        }
        lastModel = json.optString("model").takeIf { it.isNotBlank() } ?: lastModel
        return AgentWire.parseContent(json.optJSONObject("content"))
    }
}

/**
 * JSON shapes sent to /api/agent: Gemini-style contents and function declarations, plus call ids and
 * raw provider blocks. The server converts them for Claude and OpenAI.
 */
object AgentWire {

    fun request(apiKey: String, provider: AiKeyProvider, history: List<AgentContent>, tools: List<ToolSpec>): JSONObject = JSONObject()
        .put("apiKey", apiKey)
        .put("provider", provider.wireName)
        .put("contents", JSONArray(history.map { contentJson(it) }))
        .put("functionDeclarations", JSONArray(tools.map {
            JSONObject().put("name", it.name).put("description", it.description).put("parameters", toJson(it.parameters))
        }))

    fun contentJson(content: AgentContent): JSONObject = JSONObject()
        .put("role", if (content.role == AgentContent.Role.MODEL) "model" else "user")
        .put("parts", JSONArray(content.parts.map { part ->
            when (part) {
                is AgentPart.Text -> JSONObject().put("text", part.text).also { o -> part.signature?.let { o.put("thoughtSignature", it) } }
                is AgentPart.ToolCall -> JSONObject()
                    .put("functionCall", JSONObject().put("name", part.name).put("args", toJson(part.args))
                        .also { c -> part.id?.let { c.put("id", it) } })
                    .also { o -> part.signature?.let { o.put("thoughtSignature", it) } }
                is AgentPart.ToolResult -> JSONObject()
                    .put("functionResponse", JSONObject().put("name", part.name).put("response", toJson(part.response))
                        .also { r -> part.id?.let { r.put("id", it) } })
                is AgentPart.Raw -> JSONObject().put("raw", part.json)
            }
        }))

    /** Reads a content written by [contentJson] (either role), for chat history saved on the phone. */
    fun parseSaved(content: JSONObject): AgentContent {
        val role = if (content.optString("role") == "model") AgentContent.Role.MODEL else AgentContent.Role.USER
        if (role == AgentContent.Role.MODEL) return parseContent(content)
        val parts = mutableListOf<AgentPart>()
        val arr = content.optJSONArray("parts") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            val res = p.optJSONObject("functionResponse")
            when {
                res != null -> parts += AgentPart.ToolResult(
                    res.optString("name"),
                    fromJson(res.optJSONObject("response") ?: JSONObject()),
                    res.optString("id").takeIf { it.isNotBlank() }
                )
                p.has("text") -> parts += AgentPart.Text(p.optString("text"))
            }
        }
        return AgentContent(role, parts)
    }

    fun parseContent(content: JSONObject?): AgentContent {
        val parts = mutableListOf<AgentPart>()
        val arr = content?.optJSONArray("parts") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            val signature = p.optString("thoughtSignature").takeIf { it.isNotBlank() }
            val call = p.optJSONObject("functionCall")
            when {
                call != null -> parts += AgentPart.ToolCall(
                    call.optString("name"),
                    fromJson(call.optJSONObject("args") ?: JSONObject()),
                    signature,
                    call.optString("id").takeIf { it.isNotBlank() }
                )
                p.has("text") -> parts += AgentPart.Text(p.optString("text"), signature)
                p.optString("raw").isNotBlank() -> parts += AgentPart.Raw(p.optString("raw"))
            }
        }
        return AgentContent(AgentContent.Role.MODEL, parts)
    }

    fun toJson(value: Any?): Any = when (value) {
        null -> JSONObject.NULL
        is Map<*, *> -> JSONObject().also { o -> value.forEach { (k, v) -> o.put(k.toString(), toJson(v)) } }
        is Collection<*> -> JSONArray().also { a -> value.forEach { a.put(toJson(it)) } }
        is Array<*> -> JSONArray().also { a -> value.forEach { a.put(toJson(it)) } }
        is Double -> if (value.isNaN() || value.isInfinite()) JSONObject.NULL else value
        is Float -> value.toDouble()
        is Number, is Boolean, is String -> value
        else -> value.toString()
    }

    fun fromJson(obj: JSONObject): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            out[k] = unwrap(obj.opt(k))
        }
        return out
    }

    private fun unwrap(v: Any?): Any? = when (v) {
        null, JSONObject.NULL -> null
        is JSONObject -> fromJson(v)
        is JSONArray -> (0 until v.length()).map { unwrap(v.opt(it)) }
        else -> v
    }
}
