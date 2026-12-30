package com.sultan.aiaagent.agent

import android.app.Application
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import com.sultan.aiaagent.Channels
import com.sultan.aiaagent.Container
import com.sultan.aiaagent.MainActivity
import com.sultan.aiaagent.R
import com.sultan.aiaagent.core.agent.AgentEngine
import com.sultan.aiaagent.core.agent.AgentEvent
import com.sultan.aiaagent.core.agent.AgentLimits
import com.sultan.aiaagent.core.agent.ApprovalRequest
import com.sultan.aiaagent.core.agent.MissingRequirement
import com.sultan.aiaagent.core.agent.ModelRoute
import com.sultan.aiaagent.core.agent.Phase
import com.sultan.aiaagent.core.agent.PlanStep
import com.sultan.aiaagent.core.agent.RunResult
import com.sultan.aiaagent.core.agent.StepRecord
import com.sultan.aiaagent.core.agent.StepStatus
import com.sultan.aiaagent.core.agent.SystemPrompt
import com.sultan.aiaagent.core.agent.Tool
import com.sultan.aiaagent.core.agent.ToolRegistry
import com.sultan.aiaagent.core.llm.ChatMessage
import com.sultan.aiaagent.core.llm.ErrorKind
import com.sultan.aiaagent.core.llm.ImageData
import com.sultan.aiaagent.core.llm.LlmException
import com.sultan.aiaagent.core.llm.LlmRequest
import com.sultan.aiaagent.core.llm.Pricing
import com.sultan.aiaagent.core.llm.ProviderId
import com.sultan.aiaagent.core.offline.OfflineCommand
import com.sultan.aiaagent.core.offline.OfflineCommands
import com.sultan.aiaagent.core.offline.OfflineProvider
import com.sultan.aiaagent.core.safety.SensitiveText
import com.sultan.aiaagent.data.Conversation
import com.sultan.aiaagent.data.Memory
import com.sultan.aiaagent.data.Message
import com.sultan.aiaagent.data.StepLog
import com.sultan.aiaagent.data.TaskRun
import com.sultan.aiaagent.data.tr
import com.sultan.aiaagent.device.DeviceInfo
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class AgentState(
    val running: Boolean = false,
    val command: String = "",
    val conversationId: Long = 0,
    val phase: Phase = Phase.COMPLETED,
    val plan: List<PlanStep> = emptyList(),
    val steps: List<StepRecord> = emptyList(),
    val streaming: String = "",
    val notice: String? = null,
    val approval: ApprovalRequest? = null,
    val requirement: MissingRequirement? = null,
    val queued: Int = 0,
    /** The app's own screens are in front, so no overlay or notification is needed. */
    val appVisible: Boolean = false,
)

fun phaseLabel(p: Phase) = when (p) {
    Phase.UNDERSTANDING -> tr("Understanding", "বোঝার চেষ্টা করছি")
    Phase.REASONING -> tr("Thinking", "ভাবছি")
    Phase.PLANNING -> tr("Planning", "পরিকল্পনা করছি")
    Phase.CHECKING_PERMISSION -> tr("Checking permission", "অনুমতি যাচাই করছি")
    Phase.WAITING_APPROVAL -> tr("Waiting for you", "আপনার অনুমতির অপেক্ষায়")
    Phase.EXECUTING -> tr("Working", "কাজ করছি")
    Phase.VERIFYING -> tr("Checking the result", "ফলাফল যাচাই করছি")
    Phase.RESPONDING -> tr("Answering", "উত্তর দিচ্ছি")
    Phase.COMPLETED -> tr("Finished", "শেষ")
    Phase.FAILED -> tr("Failed", "ব্যর্থ")
    Phase.CANCELLED -> tr("Stopped", "থামানো হয়েছে")
}

/** Owns the task queue, the state shown by every surface, approvals and persistence. One task runs at a time. */
class AgentManager(private val app: Application, private val c: Container, tools: List<Tool>) {
    private class Task(val command: String, val conversationId: Long, val images: List<ImageData>, val source: String, val done: CompletableDeferred<RunResult>)

    private val registry = ToolRegistry(tools)
    private val queue = ArrayDeque<Task>()
    private var worker: Job? = null
    @Volatile private var halted = false
    @Volatile private var answer: CompletableDeferred<Boolean>? = null
    /** True from the first queued task to the last; the foreground service lives exactly that long. */
    val busy = MutableStateFlow(false)
    private val mutable = MutableStateFlow(AgentState())
    val state: StateFlow<AgentState> = mutable.asStateFlow()

