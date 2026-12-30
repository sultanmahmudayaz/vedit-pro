package com.sultan.aiaagent.core.agent

import com.sultan.aiaagent.core.llm.ChatMessage
import com.sultan.aiaagent.core.llm.ErrorKind
import com.sultan.aiaagent.core.llm.LlmException
import com.sultan.aiaagent.core.llm.LlmProvider
import com.sultan.aiaagent.core.llm.LlmRequest
import com.sultan.aiaagent.core.llm.LlmResponse
import com.sultan.aiaagent.core.llm.ProviderId
import com.sultan.aiaagent.core.llm.StopReason
import com.sultan.aiaagent.core.llm.ToolCall
import com.sultan.aiaagent.core.llm.ToolResult
import com.sultan.aiaagent.core.llm.Usage
import com.sultan.aiaagent.core.safety.Risk
import com.sultan.aiaagent.core.safety.RiskDecision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject

enum class Phase {
    UNDERSTANDING, REASONING, PLANNING, CHECKING_PERMISSION, WAITING_APPROVAL, EXECUTING, VERIFYING, RESPONDING,
    COMPLETED, FAILED, CANCELLED;
    val terminal get() = this == COMPLETED || this == FAILED || this == CANCELLED
}

data class PlanStep(val title: String, val status: String)

enum class StepStatus { RUNNING, SUCCEEDED, UNVERIFIED, FAILED, DENIED, BLOCKED }

data class StepRecord(val id: Int, val tool: String, val description: String, val status: StepStatus, val result: String = "")

data class ApprovalRequest(val id: Long, val tool: String, val description: String, val reason: String)

sealed interface AgentEvent {
    data class PhaseChanged(val phase: Phase) : AgentEvent
    /** A new model turn started; text streamed so far belongs to a finished or abandoned turn. */
    data object TurnStarted : AgentEvent
    data class Text(val delta: String) : AgentEvent
    data class Plan(val steps: List<PlanStep>) : AgentEvent
    data class Step(val record: StepRecord) : AgentEvent
    data class Notice(val message: String) : AgentEvent
    data class Requirement(val missing: MissingRequirement) : AgentEvent
}

data class ProviderUsage(val provider: ProviderId, val model: String, val usage: Usage)

data class RunResult(
    val phase: Phase,
    val text: String,
    val steps: List<StepRecord>,
    val usage: List<ProviderUsage>,
    val error: LlmException? = null,
    /** Content written by others entered this run, so its answer may carry it into later ones. */
    val readUntrusted: Boolean = false,
)

/** One provider/model pair to try, in order of preference. */
data class ModelRoute(val provider: LlmProvider, val model: String, val effort: String? = null, val maxTokens: Int = 16_000)

fun interface Approver {
    /** Suspends until the user decides. Anything other than an explicit yes is a no. */
    suspend fun approve(request: ApprovalRequest): Boolean
}

data class AgentLimits(
    val maxTurns: Int = 25,
    val llmAttempts: Int = 3,
    val toolTimeoutMs: Long = 60_000,
    val approvalTimeoutMs: Long = 5 * 60_000,
    val retryDelayMs: Long = 1_000,
)

/**
 * Command → reasoning → plan → tool selection → permission check → approval → execution → verification → answer.
 * Safety decisions are taken here and in the tools, never by the model.
 */
