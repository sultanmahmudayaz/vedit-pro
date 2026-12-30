package com.sultan.aiaagent.core.llm

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Headers
import okhttp3.OkHttpClient

/** Anthropic Messages API over streaming HTTP. https://docs.anthropic.com/ */
class ClaudeProvider(private val endpoint: Endpoint, client: OkHttpClient) : LlmProvider {
    override val id = ProviderId.CLAUDE
    private val http = HttpJson(client)

    private fun headers(fallback: Boolean = false) = Headers.Builder().apply {
        if (endpoint.viaProxy) add("Authorization", "Bearer ${endpoint.secret}") else add("x-api-key", endpoint.secret)
        add("anthropic-version", "2026-10-21")
        if (fallback) add("anthropic-beta", "server-side-fallback-2026-07-01")
    }.build()

    override suspend fun listModels(): List<ModelInfo> =
        http.get(endpoint.url("/v1/models?limit=100"), headers())["data"].arr().orEmpty().mapNotNull {
            val o = it.obj() ?: return@mapNotNull null
            val id = o["id"].str() ?: return@mapNotNull null
            ModelInfo(id, o["display_name"].str() ?: id)
        }

    override suspend fun chat(request: LlmRequest, onText: (String) -> Unit): LlmResponse {
        val fallback = FALLBACK_MODELS.any { request.model == it }
        val blocks = sortedMapOf<Int, Block>()
        var usage = Usage()
        var stop: String? = null
        var detail: String? = null
        var model = request.model
        var ended = false
        http.stream(endpoint.url("/v1/messages"), headers(fallback), body(request, fallback)) { e ->
            when (e["type"].str()) {
                "message_start" -> e["message"].obj()?.let { m ->
                    model = m["model"].str() ?: model
                    usage = readUsage(m["usage"].obj(), usage)
                }
                "content_block_start" -> {
                    val start = e["content_block"].obj() ?: return@stream
                    blocks[e["index"].long()!!.toInt()] = Block(start)
                    if (start["type"].str() == "text") start["text"].str()?.takeIf { it.isNotEmpty() }?.let(onText)
                }
                "content_block_delta" -> {
                    val d = e["delta"].obj() ?: return@stream
                    blocks[e["index"].long()!!.toInt()]?.append(d)
                    if (d["type"].str() == "text_delta") d["text"].str()?.let(onText)
                }
                "message_delta" -> {
                    val d = e["delta"].obj()
                    stop = d?.get("stop_reason").str() ?: stop
                    detail = d?.get("stop_details").obj()?.get("explanation").str() ?: detail
                    usage = readUsage(e["usage"].obj(), usage)
                }
                "message_stop" -> ended = true
                "error" -> {
                    val err = e["error"].obj()
                    val kind = when (err?.get("type").str()) {
                        "overloaded_error", "api_error" -> ErrorKind.SERVER
                        "rate_limit_error" -> ErrorKind.RATE_LIMIT
                        else -> ErrorKind.PROTOCOL
                    }
                    throw LlmException(kind, err?.get("message").str() ?: "The Claude stream failed")
                }
            }
        }
        if (!ended) throw LlmException(ErrorKind.NETWORK, "The connection closed before Claude finished")

        val built = withoutPreFallbackBlocks(blocks.values.toList())
        val calls = built.filter { it.type == "tool_use" }.map { it.toolCall() }
        val reason = when (stop) {
            "end_turn", "stop_sequence" -> StopReason.COMPLETE
            "tool_use" -> StopReason.TOOL_USE
            "max_tokens", "model_context_window_exceeded" -> StopReason.MAX_TOKENS
            "refusal" -> StopReason.REFUSED
            "schema_enforcement_failed" -> StopReason.INVALID_OUTPUT
            else -> StopReason.OTHER
        }
        val text = built.filter { it.type == "text" }.joinToString("") { it.text }
        return LlmResponse(
            ChatMessage(
                Role.ASSISTANT, text,
                // Calls from any other stop reason may be truncated and must not run.
                toolCalls = if (reason == StopReason.TOOL_USE) calls else emptyList(),
                raw = JsonArray(built.map { it.json() }), rawProvider = id,
            ),
            reason, usage, id, model, detail,
        )
    }

    /** Input counters exclude cached tokens on the wire; [Usage.inputTokens] is the total. */
    private fun readUsage(u: JsonObject?, old: Usage): Usage {
        if (u == null) return old
        val cached = u["cache_read_input_tokens"].long()
        val input = u["input_tokens"].long()
        return Usage(
            inputTokens = if (input != null) input + (cached ?: 0) + (u["cache_creation_input_tokens"].long() ?: 0) else old.inputTokens,
            outputTokens = u["output_tokens"].long() ?: old.outputTokens,
            cachedInputTokens = cached ?: old.cachedInputTokens,
        )
    }