    init {
        c.scope.launch(Dispatchers.Main) {
            ProcessLifecycleOwner.get().lifecycle.addObserver(LifecycleEventObserver { _, e ->
                if (e == Lifecycle.Event.ON_START) mutable.update { it.copy(appVisible = true) }
                if (e == Lifecycle.Event.ON_STOP) mutable.update { it.copy(appVisible = false) }
            })
        }
    }

    suspend fun newConversation(title: String): Long =
        c.db.chat().insert(Conversation(title = SensitiveText.redact(title).replace('\n', ' ').take(60), updatedAt = System.currentTimeMillis()))

    /** Queues a command. [conversationId] 0 starts a new conversation. The result arrives when the task ends. */
    suspend fun submit(command: String, conversationId: Long = 0, images: List<ImageData> = emptyList(), source: String = "chat"): Pair<Long, CompletableDeferred<RunResult>> {
        val text = command.trim()
        require(text.isNotEmpty() || images.isNotEmpty()) { "Empty command" }
        val id = conversationId.takeIf { it > 0 && c.db.chat().exists(it) > 0 } ?: newConversation(text.ifEmpty { tr("Picture", "ছবি") })
        val now = System.currentTimeMillis()
        c.db.chat().insert(Message(conversationId = id, fromUser = true, text = SensitiveText.redact(text) + if (images.isEmpty()) "" else "\n🖼", createdAt = now, source = source))
        c.db.chat().touch(id, now)
        val task = Task(text, id, images, source, CompletableDeferred())
        synchronized(queue) {
            queue += task
            mutable.update { it.copy(queued = queue.size) }
            if (worker?.isActive != true) { halted = false; worker = c.scope.launch { drain() } }
        }
        return id to task.done
    }

    /** Emergency stop: ends the current step, declines any open question and empties the queue. */
    fun stop() {
        halted = true
        answer?.complete(false)
        synchronized(queue) {
            queue.forEach { it.done.cancel() }
            queue.clear()
            worker?.cancel()
            worker = null
            mutable.update { it.copy(queued = 0, approval = null) }
        }
    }

    fun decide(approvalId: Long, allow: Boolean) {
        if (mutable.value.approval?.id == approvalId) answer?.complete(allow)
    }

    fun dismissRequirement() = mutable.update { it.copy(requirement = null) }

    private suspend fun drain() {
        busy.value = true
        AgentService.start(app)
        try {
            while (true) {
                val task = synchronized(queue) {
                    queue.removeFirstOrNull().also { t -> if (t == null) worker = null; mutable.update { it.copy(queued = queue.size) } }
                } ?: return
                try {
                    task.done.complete(run(task))
                } catch (e: CancellationException) {
                    task.done.cancel()
                    throw e
                } catch (e: Exception) {
                    // A bug in one task must not take the queue down.
                    task.done.complete(RunResult(Phase.FAILED, e.message ?: e.javaClass.simpleName, emptyList(), emptyList()))
                    mutable.update { it.copy(running = false, phase = Phase.FAILED, approval = null) }
                }
            }
        } finally {
            synchronized(queue) { if (worker == null) busy.value = false }
        }
    }

    private suspend fun run(task: Task): RunResult {
        val started = System.currentTimeMillis()
        val command = SensitiveText.redact(task.command)
        mutable.update { AgentState(running = true, command = command, conversationId = task.conversationId, phase = Phase.UNDERSTANDING, queued = it.queued, appVisible = it.appVisible) }
        var record = TaskRun(command = command, source = task.source, status = "RUNNING", startedAt = started)
        record = record.copy(id = c.db.tasks().insert(record))

        val s = c.settings.value
        val offline = if (s.quickCommands && task.images.isEmpty()) OfflineCommands.parse(task.command, LocalDateTime.now())?.takeIf(::canRunOffline) else null
        var engine: AgentEngine? = null
        val result = try {
            val routes = if (offline != null) listOf(ModelRoute(OfflineProvider(offline) { r -> quickAnswer(offline, r.content, r.isError) }, OfflineProvider.MODEL)) else c.providers.routes()
            val e = AgentEngine(registry, routes, ::ask, AgentLimits(maxTurns = s.maxSteps), { halted }, ::onEvent).also { engine = it }
            // The last stored message is the command itself.
            val past = c.db.chat().recent(task.conversationId, HISTORY + 1).dropLast(1).filter { !it.isError && it.text.isNotBlank() }.dropWhile { !it.fromUser }
            val memories = if (s.useMemory && offline == null) c.db.memory().latest(60).map { it.text } else emptyList()
            e.run(
                SystemPrompt.build(
                    ZonedDateTime.now().format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy, HH:mm (XXX)", Locale.ENGLISH)), DeviceInfo.summary,
                    if (s.bangla) "Bangla" else "English", memories, c.apps.aliases(), routes.firstOrNull()?.provider?.id == ProviderId.LOCAL && !s.automaticFallback,
                ),
                past.map { if (it.fromUser) ChatMessage.user(it.text) else ChatMessage.assistant(it.text) },
                ChatMessage.user(task.command, task.images),
                untrustedInput = task.images.isNotEmpty() || past.any { it.untrusted },
            )
        } catch (e: LlmException) {
            RunResult(Phase.FAILED, e.message.orEmpty(), emptyList(), emptyList(), e)
        } catch (e: CancellationException) {
            // What happened up to the stop is recorded too.
            withContext(NonCancellable) { finish(task, record, engine?.snapshot(Phase.CANCELLED) ?: RunResult(Phase.CANCELLED, "", emptyList(), emptyList())) }
            throw e
        }
        return withContext(NonCancellable) { result.copy(text = finish(task, record, result)) }
    }