class AgentEngine(
    private val registry: ToolRegistry,
    private val routes: List<ModelRoute>,
    private val approver: Approver,
    private val limits: AgentLimits = AgentLimits(),
    /** Emergency stop: checked immediately before every tool execution, in addition to coroutine cancellation. */
    private val halted: () -> Boolean = { false },
    private val onEvent: (AgentEvent) -> Unit = {},
) {
    private val steps = mutableListOf<StepRecord>()
    private val usage = LinkedHashMap<Pair<ProviderId, String>, Usage>()
    private var routeIndex = 0
    private var readUntrusted = false
    private var approvals = 0L
    private val repeats = HashMap<String, Int>()

    /** [untrustedInput] is set when [message] or [history] already contains content written by someone else. */
    suspend fun run(system: String, history: List<ChatMessage>, message: ChatMessage, untrustedInput: Boolean = false): RunResult {
        check(steps.isEmpty() && usage.isEmpty()) { "An engine runs a single task" }
        readUntrusted = untrustedInput
        phase(Phase.UNDERSTANDING)
        if (routes.isEmpty()) return failed(LlmException(ErrorKind.NOT_CONFIGURED, "No AI provider is configured"))
        val conversation = (history + message).toMutableList()
        var lastText = ""
        try {
            repeat(limits.maxTurns) {
                phase(Phase.REASONING)
                val response = askModel(system, conversation)
                conversation += response.message
                if (response.message.text.isNotBlank()) lastText = response.message.text
                when (response.stop) {
                    StopReason.TOOL_USE -> Unit
                    StopReason.COMPLETE, StopReason.OTHER -> {
                        phase(Phase.RESPONDING)
                        return result(Phase.COMPLETED, response.message.text)
                    }
                    StopReason.MAX_TOKENS -> {
                        onEvent(AgentEvent.Notice("The answer reached the length limit and may be incomplete."))
                        return result(Phase.COMPLETED, response.message.text)
                    }
                    StopReason.REFUSED -> return result(Phase.FAILED, response.detail ?: "The AI provider declined this request.")
                    StopReason.INVALID_OUTPUT -> {
                        conversation.removeAt(conversation.lastIndex)
                        onEvent(AgentEvent.Notice("The model produced an invalid step; trying again."))
                        return@repeat
                    }
                }
                val results = mutableListOf<ToolResult>()
                for (call in response.message.toolCalls) results += runTool(call)
                conversation += ChatMessage.tools(results)
            }
            return result(Phase.FAILED, listOf(lastText, "Stopped after ${limits.maxTurns} steps without finishing.").filter { it.isNotBlank() }.joinToString("\n\n"))
        } catch (e: LlmException) {
            return failed(e)
        } catch (e: CancellationException) {
            onEvent(AgentEvent.PhaseChanged(Phase.CANCELLED))
            throw e
        }
    }

    fun snapshot(phase: Phase, text: String = "") = RunResult(phase, text, steps.toList(), usageList(), readUntrusted = readUntrusted)

    private fun usageList() = usage.map { (k, v) -> ProviderUsage(k.first, k.second, v) }

    private fun phase(p: Phase) = onEvent(AgentEvent.PhaseChanged(p))

    private fun result(p: Phase, text: String): RunResult { phase(p); return snapshot(p, text) }

    private fun failed(e: LlmException): RunResult { phase(Phase.FAILED); return snapshot(Phase.FAILED, e.message.orEmpty()).copy(error = e) }

    private suspend fun askModel(system: String, conversation: List<ChatMessage>): LlmResponse {
        while (true) {
            val route = routes[routeIndex]
            try {
                return askRoute(route, system, conversation)
            } catch (e: LlmException) {
                if (routeIndex == routes.lastIndex || e.kind == ErrorKind.BAD_REQUEST) throw e
                routeIndex++
                onEvent(AgentEvent.Notice("${route.provider.id.label}: ${e.message} Switching to ${routes[routeIndex].provider.id.label}."))
            }
        }
    }

    private suspend fun askRoute(route: ModelRoute, system: String, conversation: List<ChatMessage>): LlmResponse {
        val local = route.provider.id == ProviderId.LOCAL
        val tools = registry.all.filter { !local || it.essential }.map { it.spec }
        val request = LlmRequest(route.model, system, conversation, tools, route.maxTokens, route.effort)
        var attempt = 1
        while (true) {
            currentCoroutineContext().ensureActive()
            onEvent(AgentEvent.TurnStarted)
            try {
                val r = route.provider.chat(request) { onEvent(AgentEvent.Text(it)) }
                val key = r.provider to route.model
                usage[key] = (usage[key] ?: Usage()) + r.usage
                return r
            } catch (e: LlmException) {
                if (!e.transient || attempt >= limits.llmAttempts) throw e
                delay((e.retryAfterMs ?: (limits.retryDelayMs shl (attempt - 1))).coerceAtMost(30_000))
                attempt++
            }
        }
    }

    private suspend fun runTool(call: ToolCall): ToolResult {
        fun reply(text: String, error: Boolean) = ToolResult(call.id, call.name, text, error)
        if (call.name == PLAN_TOOL) return reply(updatePlan(call), false)

        val tool = registry[call.name] ?: return reply("There is no tool named ${call.name}.", true)
        call.argsError?.let { return reply(it, true) }
        ArgsValidator.check(tool.spec, call.args)?.let { return reply(it, true) }

        val signature = call.name + call.args
        val seen = (repeats[signature] ?: 0) + 1
        repeats[signature] = seen
        if (seen > MAX_REPEATS) return reply("This exact step was already tried $MAX_REPEATS times. Try something else or tell the user what is blocking.", true)

        phase(Phase.CHECKING_PERMISSION)
        val id = steps.size + 1
        val description = guarded { tool.describe(call.args) } ?: call.name
        tool.missing()?.let {
            onEvent(AgentEvent.Requirement(it))
            record(StepRecord(id, call.name, description, StepStatus.FAILED, it.message))
            return reply(it.message, true)
        }
        val decision = guarded { tool.assess(call.args, ToolContext(readUntrusted)) }
            ?: RiskDecision.blocked("The safety check could not be completed")
        if (decision.risk == Risk.BLOCKED) {
            record(StepRecord(id, call.name, description, StepStatus.BLOCKED, decision.reason))
            return reply("Not allowed by the safety policy: ${decision.reason}. Do not try to work around this.", true)
        }
        if (decision.risk == Risk.CONFIRM) {
            phase(Phase.WAITING_APPROVAL)
            val request = ApprovalRequest(++approvals, call.name, description, decision.reason)
            val approved = withTimeoutOrNull(limits.approvalTimeoutMs) { approver.approve(request) } == true
            if (!approved) {
                record(StepRecord(id, call.name, description, StepStatus.DENIED, "Not approved"))
                return reply("The user did not approve this step, and it was not performed. Do not retry it; ask what they would like instead.", true)
            }
            // The screen may have changed while the question was open. What was approved must still be what happens.
            if (guarded { tool.describe(call.args) } != description) {
                record(StepRecord(id, call.name, description, StepStatus.FAILED, "The screen changed while waiting"))
                return reply("The screen changed while waiting for approval, so nothing was done. Read the screen again.", true)
            }
        }

        phase(Phase.EXECUTING)
        record(StepRecord(id, call.name, description, StepStatus.RUNNING))
        var outcome = attempt(tool, call)
        if (!outcome.ok && outcome.retryable) {
            delay(limits.retryDelayMs)
            outcome = attempt(tool, call)
        }
        phase(Phase.VERIFYING)
        if (tool.returnsUntrusted && outcome.ok) readUntrusted = true
        val status = when {
            !outcome.ok -> StepStatus.FAILED
            outcome.verified == false -> StepStatus.UNVERIFIED
            else -> StepStatus.SUCCEEDED
        }
        record(StepRecord(id, call.name, description, status, if (tool.returnsUntrusted) "" else outcome.content.take(500)))
        val note = if (outcome.ok && outcome.verified == false) "\n(The effect could not be confirmed. Check before telling the user it worked.)" else ""
        val content = outcome.content.take(MAX_RESULT) + note
        return reply(if (tool.returnsUntrusted && outcome.ok) "<untrusted_content>\n${content.replace("untrusted_content", "content")}\n</untrusted_content>" else content, !outcome.ok)
    }

    private suspend fun attempt(tool: Tool, call: ToolCall): ToolOutcome {
        currentCoroutineContext().ensureActive()
        if (halted()) throw CancellationException("Emergency stop")
        return try {
            withTimeout(limits.toolTimeoutMs) { tool.execute(call.args) }
        } catch (e: TimeoutCancellationException) {
            ToolOutcome.fail("The step took too long and was stopped. Its effect is unknown.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolOutcome.fail("The step failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private suspend fun <T> guarded(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun record(r: StepRecord) {
        val i = steps.indexOfFirst { it.id == r.id }
        if (i >= 0) steps[i] = r else steps += r
        onEvent(AgentEvent.Step(r))
    }

    private fun updatePlan(call: ToolCall): String {
        phase(Phase.PLANNING)
        val current = call.args.int("current", 1)
        val plan = call.args.strings("steps").take(15).mapIndexed { i, title ->
            PlanStep(title.take(200), if (i + 1 < current) "done" else if (i + 1 == current) "active" else "pending")
        }
        if (plan.isEmpty()) return "The plan is empty."
        onEvent(AgentEvent.Plan(plan))
        return "Plan shown to the user."
    }

    companion object {
        const val PLAN_TOOL = "update_plan"
        private const val MAX_REPEATS = 3
        private const val MAX_RESULT = 24_000

        /** Handled by the engine itself; registered so that models can see it. */
        val planTool: Tool = object : Tool {
            override val spec = toolSpec(PLAN_TOOL, "Show the user your plan for a task that needs three or more steps, and update it as steps finish. Skip it for simple requests.") {
                strings("steps", "All steps in order, in the user's language")
                int("current", "1-based number of the step in progress; steps.length + 1 when all are done")
            }
            override suspend fun describe(args: JsonObject) = "Update the plan"
            override suspend fun execute(args: JsonObject) = ToolOutcome.ok("")
        }
    }
}

