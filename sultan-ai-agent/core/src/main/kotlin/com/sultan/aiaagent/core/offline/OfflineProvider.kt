package com.sultan.aiaagent.core.offline

import com.sultan.aiaagent.core.llm.ChatMessage
import com.sultan.aiaagent.core.llm.LlmProvider
import com.sultan.aiaagent.core.llm.LlmRequest
import com.sultan.aiaagent.core.llm.LlmResponse
import com.sultan.aiaagent.core.llm.ProviderId
import com.sultan.aiaagent.core.llm.Role
import com.sultan.aiaagent.core.llm.StopReason
import com.sultan.aiaagent.core.llm.ToolCall
import com.sultan.aiaagent.core.llm.ToolResult
import com.sultan.aiaagent.core.llm.Usage
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Runs one recognised [OfflineCommand] through the normal agent engine, so quick commands get the same permission
 * checks, approvals and history as AI-planned steps.
 */
class OfflineProvider(private val command: OfflineCommand, private val answer: (ToolResult) -> String) : LlmProvider {
    override val id = ProviderId.LOCAL
    override suspend fun listModels() = emptyList<com.sultan.aiaagent.core.llm.ModelInfo>()

    override suspend fun chat(request: LlmRequest, onText: (String) -> Unit): LlmResponse {
        val result = request.messages.last().takeIf { it.role == Role.TOOL }?.toolResults?.single()
        if (result != null) {
            val text = answer(result)
            onText(text)
            return LlmResponse(ChatMessage.assistant(text), StopReason.COMPLETE, Usage(), id, MODEL)
        }
        return LlmResponse(ChatMessage(Role.ASSISTANT, toolCalls = listOf(call())), StopReason.TOOL_USE, Usage(), id, MODEL)
    }

    private fun call(): ToolCall {
        fun of(name: String, vararg args: Pair<String, JsonPrimitive>) = ToolCall("offline", name, JsonObject(mapOf(*args)))
        return when (command) {
            is OfflineCommand.OpenApp -> of("open_app", "name" to JsonPrimitive(command.name))
            is OfflineCommand.OpenUrl -> of("open_url", "url" to JsonPrimitive(command.url))
            is OfflineCommand.Reminder -> of("set_reminder", "text" to JsonPrimitive(command.text), "time" to JsonPrimitive(command.at.toString()))
            is OfflineCommand.Flashlight -> of("flashlight", "on" to JsonPrimitive(command.on))
            is OfflineCommand.Navigate -> of("navigate", "action" to JsonPrimitive(command.action))
            OfflineCommand.ReadScreen -> of("read_screen")
        }
    }

    companion object { const val MODEL = "quick-command" }
}
