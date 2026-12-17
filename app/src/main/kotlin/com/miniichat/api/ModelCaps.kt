package com.miniichat.api

/**
 * What a model accepts in the request body. Reasoning models (OpenAI o-series, GPT-5, …)
 * reject `temperature` with HTTP 400, so it must be left out for them.
 *
 * Pure Kotlin (no Android types) so it can be unit tested on the JVM.
 */
object ModelCaps {
    /** Model families known to reject a custom temperature. Matched against the id without vendor prefix. */
    private val NO_TEMPERATURE = listOf(
        Regex("^o\\d([-.:].*)?$"),               // o1, o1-mini, o3, o3-pro, o4-mini, …
        Regex("^gpt-5(?!.*chat)([-.:].*)?$"),     // gpt-5, gpt-5-mini, gpt-5.1 … (gpt-5-chat accepts it)
        Regex("^codex-.*$"),
        Regex("^computer-use-.*$"),
        Regex("^deepseek-reasoner$"),            // ignores it; some proxies reject it
    )

    /** Strip "openai/", "models/" or similar prefixes (OpenRouter, Gemini shim, …). */
    fun baseId(modelId: String): String = modelId.trim().lowercase().substringAfterLast('/')

    fun supportsTemperature(modelId: String, learnedUnsupported: Collection<String> = emptyList()): Boolean {
        if (learnedUnsupported.any { it.equals(modelId, ignoreCase = true) }) return false
        val id = baseId(modelId)
        return NO_TEMPERATURE.none { it.matches(id) }
    }

    /**
     * Temperature to send, or null to omit the field.
     * @param requested assistant override or global value; null = "use the model's default"
     */
    fun effectiveTemperature(modelId: String, requested: Float?, learnedUnsupported: Collection<String> = emptyList()): Float? =
        requested?.takeIf { supportsTemperature(modelId, learnedUnsupported) }

    /** true if an HTTP error body says the temperature parameter was the problem. */
    fun isTemperatureRejection(status: Int, body: String): Boolean {
        if (status != 400 && status != 422) return false
        val b = body.lowercase()
        return "temperature" in b && (
            "unsupported" in b || "not support" in b || "does not support" in b ||
            "only the default" in b || "invalid" in b || "not allowed" in b || "unknown" in b ||
            "unrecognized" in b || "deprecated" in b)
    }
}
