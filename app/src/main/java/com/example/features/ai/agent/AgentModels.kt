package com.example.features.ai.agent

/**
 * Provider-neutral shapes for the agent conversation, used for Gemini, Claude and OpenAI alike.
 */
sealed class AgentPart {
    /** [signature] is provider data (Gemini thought signature) that must be sent back unchanged. */
    data class Text(val text: String, val signature: String? = null) : AgentPart()
    /** [id] pairs the call with its result (Claude and OpenAI); Gemini sends none. */
    data class ToolCall(val name: String, val args: Map<String, Any?>, val signature: String? = null, val id: String? = null) : AgentPart()
    data class ToolResult(val name: String, val response: Map<String, Any?>, val id: String? = null) : AgentPart()
    /** Provider data the app never reads or shows (Claude thinking blocks), sent back exactly as received. */
    data class Raw(val json: String) : AgentPart()
}

data class AgentContent(val role: Role, val parts: List<AgentPart>) {
    enum class Role { USER, MODEL }
}

/** A tool the model may call. [parameters] is a JSON-schema object (type/properties/required). */
data class ToolSpec(
    val name: String,
    val description: String,
    val parameters: Map<String, Any?>,
    val isWrite: Boolean
)

interface AiProvider {
    /** Sends the whole conversation and returns the model's next turn. Throws [AiProviderException]. */
    suspend fun nextTurn(history: List<AgentContent>, tools: List<ToolSpec>): AgentContent

    /** Provider and model for the chat's step list, e.g. "Groq · openai/gpt-oss-120b". */
    val displayName: String get() = "AI"
}

/**
 * One line of the chat's step list: what the agent did, in plain words. Built from tool names,
 * the model's arguments and counts only; never from statement or SMS text.
 */
data class AgentTraceStep(
    val title: String,
    val detail: String? = null,
    val durationMs: Long? = null,
    val isError: Boolean = false
)

class AiProviderException(message: String) : Exception(message)

/**
 * A write the model asked for, computed by the app (never by the model) and shown to the user as a
 * confirmation card. Nothing changes until [AgentToolbox.commit] runs it.
 */
data class ProposedChange(
    val id: String = java.util.UUID.randomUUID().toString(),
    val toolName: String,
    val title: String,
    val summaryLines: List<String>,
    /** Sample rows (dates, amounts, descriptions) so the user can check what matches. Shown locally only. */
    val sampleLines: List<String> = emptyList(),
    val affectedCount: Int = 0,
    internal val apply: suspend () -> Map<String, Any?>
)

/** One step of the agent after a user message or a confirmation. */
sealed class AgentStep {
    data class Reply(val text: String) : AgentStep()
    data class NeedsConfirmation(val change: ProposedChange) : AgentStep()
    data class Failed(val message: String) : AgentStep()
}
