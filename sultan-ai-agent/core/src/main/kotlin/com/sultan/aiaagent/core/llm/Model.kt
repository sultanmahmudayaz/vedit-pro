package com.sultan.aiaagent.core.llm

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

enum class ProviderId(val label: String) {
    CLAUDE("Anthropic Claude"),
    OPENAI("OpenAI"),
    GEMINI("Google Gemini"),
    LOCAL("Local AI"),
}

enum class Role { USER, ASSISTANT, TOOL }

/** [argsError] is set when the model produced arguments that are not a JSON object; the call must then not run. */
data class ToolCall(val id: String, val name: String, val args: JsonObject, val argsError: String? = null)

data class ToolResult(val callId: String, val name: String, val content: String, val isError: Boolean = false)

data class ImageData(val mimeType: String, val base64: String)

/**
 * Provider-neutral message. [raw] keeps the provider's own representation of an assistant turn (thinking blocks,
 * signatures...) and is replayed verbatim to the same provider only.
 */
data class ChatMessage(
    val role: Role,
    val text: String = "",
    val toolCalls: List<ToolCall> = emptyList(),
    val toolResults: List<ToolResult> = emptyList(),
    val images: List<ImageData> = emptyList(),
    val raw: JsonElement? = null,
    val rawProvider: ProviderId? = null,
) {
    companion object {
        fun user(text: String, images: List<ImageData> = emptyList()) = ChatMessage(Role.USER, text, images = images)
        fun assistant(text: String) = ChatMessage(Role.ASSISTANT, text)
        fun tools(results: List<ToolResult>) = ChatMessage(Role.TOOL, toolResults = results)
    }
}

data class ToolSpec(val name: String, val description: String, val parameters: JsonObject)

data class LlmRequest(
    val model: String,
    val system: String,
    val messages: List<ChatMessage>,
    val tools: List<ToolSpec> = emptyList(),
    val maxTokens: Int = 16_000,
    /** Provider-specific reasoning effort; null keeps the provider default. */
    val effort: String? = null,
)

enum class StopReason { COMPLETE, TOOL_USE, MAX_TOKENS, REFUSED, INVALID_OUTPUT, OTHER }

data class Usage(val inputTokens: Long = 0, val outputTokens: Long = 0, val cachedInputTokens: Long = 0) {
    operator fun plus(o: Usage) =
        Usage(inputTokens + o.inputTokens, outputTokens + o.outputTokens, cachedInputTokens + o.cachedInputTokens)
}

data class LlmResponse(
    val message: ChatMessage,
    val stop: StopReason,
    val usage: Usage,
    val provider: ProviderId,
    val model: String,
    val detail: String? = null,
)

data class ModelInfo(val id: String, val displayName: String = id)

enum class ErrorKind { AUTH, RATE_LIMIT, NETWORK, TIMEOUT, SERVER, BAD_REQUEST, NOT_FOUND, NOT_CONFIGURED, LOCAL_MODEL, PROTOCOL }

class LlmException(
    val kind: ErrorKind,
    message: String,
    val status: Int? = null,
    val retryAfterMs: Long? = null,
    cause: Throwable? = null,
) : Exception(message, cause) {
    val transient get() = kind in setOf(ErrorKind.RATE_LIMIT, ErrorKind.NETWORK, ErrorKind.TIMEOUT, ErrorKind.SERVER)
}

interface LlmProvider {
    val id: ProviderId

    /** Streams visible text to [onText] and returns the completed turn. Cancelling the coroutine aborts the request. */
    suspend fun chat(request: LlmRequest, onText: (String) -> Unit): LlmResponse

    suspend fun listModels(): List<ModelInfo>
}

/** Rates in USD per million tokens. */
data class ModelPrice(val input: Double, val output: Double, val cachedInput: Double = input) {
    fun cost(u: Usage) =
        ((u.inputTokens - u.cachedInputTokens).coerceAtLeast(0) * input + u.cachedInputTokens * cachedInput +
            u.outputTokens * output) / 1_000_000.0
}

object Pricing {
    /**
     * Only list prices taken from the provider's own documentation are bundled (Anthropic, December 2026). OpenAI and
     * Gemini rates are entered by the user in Provider Settings, so the app never shows an invented cost.
     */
    private val claude = mapOf(
        "claude-fable-5-2" to ModelPrice(8.0, 40.0, 0.20),
        "claude-opus-5-6" to ModelPrice(4.0, 20.0, 0.20),
        "claude-opus-5-5" to ModelPrice(4.0, 20.0, 0.20),
        "claude-sonnet-5-6" to ModelPrice(2.0, 10.0, 0.10),
        "claude-sonnet-5-5" to ModelPrice(2.0, 10.0, 0.10),
        "claude-haiku-5-5" to ModelPrice(0.10, 0.50),
        "claude-haiku-4-5" to ModelPrice(1.0, 5.0),
    )

    fun of(provider: ProviderId, model: String, userPrice: ModelPrice?): ModelPrice? =
        userPrice ?: if (provider == ProviderId.CLAUDE) claude[model] else null
}
