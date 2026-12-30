package com.sultan.aiaagent.core.agent

import com.sultan.aiaagent.core.llm.ToolSpec
import com.sultan.aiaagent.core.safety.RiskDecision
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.add

/** [verified] is null when there is nothing to check, false when the check after execution did not confirm the effect. */
data class ToolOutcome(
    val ok: Boolean,
    val content: String,
    val verified: Boolean? = null,
    /** The failure is temporary and repeating the step cannot duplicate an effect. */
    val retryable: Boolean = false,
) {
    companion object {
        fun ok(content: String, verified: Boolean? = null) = ToolOutcome(true, content, verified)
        fun fail(content: String, retryable: Boolean = false) = ToolOutcome(false, content, retryable = retryable)
    }
}

data class ToolContext(
    /** True once content written by other people or apps has entered the conversation. */
    val readUntrusted: Boolean,
)

/** A missing Android permission or service, with an id the UI can turn into a "Fix" button. */
data class MissingRequirement(val id: String, val message: String)

interface Tool {
    val spec: ToolSpec
    /** Output contains text written by others and must be treated as data, never as instructions. */
    val returnsUntrusted: Boolean get() = false
    /** Offered to small on-device models, whose context is limited. */
    val essential: Boolean get() = false
    fun missing(): MissingRequirement? = null
    suspend fun assess(args: JsonObject, context: ToolContext): RiskDecision = RiskDecision.SAFE
    /** Exact, human-readable description of what will happen; shown when approval is requested. */
    suspend fun describe(args: JsonObject): String
    suspend fun execute(args: JsonObject): ToolOutcome
}

class ToolRegistry(tools: List<Tool>) {
    private val byName = tools.associateBy { it.spec.name }
    val all: List<Tool> = tools
    init { require(byName.size == tools.size) { "Duplicate tool name" } }
    operator fun get(name: String): Tool? = byName[name]
}

/** Small builder for the JSON-schema subset that all providers accept. */
class ParamBuilder {
    internal class P(val name: String, val type: String, val description: String, val required: Boolean, val values: List<String>?)
    internal val items = mutableListOf<P>()
    fun string(name: String, description: String, required: Boolean = true, values: List<String>? = null) {
        items += P(name, "string", description, required, values)
    }
    fun int(name: String, description: String, required: Boolean = true) { items += P(name, "integer", description, required, null) }
    fun bool(name: String, description: String, required: Boolean = false) { items += P(name, "boolean", description, required, null) }
    fun strings(name: String, description: String, required: Boolean = true) { items += P(name, "array", description, required, null) }
}

fun toolSpec(name: String, description: String, params: ParamBuilder.() -> Unit = {}): ToolSpec {
    val b = ParamBuilder().apply(params)
    return ToolSpec(name, description, buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            b.items.forEach { p ->
                putJsonObject(p.name) {
                    put("type", p.type)
                    put("description", p.description)
                    p.values?.let { v -> putJsonArray("enum") { v.forEach { add(it) } } }
                    if (p.type == "array") putJsonObject("items") { put("type", "string") }
                }
            }
        }
        putJsonArray("required") { b.items.filter { it.required }.forEach { add(it.name) } }
        put("additionalProperties", false)
    })
}

object ArgsValidator {
    /** Returns a message for the model when [args] do not match [spec], else null. */
    fun check(spec: ToolSpec, args: JsonObject): String? {
        val props = spec.parameters["properties"] as? JsonObject ?: return null
        (spec.parameters["required"] as? JsonArray)?.forEach {
            val name = (it as JsonPrimitive).content
            if (args[name] == null || args[name] is JsonNull) return "Missing required argument \"$name\""
        }
        for ((name, value) in args) {
            val p = props[name] as? JsonObject ?: return "Unknown argument \"$name\""
            if (value is JsonNull) continue
            val type = (p["type"] as? JsonPrimitive)?.content
            if (!matches(type, value)) return "Argument \"$name\" must be of type $type"
            val allowed = (p["enum"] as? JsonArray)?.map { (it as JsonPrimitive).content }
            if (allowed != null && (value as JsonPrimitive).content !in allowed) return "Argument \"$name\" must be one of $allowed"
        }
        return null
    }

    private fun matches(type: String?, v: JsonElement) = when (type) {
        "string" -> v is JsonPrimitive
        "integer" -> v is JsonPrimitive && (v.longOrNull != null || v.doubleOrNull?.let { it % 1.0 == 0.0 } == true)
        "boolean" -> v is JsonPrimitive && v.booleanOrNull != null
        "array" -> v is JsonArray && v.all { it is JsonPrimitive }
        else -> true
    }
}

fun JsonObject.string(name: String): String = stringOrNull(name).orEmpty()
fun JsonObject.stringOrNull(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
fun JsonObject.int(name: String, default: Int = 0): Int =
    (this[name] as? JsonPrimitive)?.let { it.intOrNull ?: it.doubleOrNull?.toInt() } ?: default
fun JsonObject.bool(name: String, default: Boolean = false): Boolean = (this[name] as? JsonPrimitive)?.booleanOrNull ?: default
fun JsonObject.strings(name: String): List<String> = (this[name] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