    private fun body(r: LlmRequest, fallback: Boolean) = buildJsonObject {
        put("model", r.model)
        put("max_tokens", r.maxTokens)
        put("stream", true)
        putJsonObject("cache_control") { put("type", "ephemeral") }
        if (r.system.isNotBlank()) put("system", r.system)
        if (fallback) put("fallbacks", "default")
        r.effort?.let { putJsonObject("output_config") { put("effort", it) } }
        if (r.tools.isNotEmpty()) putJsonArray("tools") {
            r.tools.forEach { t ->
                addJsonObject {
                    put("name", t.name)
                    put("description", t.description)
                    put("eager_input_streaming", true)
                    put("input_schema", t.parameters)
                }
            }
        }
        put("messages", messages(r.messages))
    }

    private fun messages(messages: List<ChatMessage>) = buildJsonArray {
        messages.forEach { m ->
            addJsonObject {
                put("role", if (m.role == Role.ASSISTANT) "assistant" else "user")
                put("content", content(m))
            }
        }
    }

    private fun content(m: ChatMessage): JsonElement {
        if (m.role == Role.ASSISTANT && m.rawProvider == id && m.raw != null) return m.raw
        return buildJsonArray {
            m.toolResults.forEach { t ->
                addJsonObject {
                    put("type", "tool_result")
                    put("tool_use_id", t.callId)
                    put("content", t.content.ifEmpty { "(empty)" })
                    if (t.isError) put("is_error", true)
                }
            }
            m.images.forEach { img ->
                addJsonObject {
                    put("type", "image")
                    putJsonObject("source") {
                        put("type", "base64"); put("media_type", img.mimeType); put("data", img.base64)
                    }
                }
            }
            if (m.text.isNotBlank()) addJsonObject { put("type", "text"); put("text", m.text) }
            m.toolCalls.forEach { c ->
                addJsonObject {
                    put("type", "tool_use"); put("id", c.id); put("name", c.name); put("input", c.args)
                }
            }
        }
    }

    /** Accumulates one streamed content block. */
    private class Block(private val start: JsonObject) {
        val type = start["type"].str().orEmpty()
        private val body = StringBuilder(
            when (type) { "text" -> start["text"].str().orEmpty(); "thinking" -> start["thinking"].str().orEmpty(); else -> "" }
        )
        private val signature = StringBuilder(start["signature"].str().orEmpty())
        val text get() = body.toString()

        fun append(d: JsonObject) {
            when (d["type"].str()) {
                "text_delta" -> body.append(d["text"].str().orEmpty())
                "thinking_delta" -> body.append(d["thinking"].str().orEmpty())
                "input_json_delta" -> body.append(d["partial_json"].str().orEmpty())
                "signature_delta" -> signature.append(d["signature"].str().orEmpty())
            }
        }

        private fun parsedInput(): JsonObject? {
            if (body.isBlank()) return start["input"].obj() ?: JsonObject(emptyMap())
            return try { LenientJson.parseToJsonElement(text).obj() } catch (_: SerializationException) { null }
        }

        fun toolCall(): ToolCall {
            val input = parsedInput()
            return ToolCall(
                start["id"].str().orEmpty(), start["name"].str().orEmpty(), input ?: JsonObject(emptyMap()),
                if (input == null) "The tool arguments were not valid JSON" else null,
            )
        }

        fun json(): JsonObject = when (type) {
            "text" -> JsonObject(mapOf("type" to JsonPrimitive("text"), "text" to JsonPrimitive(text)))
            "thinking" -> JsonObject(start + mapOf("thinking" to JsonPrimitive(text), "signature" to JsonPrimitive(signature.toString())))
            "tool_use" -> JsonObject(start - "eager_input_streaming" + ("input" to (parsedInput() ?: JsonObject(emptyMap()))))
            else -> start
        }
    }

    /**
     * After a server-side model fallback, reasoning and tool calls of the declined attempt must be neither run nor
     * echoed. The fallback marker itself stays in place.
     */
    private fun withoutPreFallbackBlocks(blocks: List<Block>): List<Block> {
        val boundary = blocks.indexOfLast { it.type == "fallback" }
        val kept = if (boundary < 0) blocks
        else blocks.filterIndexed { i, b -> i >= boundary || b.type == "text" || b.type == "fallback" }
        return kept.filter { it.type != "text" || it.text.isNotBlank() }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.anthropic.com"
        const val DEFAULT_MODEL = "claude-opus-5-6"
        private val FALLBACK_MODELS = setOf(
            "claude-fable-5-2", "claude-fable-5-1", "claude-opus-5-6", "claude-opus-5-5", "claude-opus-5",
            "claude-sonnet-5-6", "claude-sonnet-5-5",
        )
    }
}
