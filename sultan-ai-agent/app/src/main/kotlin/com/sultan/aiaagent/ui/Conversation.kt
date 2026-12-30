package com.sultan.aiaagent.ui

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sultan.aiaagent.Container
import com.sultan.aiaagent.agent.AgentState
import com.sultan.aiaagent.agent.phaseLabel
import com.sultan.aiaagent.core.agent.StepRecord
import com.sultan.aiaagent.core.agent.StepStatus
import com.sultan.aiaagent.core.llm.ImageData
import com.sultan.aiaagent.core.llm.LlmException
import com.sultan.aiaagent.data.tr
import com.sultan.aiaagent.device.Access
import com.sultan.aiaagent.device.Permissions
import com.sultan.aiaagent.voice.Voice
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private suspend fun loadImage(context: android.content.Context, uri: Uri): ImageData = withContext(Dispatchers.IO) {
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val scale = minOf(1f, 1280f / maxOf(info.size.width, info.size.height))
        d.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
    }
    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
    ImageData("image/jpeg", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
}

@Composable
fun StepLine(s: StepRecord) = StepLine(s.description, s.status.name)

@Composable
fun StepLine(description: String, status: String) {
    val (mark, word) = when (runCatching { StepStatus.valueOf(status) }.getOrNull()) {
        StepStatus.RUNNING -> "…" to tr("running", "চলছে")
        StepStatus.SUCCEEDED -> "✓" to tr("done", "হয়েছে")
        StepStatus.UNVERIFIED -> "?" to tr("done, result not confirmed", "হয়েছে, ফল নিশ্চিত নয়")
        StepStatus.FAILED -> "✕" to tr("failed", "হয়নি")
        StepStatus.DENIED -> "–" to tr("not allowed by you", "আপনি অনুমতি দেননি")
        StepStatus.BLOCKED -> "⊘" to tr("blocked for safety", "নিরাপত্তার জন্য বন্ধ")
        null -> "" to status
    }
    Text("$mark  $description · $word", style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Bubble(text: String, mine: Boolean, error: Boolean = false) = Box(Modifier.fillMaxWidth(), if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
    val colors = MaterialTheme.colorScheme
    Surface(
        Modifier.widthIn(max = 560.dp).padding(start = if (mine) 40.dp else 0.dp, end = if (mine) 0.dp else 24.dp), RoundedCornerShape(16.dp),
        color = when { error -> colors.errorContainer; mine -> colors.primaryContainer; else -> colors.surfaceContainer },
    ) { SelectionContainer { Text(if (mine) androidx.compose.ui.text.AnnotatedString(text) else markdown(text), Modifier.padding(12.dp)) } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(c: Container, state: AgentState, conversation: Long, onConversation: (Long) -> Unit, draft: String, onDraft: (String) -> Unit, go: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val messages by remember(conversation) { if (conversation > 0) c.db.chat().messages(conversation) else flowOf(emptyList()) }.collectAsStateWithLifecycle(emptyList())
    val settings by c.settings.flow.collectAsStateWithLifecycle()
    var images by remember { mutableStateOf(emptyList<ImageData>()) }
    var showList by remember { mutableStateOf(false) }
    val live = state.running && state.conversationId == conversation
    val list = rememberLazyListState()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { runCatching { loadImage(context, uri) }.onSuccess { images = images + it }.onFailure { context.toast(tr("The picture cannot be read.", "ছবিটি পড়া যায়নি।")) } }
    }
    LaunchedEffect(messages.size, live, state.steps.size, state.streaming.length / 40) {
        val n = list.layoutInfo.totalItemsCount
        if (n > 0) list.animateScrollToItem(n - 1)
    }
    fun send(text: String) {
        val pictures = images
        onDraft(""); images = emptyList()
        // The application scope keeps the command alive when the screen closes.
        scope.launch { onConversation(c.agent.submit(text, conversation, pictures).first) }
    }
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(title = {
                Column {
                    Text(tr("Chat", "চ্যাট"))
                    Hint(settings.provider.label + " · " + c.providers.model(settings.provider).ifBlank { tr("no model", "মডেল নেই") })
                }
            }, actions = {
                if (conversation > 0 && messages.size > 1) IconButton({
                    scope.launch {
                        try { c.agent.summarise(conversation); context.toast(tr("Summary saved to memory.", "সারসংক্ষেপ মেমরিতে রাখা হয়েছে।")) } catch (e: LlmException) { context.toast(e.message.orEmpty()) }
                    }
                }) { Icon(Icons.Filled.Bookmark, tr("Save a summary to memory", "সারসংক্ষেপ মেমরিতে রাখুন")) }
                IconButton({ showList = true }) { Icon(Icons.Filled.History, tr("Conversations", "আগের কথোপকথন")) }
                IconButton({ onConversation(0) }) { Icon(Icons.Filled.Add, tr("New conversation", "নতুন কথোপকথন")) }
            })
        },
    ) { p ->
        Column(Modifier.padding(p).fillMaxSize().imePadding()) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), list, PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (messages.isEmpty() && !live) item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(tr("What can I do for you?", "কী করতে পারি?"), style = MaterialTheme.typography.titleLarge)
                        if (!c.providers.isConfigured(settings.provider)) {
                            Hint(tr("No AI is set up yet. Only quick commands work.", "এখনও কোনো AI সেট আপ করা নেই। শুধু ছোট কমান্ড চলবে।"))
                            OutlinedButton({ go("providers") }) { Text(tr("Set up an AI", "AI সেট আপ করুন")) }
                        }
                        examples().forEach { e -> AssistChip({ onDraft(e) }, { Text(e) }) }
                    }
                }
                items(messages, { it.id }) { m -> Bubble(m.text, m.fromUser, m.isError) }
                if (live) item {
                    Section {
                        Text(phaseLabel(state.phase), style = MaterialTheme.typography.labelLarge)
                        state.plan.forEach { Text((if (it.status == "done") "☑ " else "☐ ") + it.title, style = MaterialTheme.typography.bodyMedium) }
                        state.steps.forEach { StepLine(it) }
                        state.notice?.let { Hint(it) }
                        if (state.streaming.isNotBlank()) Text(markdown(state.streaming))
                    }
                }
            }
            if (images.isNotEmpty()) Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tr("${images.size} picture(s) attached", "${images.size}টি ছবি যুক্ত"), Modifier.weight(1f))
                IconButton({ images = emptyList() }) { Icon(Icons.Filled.Close, tr("Remove pictures", "ছবি সরান")) }
            }
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton({ pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Icon(Icons.Filled.Image, tr("Attach a picture", "ছবি যোগ করুন")) }
                OutlinedTextField(draft, onDraft, Modifier.weight(1f).testTag("command"), placeholder = { Text(tr("Write a command…", "কমান্ড লিখুন…")) }, maxLines = 6)
                FilledIconButton({ send(draft) }, enabled = draft.isNotBlank() || images.isNotEmpty()) { Icon(Icons.AutoMirrored.Filled.Send, tr("Send", "পাঠান")) }
            }
        }
    }
    if (showList) ModalBottomSheet({ showList = false }) {
        val all by c.db.chat().conversations().collectAsStateWithLifecycle(emptyList())
        LazyColumn {
            if (all.isEmpty()) item { Text(tr("No conversations yet.", "এখনও কোনো কথোপকথন নেই।"), Modifier.padding(24.dp)) }
            items(all, { it.id }) { x ->
                ListItem(
                    { Text(x.title, maxLines = 1) }, Modifier.clickable { onConversation(x.id); showList = false }, supportingContent = { Text(time(x.updatedAt)) },
                    trailingContent = { IconButton({ scope.launch { c.db.chat().delete(x.id); if (x.id == conversation) onConversation(0) } }) { Icon(Icons.Filled.Delete, tr("Delete", "মুছুন")) } },
                )
            }
        }
    }
}

