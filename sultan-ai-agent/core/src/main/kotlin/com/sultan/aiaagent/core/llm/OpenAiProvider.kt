package com.sultan.aiaagent.core.llm

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Headers
import okhttp3.OkHttpClient

/** OpenAI Responses API, stateless (`store: false`), over streaming HTTP. https://platform.openai.com/docs/ */
class OpenAiProvider(private val endpoint: Endpoint, client: OkHttpClient) : LlmProvider {
    override val id = ProviderId.OPENAI
    private val http = HttpJson(client)
    private val headers = Headers.headersOf("Authorization", "Bearer ${endpoint.secret}")

    override suspend fun listModels(): List<ModelInfo> =
        http.get(endpoint.url("/v1/models"), headers)["data"].arr().orEmpty()
            .mapNotNull { it.obj()?.get("id").str() }
            .filter { m -> CHAT_PREFIX.containsMatchIn(m) && NON_CHAT.none { m.contains(it) } }
            .sortedDescending().map { ModelInfo(it) }

    override suspend fun chat(request: LlmRequest, onText: (String) -> Unit): LlmResponse {
        val reasoning = !NON_REASONING.containsMatchIn(request.model)
        return try {
            send(request, reasoning, onText)
        } catch (e: LlmException) {
            // Custom or future non-reasoning models reject the encrypted-reasoning option before producing output.
            if (reasoning && e.kind == ErrorKind.BAD_REQUEST && e.message.orEmpty().contains("ncrypted")) send(request, false, onText)
            else throw e
        }
    }

    private suspend fun send(request: LlmRequest, reasoning: Boolean, onText: (String) -> Unit): LlmResponse {
        val items = sortedMapOf<Long, JsonObject>()
        var final: JsonObject? = null
        var refused: String? = null
        http.stream(endpoint.url("/v1/responses"), headers, body(request, reasoning)) { e ->
            when (e["type"].str()) {
                "response.output_text.delta" -> e["delta"].str()?.let(onText)
                "response.refusal.delta" -> refused = refused.orEmpty() + e["delta"].str().orEmpty()
                "response.output_item.done" -> e["item"].obj()?.let { items[e["output_index"].long() ?: items.size.toLong()] = it }
                "response.completed", "response.incomplete" -> final = e["response"].obj()
                "response.failed" -> throw failure(e["response"].obj()?.get("error").obj())
                "error" -> throw failure(e["error"].obj() ?: e)
            }
        }
        val response = final ?: throw LlmException(ErrorKind.NETWORK, "The connection closed before OpenAI finished")
        val output = response["output"].arr()?.takeIf { it.isNotEmpty() }?.mapNotNull { it.obj() } ?: items.values.toList()

        val text = output.filter { it["type"].str() == "message" }.flatMap { it["content"].arr().orEmpty() }
            .mapNotNull { it.obj() }.filter { it["type"].str() == "output_text" }.joinToString("") { it["text"].str().orEmpty() }
        val calls = output.filter { it["type"].str() == "function_call" }.map { c ->
            val args = c["arguments"].str().orEmpty().ifBlank { "{}" }
            val parsed = try { LenientJson.parseToJsonElement(args).obj() } catch (_: SerializationException) { null }
            ToolCall(
                c["call_id"].str().orEmpty(), c["name"].str().orEmpty(), parsed ?: JsonObject(emptyMap()),
                if (parsed == null) "The tool arguments were not valid JSON" else null,
            )
        }
        val incomplete = response["status"].str() == "incomplete"
        val why = response["incomplete_details"].obj()?.get("reason").str()
        val stop = when {
            incomplete && why == "content_filter" -> StopReason.REFUSED
            incomplete -> StopReason.MAX_TOKENS
            refused != null -> StopReason.REFUSED
            calls.isNotEmpty() -> StopReason.TOOL_USE
            else -> StopReason.COMPLETE
        }
        // Unstored reasoning items can only be replayed when they carry their encrypted content.
        val replay = output.filter { it["type"].str() != "reasoning" || it["encrypted_content"].str() != null }
        val u = response["usage"].obj()
        return LlmResponse(
            ChatMessage(
                Role.ASSISTANT, text, if (stop == StopReason.TOOL_USE) calls else emptyList(),
                raw = JsonArray(replay), rawProvider = id,
            ),
            stop,
            Usage(
                u?.get("input_tokens").long() ?: 0, u?.get("output_tokens").long() ?: 0,
                u?.get("input_tokens_details").obj()?.get("cached_tokens").long() ?: 0,
            ),
            id, response["model"].str() ?: request.model, refused ?: why,
        )
    }

    private fun failure(err: JsonObject?): LlmException {
        val kind = when (err?.get("code").str()) {
            "rate_limit_exceeded" -> ErrorKind.RATE_LIMIT
            "server_error", null -> ErrorKind.SERVER
            else -> ErrorKind.BAD_REQUEST
        }
        return LlmException(kind, err?.get("message").str() ?: "The OpenAI request failed")
    }

    private fun body(r: LlmRequest, reasoning: Boolean) = buildJsonObject {
        put("model", r.model)
        put("instructions", r.system)
        put("stream", true)
        put("store", false)
        put("max_output_tokens", r.maxTokens)
        if (reasoning) {
            putJsonArray("include") { add("reasoning.encrypted_content") }
            r.effort?.let { putJsonObject("reasoning") { put("effort", it) } }
        }
        if (r.tools.isNotEmpty()) putJsonArray("tools") {
            r.tools.forEach { t ->
                addJsonObject {
                    put("type", "function")
                    put("name", t.name)
                    put("description", t.description)
                    put("parameters", t.parameters)
                    put("strict", false)
                }
            }
        }
        put("input", buildJsonArray { r.messages.forEach { m -> input(m).forEach { add(it) } } })
    }

    private fun input(m: ChatMessage): List<JsonObject> = when (m.role) {
        Role.TOOL -> m.toolResults.map { t ->
            buildJsonObject {
                put("type", "function_call_output")
                put("call_id", t.callId)
                put("output", if (t.isError) "ERROR: ${t.content}" else t.content)
            }
        }
        Role.USER -> listOf(buildJsonObject {
            put("role", "user")
            putJsonArray("content") {
                m.images.forEach { img ->
                    addJsonObject { put("type", "input_image"); put("image_url", "data:${img.mimeType};base64,${img.base64}") }
                }
                if (m.text.isNotBlank()) addJsonObject { put("type", "input_text"); put("text", m.text) }
            }
        })
        Role.ASSISTANT ->
            if (m.rawProvider == id && m.raw != null) m.raw.arr().orEmpty().mapNotNull { it.obj() }
            else buildList {
                if (m.text.isNotBlank()) add(buildJsonObject { put("role", "assistant"); put("content", m.text) })
                m.toolCalls.forEach { c ->
                    add(buildJsonObject {
                        put("type", "function_call"); put("call_id", c.id); put("name", c.name); put("arguments", c.args.toString())
                    })
                }
            }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.openai.com"
        const val DEFAULT_MODEL = "gpt-6.1-terra"
        private val CHAT_PREFIX = Regex("^(gpt-|o\\d|chat)")
        private val NON_CHAT = listOf("audio", "realtime", "transcribe", "tts", "image", "embedding", "instruct", "search", "moderation")
        private val NON_REASONING = Regex("^(gpt-3|gpt-4|chat)")
    }
}
