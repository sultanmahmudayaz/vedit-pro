package com.sultan.aiaagent.core.local

import com.sultan.aiaagent.core.llm.ChatMessage
import com.sultan.aiaagent.core.llm.ErrorKind
import com.sultan.aiaagent.core.llm.LenientJson
import com.sultan.aiaagent.core.llm.LlmException
import com.sultan.aiaagent.core.llm.LlmProvider
import com.sultan.aiaagent.core.llm.LlmRequest
import com.sultan.aiaagent.core.llm.LlmResponse
import com.sultan.aiaagent.core.llm.ModelInfo
import com.sultan.aiaagent.core.llm.ProviderId
import com.sultan.aiaagent.core.llm.Role
import com.sultan.aiaagent.core.llm.StopReason
import com.sultan.aiaagent.core.llm.ToolCall
import com.sultan.aiaagent.core.llm.ToolSpec
import com.sultan.aiaagent.core.llm.Usage
import java.util.UUID
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

data class LocalTurn(val role: String, val content: String)

data class LocalResult(val text: String, val promptTokens: Int, val generatedTokens: Int, val truncated: Boolean)

/** On-device inference. Implemented with llama.cpp in the Android app. */
interface LocalEngine {
    suspend fun generate(model: String, turns: List<LocalTurn>, maxTokens: Int, onToken: (String) -> Unit): LocalResult
    suspend fun installedModels(): List<ModelInfo>
}

/** Lets a small GGUF model use the same agent tools through a JSON convention instead of native function calling. */
class LocalProvider(private val engine: LocalEngine) : LlmProvider {
    override val id = ProviderId.LOCAL

    override suspend fun listModels() = engine.installedModels()

    override suspend fun chat(request: LlmRequest, onText: (String) -> Unit): LlmResponse {
        if (request.messages.any { it.images.isNotEmpty() }) {
            throw LlmException(ErrorKind.LOCAL_MODEL, "The local model cannot read images. Choose a cloud provider for this.")
        }
        val filter = VisibleText(onText)
        val result = engine.generate(request.model, turns(request), request.maxTokens.coerceAtMost(1024), filter::accept)
        val clean = result.text.replace(THINK, "").substringBefore("<think>").trim()
        val names = request.tools.mapTo(HashSet()) { it.name }
        val found = if (result.truncated) null else extractCall(clean, names)
        val answer = if (found == null) unwrap(clean) else ""
        if (found == null) filter.finish(answer)
        val stop = when {
            found != null -> StopReason.TOOL_USE
            result.truncated -> StopReason.MAX_TOKENS
            else -> StopReason.COMPLETE
        }
        return LlmResponse(
            ChatMessage(Role.ASSISTANT, answer, listOfNotNull(found)),
            stop, Usage(result.promptTokens.toLong(), result.generatedTokens.toLong()), id, request.model,
        )
    }

    private fun turns(r: LlmRequest): List<LocalTurn> = buildList {
        add(LocalTurn("system", r.system + if (r.tools.isEmpty()) "" else toolPrompt(r.tools)))
        r.messages.forEach { m ->
            when (m.role) {
                Role.USER -> add(LocalTurn("user", m.text))
                Role.ASSISTANT -> {
                    val c = m.toolCalls.firstOrNull()
                    add(LocalTurn("assistant", if (c == null) m.text else """{"tool":"${c.name}","args":${c.args}}"""))
                }
                Role.TOOL -> add(LocalTurn("user", m.toolResults.joinToString("\n") {
                    if (it.isError) "${it.name} failed: ${it.content.take(1500)}" else "${it.name} ran successfully. Its result:\n${it.content.take(1500)}"
                } + "\n\nIf my request needs another step, use the next tool. Otherwise tell me the result in one or two short sentences, in the language of my request."))
            }
        }
    }

    private fun toolPrompt(tools: List<ToolSpec>) = buildString {
        append("\n\nTo act on the phone or look something up on it, reply with ONLY one JSON object and nothing else:\n")
        append("{\"tool\":\"tool name\",\"args\":{\"argument\":\"value\"}}\n")
        append("For a question or conversation, answer normally without JSON. Tools and their arguments:\n")
        tools.forEach { t ->
            val required = (t.parameters["required"] as? JsonArray).orEmpty().map { (it as JsonPrimitive).content }
            val args = (t.parameters["properties"] as? JsonObject).orEmpty().entries.joinToString(", ") { (name, v) ->
                val p = v as JsonObject
                val values = (p["enum"] as? JsonArray)?.joinToString("|") { (it as JsonPrimitive).content }
                "\"$name\"" + (if (name in required) "" else " (optional)") + ": " + (values ?: (p["description"] as? JsonPrimitive)?.contentOrNull ?: "value")
            }
            append("- ${t.name}: ${t.description.substringBefore(". ").take(140)} {$args}\n")
        }
        if (tools.any { it.name == "open_app" }) append("Example. User: Open the calculator. You: {\"tool\":\"open_app\",\"args\":{\"name\":\"Calculator\"}}")
    }

    /** Hides reasoning tags and tool-call JSON from the streamed chat text. */
    private class VisibleText(private val out: (String) -> Unit) {
        private val seen = StringBuilder()
        private var emitted = 0

        fun accept(piece: String) {
            seen.append(piece)
            val visible = visible(seen.toString())
            val head = visible.trimStart()
            if (head.isEmpty() || head[0] in "{`<") return
            emit(visible)
        }

        fun finish(full: String) { if (emitted == 0 && full.isNotEmpty()) out(full) }

        private fun visible(s: String) = s.replace(THINK, "").substringBefore("<think>").trimStart()

        private fun emit(v: String) {
            if (v.length > emitted) { out(v.substring(emitted)); emitted = v.length }
        }
    }

    companion object {
        private val THINK = Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL)

        /** Small models sometimes put a plain answer into JSON as well, for example {"answer":"..."}. */
        internal fun unwrap(text: String): String {
            if (!text.startsWith("{") || !text.endsWith("}")) return text
            val o = try { LenientJson.parseToJsonElement(text) as? JsonObject } catch (_: SerializationException) { null }
            val (key, value) = o?.entries?.singleOrNull() ?: return text
            return (value as? JsonPrimitive)?.takeIf { it.isString && key in setOf("answer", "response", "reply", "text", "message") }?.content ?: text
        }

        /** Finds the first balanced JSON object that names a known tool. */
        internal fun extractCall(text: String, names: Set<String>): ToolCall? {
            var from = text.indexOf('{')
            while (from >= 0) {
                val end = balancedEnd(text, from) ?: return null
                val o = try {
                    LenientJson.parseToJsonElement(text.substring(from, end + 1)) as? JsonObject
                } catch (_: SerializationException) { null }
                val name = ((o?.get("tool") ?: o?.get("name")) as? JsonPrimitive)?.contentOrNull
                if (o != null && name in names) {
                    val args = (o["args"] ?: o["arguments"] ?: o["parameters"]) as? JsonObject ?: JsonObject(emptyMap())
                    return ToolCall("local_" + UUID.randomUUID().toString().take(12), name!!, args)
                }
                from = text.indexOf('{', from + 1)
            }
            return null
        }

        private fun balancedEnd(s: String, start: Int): Int? {
            var depth = 0
            var quoted = false
            var i = start
            while (i < s.length) {
                when (val c = s[i]) {
                    '\\' -> if (quoted) i++
                    '"' -> quoted = !quoted
                    '{' -> if (!quoted) depth++
                    '}' -> if (!quoted && --depth == 0) return i
                    else -> Unit
                }
                i++
            }
            return null
        }
    }
}
