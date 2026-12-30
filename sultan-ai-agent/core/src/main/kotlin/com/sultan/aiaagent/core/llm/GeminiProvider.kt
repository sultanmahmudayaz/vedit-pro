package com.sultan.aiaagent.core.llm

import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Headers
import okhttp3.OkHttpClient

/** Google Gemini generateContent API over streaming HTTP. https://ai.google.dev/ */
class GeminiProvider(private val endpoint: Endpoint, client: OkHttpClient) : LlmProvider {
    override val id = ProviderId.GEMINI
    private val http = HttpJson(client)

    // The key goes in a header, never in the URL, so it cannot leak through logs.
    private val headers =
        if (endpoint.viaProxy) Headers.headersOf("Authorization", "Bearer ${endpoint.secret}")
        else Headers.headersOf("x-goog-api-key", endpoint.secret)

    override suspend fun listModels(): List<ModelInfo> =
        http.get(endpoint.url("/v1beta/models?pageSize=200"), headers)["models"].arr().orEmpty().mapNotNull {
            val o = it.obj() ?: return@mapNotNull null
            if (o["supportedGenerationMethods"].arr().orEmpty().none { m -> m.str() == "generateContent" }) return@mapNotNull null
            val name = o["name"].str()?.removePrefix("models/") ?: return@mapNotNull null
            if (!name.startsWith("gemini") || NON_CHAT.any { n -> name.contains(n) }) return@mapNotNull null
            ModelInfo(name, o["displayName"].str() ?: name)
        }

    override suspend fun chat(request: LlmRequest, onText: (String) -> Unit): LlmResponse {
        val parts = mutableListOf<JsonObject>()
        var usage = Usage()
        var finish: String? = null
        var blocked: String? = null
        var model = request.model
        http.stream(endpoint.url("/v1beta/models/${request.model}:streamGenerateContent?alt=sse"), headers, body(request)) { e ->
            e["error"].obj()?.let { throw LlmException(ErrorKind.SERVER, it["message"].str() ?: "The Gemini stream failed") }
            model = e["modelVersion"].str() ?: model
            blocked = e["promptFeedback"].obj()?.get("blockReason").str() ?: blocked
            e["usageMetadata"].obj()?.let { u ->
                usage = Usage(
                    u["promptTokenCount"].long() ?: usage.inputTokens,
                    (u["candidatesTokenCount"].long() ?: 0) + (u["thoughtsTokenCount"].long() ?: 0),
                    u["cachedContentTokenCount"].long() ?: 0,
                )
            }
            val candidate = e["candidates"].arr()?.firstOrNull().obj() ?: return@stream
            finish = candidate["finishReason"].str() ?: finish
            candidate["content"].obj()?.get("parts").arr().orEmpty().mapNotNull { it.obj() }.forEach { p ->
                parts += p
                if (!p.isThought()) p["text"].str()?.takeIf { it.isNotEmpty() }?.let(onText)
            }
        }
        if (finish == null && blocked == null) throw LlmException(ErrorKind.NETWORK, "The connection closed before Gemini finished")

        // Older models omit call ids; a generated one is used internally and not sent back to them.
        val calls = parts.mapNotNull { it["functionCall"].obj() }.map { c ->
            ToolCall(
                c["id"].str() ?: (LOCAL_ID + UUID.randomUUID().toString().take(12)),
                c["name"].str().orEmpty(), c["args"].obj() ?: JsonObject(emptyMap()),
            )
        }
        val stop = when {
            blocked != null -> StopReason.REFUSED
            finish == "MAX_TOKENS" -> StopReason.MAX_TOKENS
            finish in setOf("SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII") -> StopReason.REFUSED
            finish in setOf("MALFORMED_FUNCTION_CALL", "UNEXPECTED_TOOL_CALL") -> StopReason.INVALID_OUTPUT
            calls.isNotEmpty() -> StopReason.TOOL_USE
            finish == "STOP" -> StopReason.COMPLETE
            else -> StopReason.OTHER
        }
        return LlmResponse(
            ChatMessage(
                Role.ASSISTANT,
                parts.filterNot { it.isThought() }.joinToString("") { it["text"].str().orEmpty() },
                if (stop == StopReason.TOOL_USE) calls else emptyList(),
                raw = JsonArray(parts), rawProvider = id,
            ),
            stop, usage, id, model, blocked ?: finish,
        )
    }

    private fun JsonObject.isThought() = (this["thought"] as? JsonPrimitive)?.booleanOrNull == true

    private fun body(r: LlmRequest) = buildJsonObject {
        if (r.system.isNotBlank()) putJsonObject("systemInstruction") {
            putJsonArray("parts") { addJsonObject { put("text", r.system) } }
        }
        putJsonObject("generationConfig") { put("maxOutputTokens", r.maxTokens) }
        if (r.tools.isNotEmpty()) putJsonArray("tools") {
            addJsonObject {
                putJsonArray("functionDeclarations") {
                    r.tools.forEach { t ->
                        addJsonObject {
                            put("name", t.name)
                            put("description", t.description)
                            // Gemini rejects an object schema without properties.
                            if (t.parameters["properties"].obj().orEmpty().isNotEmpty()) put("parameters", geminiSchema(t.parameters))
                        }
                    }
                }
            }
        }
        put("contents", buildJsonArray {
            r.messages.forEach { m ->
                addJsonObject {
                    put("role", if (m.role == Role.ASSISTANT) "model" else "user")
                    put("parts", parts(m))
                }
            }
        })
    }

    /** Gemini accepts an OpenAPI subset without `additionalProperties`. */
    private fun geminiSchema(o: JsonObject): JsonObject = JsonObject(o.filterKeys { it != "additionalProperties" }.mapValues { (k, v) ->
        when {
            k == "properties" -> JsonObject(v.obj().orEmpty().mapValues { (_, p) -> p.obj()?.let(::geminiSchema) ?: p })
            v is JsonObject -> geminiSchema(v)
            else -> v
        }
    })

    private fun parts(m: ChatMessage): JsonArray {
        if (m.role == Role.ASSISTANT && m.rawProvider == id && m.raw is JsonArray && m.raw.isNotEmpty()) return m.raw
        return buildJsonArray {
            m.images.forEach { img ->
                addJsonObject { putJsonObject("inlineData") { put("mimeType", img.mimeType); put("data", img.base64) } }
            }
            if (m.text.isNotBlank()) addJsonObject { put("text", m.text) }
            m.toolCalls.forEachIndexed { i, c ->
                addJsonObject {
                    putJsonObject("functionCall") {
                        put("name", c.name)
                        if (!c.id.startsWith(LOCAL_ID)) put("id", c.id)
                        put("args", c.args)
                    }
                    // Documented placeholder for calls that another model produced.
                    if (i == 0) put("thoughtSignature", "skip_thought_signature_validator")
                }
            }
            m.toolResults.forEach { t ->
                addJsonObject {
                    putJsonObject("functionResponse") {
                        put("name", t.name)
                        if (!t.callId.startsWith(LOCAL_ID)) put("id", t.callId)
                        putJsonObject("response") { put(if (t.isError) "error" else "result", t.content) }
                    }
                }
            }
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com"
        const val DEFAULT_MODEL = "gemini-flash-latest"
        private const val LOCAL_ID = "gcall_"
        private val NON_CHAT = listOf("embedding", "image", "tts", "audio", "live", "robotics", "computer-use")
    }
}