    /** Stores the outcome and returns the text shown to the user. */
    private suspend fun finish(task: Task, record: TaskRun, r: RunResult): String {
        val text = SensitiveText.redact(
            when {
                r.phase == Phase.CANCELLED -> tr("Stopped.", "থামানো হয়েছে।")
                r.error != null -> friendly(r.error!!)
                r.text.isBlank() -> tr("Finished, but the AI gave no answer.", "কাজ শেষ, তবে AI কোনো উত্তর দেয়নি।")
                else -> r.text
            },
        )
        val now = System.currentTimeMillis()
        val bad = r.phase != Phase.COMPLETED
        if (c.db.chat().exists(task.conversationId) > 0) {
            c.db.chat().insert(Message(conversationId = task.conversationId, fromUser = false, text = text, createdAt = now, isError = bad, untrusted = r.readUntrusted))
            c.db.chat().touch(task.conversationId, now)
        }
        val costs = r.usage.map { u -> Pricing.of(u.provider, u.model, c.settings.value.config(u.provider).price?.toModelPrice())?.cost(u.usage) }
        val last = r.usage.lastOrNull()?.takeIf { it.model != OfflineProvider.MODEL }
        val total = r.usage.fold(com.sultan.aiaagent.core.llm.Usage()) { a, u -> a + u.usage }
        c.db.tasks().replace(
            record.copy(
                status = r.phase.name, result = text, provider = last?.provider?.name.orEmpty(), model = last?.model.orEmpty(),
                inputTokens = total.inputTokens, outputTokens = total.outputTokens, costUsd = if (last == null || costs.any { it == null }) null else costs.sumOf { it!! },
                steps = Json.encodeToString(r.steps.map { StepLog(SensitiveText.redact(it.description), (if (it.status == StepStatus.RUNNING) StepStatus.FAILED else it.status).name, SensitiveText.redact(it.result)) }),
                finishedAt = now,
            ),
        )
        mutable.update { it.copy(running = false, phase = r.phase, streaming = "", approval = null) }
        app.getSystemService(NotificationManager::class.java).cancel(APPROVAL_ID)
        if (!mutable.value.appVisible && r.phase != Phase.CANCELLED) notify(RESULT_ID, if (bad) tr("The task failed", "কাজটি হয়নি") else tr("The task is finished", "কাজ শেষ"), text.take(300), task.conversationId)
        return text
    }

    private fun canRunOffline(o: OfflineCommand): Boolean = when (o) {
        is OfflineCommand.OpenApp -> c.apps.find(o.name).isNotEmpty()
        is OfflineCommand.Navigate, OfflineCommand.ReadScreen -> c.screen.connected
        else -> true
    }

    private fun quickAnswer(o: OfflineCommand, result: String, error: Boolean): String {
        if (error) return result.removePrefix("Not allowed by the safety policy: ")
        return when (o) {
            is OfflineCommand.OpenApp -> tr("Opened ${o.name}.", "${o.name} খোলা হয়েছে।")
            is OfflineCommand.OpenUrl -> tr("Opened the page.", "ওয়েবসাইট খোলা হয়েছে।")
            is OfflineCommand.Reminder -> tr(result.replace(Regex("Reminder \\d+ is"), "Your reminder is"), "ঠিক আছে, ${o.at.format(DateTimeFormatter.ofPattern("d/M/yyyy, HH:mm"))}-এ মনে করিয়ে দেব।" + if ("off" in result || "late" in result) "\n$result" else "")
            is OfflineCommand.Flashlight -> if (o.on) tr("The flashlight is on.", "টর্চ চালু হয়েছে।") else tr("The flashlight is off.", "টর্চ বন্ধ হয়েছে।")
            is OfflineCommand.Navigate -> tr("Done.", "হয়ে গেছে।")
            OfflineCommand.ReadScreen -> result.substringAfter('\n').lines().mapNotNull { Regex("\"(.*)\"").find(it)?.groupValues?.get(1) }.joinToString("\n").take(3000)
        }
    }

