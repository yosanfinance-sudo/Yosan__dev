package com.example.features.ai.agent

/** The AI provider an API key belongs to, told apart by the key's well-known prefix. */
enum class AiKeyProvider(val wireName: String, val label: String) {
    GEMINI("gemini", "Google Gemini"),
    CLAUDE("claude", "Anthropic Claude"),
    OPENAI("openai", "OpenAI"),
    GROQ("groq", "Groq");

    companion object {
        /** Null when the prefix is not one we know. */
        fun detect(apiKey: String?): AiKeyProvider? {
            val key = apiKey?.trim().orEmpty()
            return when {
                key.startsWith("sk-ant-") -> CLAUDE
                key.startsWith("gsk_") -> GROQ
                key.startsWith("AIza") -> GEMINI
                key.startsWith("sk-") -> OPENAI
                else -> null
            }
        }

        /** Keys with an unknown prefix are tried as Gemini keys, as before. */
        fun of(apiKey: String?): AiKeyProvider = detect(apiKey) ?: GEMINI
    }
}