fun examples() = listOf(
    tr("Open YouTube", "ইউটিউব খোলো"), tr("Remind me at 8 tonight to take medicine", "রাত ৮টায় ওষুধ খাওয়ার কথা মনে করিয়ে দিও"),
    tr("Read what is on my screen", "স্ক্রিনে কী আছে পড়ো"), tr("What is on my calendar tomorrow?", "কাল আমার ক্যালেন্ডারে কী আছে?"),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceScreen(c: Container, state: AgentState, conversation: Long, onConversation: (Long) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    val settings by c.settings.flow.collectAsStateWithLifecycle()
    val voice = remember { Voice(context.applicationContext) }
    val v by voice.state.collectAsStateWithLifecycle()
    var answer by remember { mutableStateOf("") }
    var heard by remember { mutableStateOf("") }
    val current by rememberUpdatedState(conversation)

    // The microphone is released the moment this screen is no longer visible.
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) voice.cancelListening() }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o); voice.release() }
    }

    fun listen() {
        voice.listen(c.settings.value.voiceLanguage) { text ->
            heard = text; answer = ""
            scope.launch {
                val (id, done) = c.agent.submit(text, current, source = "voice")
                onConversation(id)
                val r = try { done.await() } catch (e: CancellationException) { if (!done.isCancelled) throw e; return@launch }
                answer = r.text
                val again = { if (c.settings.value.continuousVoice && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) listen() }
                if (c.settings.value.speakReplies) voice.speak(r.text) { again() } else again()
            }
        }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) listen() else context.toast(tr("The microphone permission is needed for voice.", "ভয়েসের জন্য মাইক্রোফোনের অনুমতি দরকার।")) }
    fun begin() { if (Permissions.granted(context, Access.MICROPHONE)) listen() else ask.launch(Permissions.runtime(Access.MICROPHONE)!!) }

    Page(tr("Voice assistant", "ভয়েস সহকারী"), null) {
        item {
            Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                val label = tr("Hold to talk, or tap to start and stop", "ধরে রেখে বলুন, অথবা চাপ দিয়ে শুরু ও শেষ করুন")
                Surface(
                    Modifier.size(128.dp).scale(1f + v.level * 0.15f).semantics { contentDescription = label; onClick { if (v.listening) voice.finishListening() else begin(); true } }
                        .pointerInput(Unit) {
                            detectTapGestures(onPress = {
                                if (voice.state.value.listening) { voice.finishListening(); return@detectTapGestures }
                                val at = System.currentTimeMillis()
                                begin()
                                tryAwaitRelease()
                                // A short tap leaves the microphone on until the sentence ends; holding ends on release.
                                if (System.currentTimeMillis() - at > 600) voice.finishListening()
                            })
                        },
                    CircleShape, color = if (v.listening) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                ) { Box(contentAlignment = Alignment.Center) { Icon(Icons.Filled.Mic, null, Modifier.size(56.dp)) } }
                Text(
                    when { v.listening -> tr("Listening…", "শুনছি…"); state.running -> phaseLabel(state.phase); v.speaking -> tr("Speaking…", "বলছি…"); else -> label },
                    style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                )
                v.error?.let { ErrorText(it) }
                if (v.listening) OutlinedButton({ voice.cancelListening() }) { Text(tr("Cancel", "বাতিল")) }
                if (v.speaking) OutlinedButton({ voice.stopSpeaking() }) { Text(tr("Stop speaking", "বলা থামান")) }
            }
        }
        val said = if (v.listening) v.partial else heard
        if (said.isNotBlank()) item { Bubble(said, true) }
        if (state.running && state.streaming.isNotBlank()) item { Bubble(state.streaming, false) } else if (answer.isNotBlank()) item { Bubble(answer, false) }
        item {
            Section(tr("Voice settings", "ভয়েস সেটিংস")) {
                Choice(tr("Language I speak", "আমি যে ভাষায় বলি"), LANGUAGES, LANGUAGES.first { it.first == settings.voiceLanguage || it === LANGUAGES.last() }, { it.second }) { l -> c.settings.update { it.copy(voiceLanguage = l.first) } }
                SwitchRow(tr("Speak the answers", "উত্তর মুখে বলা"), settings.speakReplies) { x -> c.settings.update { it.copy(speakReplies = x) } }
                SwitchRow(
                    tr("Continuous conversation", "একটানা কথোপকথন"), settings.continuousVoice,
                    tr("Listens again after each answer, only while this screen is open.", "প্রতিটি উত্তরের পর আবার শোনে, শুধু এই পাতা খোলা থাকলে।"),
                ) { x -> c.settings.update { it.copy(continuousVoice = x) } }
                Hint(tr("Speech is turned into text by your phone's speech service (usually Google), which may process it online.", "কথা থেকে লেখা তৈরি করে ফোনের ভয়েস সেবা (সাধারণত Google); এতে ইন্টারনেট ব্যবহার হতে পারে।"))
            }
        }
    }
}

private val LANGUAGES = listOf("bn-BD" to "বাংলা / Banglish", "en-US" to "English (US)", "en-IN" to "English (South Asia)")