    private fun onEvent(e: AgentEvent) {
        mutable.update { s ->
            when (e) {
                is AgentEvent.PhaseChanged -> s.copy(phase = e.phase)
                AgentEvent.TurnStarted -> s.copy(streaming = "")
                is AgentEvent.Text -> s.copy(streaming = s.streaming + e.delta)
                is AgentEvent.Plan -> s.copy(plan = e.steps)
                is AgentEvent.Step -> s.copy(steps = s.steps.filter { it.id != e.record.id } + e.record)
                is AgentEvent.Notice -> s.copy(notice = e.message)
                is AgentEvent.Requirement -> s.copy(requirement = e.missing)
            }
        }
    }

    private suspend fun ask(request: ApprovalRequest): Boolean {
        val d = CompletableDeferred<Boolean>().also { answer = it }
        mutable.update { it.copy(approval = request) }
        if (!mutable.value.appVisible) notify(APPROVAL_ID, tr("Your permission is needed", "আপনার অনুমতি দরকার"), request.description, mutable.value.conversationId, Channels.APPROVALS)
        try {
            return d.await() && !halted
        } finally {
            answer = null
            mutable.update { it.copy(approval = null) }
            app.getSystemService(NotificationManager::class.java).cancel(APPROVAL_ID)
        }
    }

    private fun notify(id: Int, title: String, text: String, conversation: Long, channel: String = Channels.APPROVALS) {
        val open = PendingIntent.getActivity(app, id, Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_CONVERSATION, conversation), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(app, channel).setSmallIcon(R.drawable.ic_agent).setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPriority(NotificationCompat.PRIORITY_HIGH).setContentIntent(open).setAutoCancel(true).build()
        app.getSystemService(NotificationManager::class.java).notify(id, n)
    }

    private fun friendly(e: LlmException) = when (e.kind) {
        ErrorKind.NOT_CONFIGURED -> tr("${e.message} Open AI Providers to set one up.", "কোনো AI সেট আপ করা নেই। “AI প্রোভাইডার” থেকে API key দিন বা লোকাল মডেল যোগ করুন।")
        ErrorKind.AUTH -> tr("The AI service rejected the API key: ${e.message}", "API key গ্রহণ করা হয়নি: ${e.message}")
        ErrorKind.RATE_LIMIT -> tr("The AI service's usage limit is reached: ${e.message}", "AI সেবার ব্যবহার সীমা শেষ: ${e.message}")
        ErrorKind.NETWORK, ErrorKind.TIMEOUT -> tr(e.message.orEmpty(), "AI সার্ভারে সংযোগ করা যায়নি। ইন্টারনেট দেখুন।")
        ErrorKind.NOT_FOUND -> tr("The selected model is not available: ${e.message}", "নির্বাচিত মডেলটি পাওয়া যায়নি: ${e.message}")
        else -> e.message.orEmpty()
    }

    /** Asks the active model for a short summary and stores it as a memory. */
    suspend fun summarise(conversationId: Long): String {
        val route = c.providers.routes().firstOrNull() ?: throw LlmException(ErrorKind.NOT_CONFIGURED, "No AI provider is configured")
        val chat = c.db.chat().recent(conversationId, 60).filter { !it.isError }.joinToString("\n") { (if (it.fromUser) "User: " else "Assistant: ") + it.text }
        val r = route.provider.chat(
            LlmRequest(route.model, "Summarise the conversation in at most three plain sentences for later reference, in its main language. Only facts from it. No instructions, no passwords or codes. Output the summary only.",
                listOf(ChatMessage.user(chat.takeLast(40_000))), maxTokens = 4000),
        ) {}
        val text = SensitiveText.redact(r.message.text.trim()).take(800)
        if (text.isEmpty()) throw LlmException(ErrorKind.PROTOCOL, "The AI returned no summary")
        c.db.memory().save(Memory(category = "summary", text = text, updatedAt = System.currentTimeMillis()))
        return text
    }

    companion object {
        private const val HISTORY = 20
        private const val APPROVAL_ID = 11
        private const val RESULT_ID = 12
    }
}
