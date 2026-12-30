package com.sultan.aiaagent.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import com.sultan.aiaagent.Container
import com.sultan.aiaagent.ai.Downloads
import com.sultan.aiaagent.ai.LocalModel
import com.sultan.aiaagent.ai.MODEL_CATALOG
import com.sultan.aiaagent.ai.ModelStore
import com.sultan.aiaagent.core.llm.LlmException
import com.sultan.aiaagent.core.llm.ModelInfo
import com.sultan.aiaagent.core.llm.ProviderId
import com.sultan.aiaagent.core.local.Fit
import com.sultan.aiaagent.core.local.MemoryAdvisor
import com.sultan.aiaagent.data.AppSettings
import com.sultan.aiaagent.data.LocalConfig
import com.sultan.aiaagent.data.Price
import com.sultan.aiaagent.data.SecretStore
import com.sultan.aiaagent.data.tr
import java.io.IOException
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Composable
fun ProvidersScreen(c: Container, back: () -> Unit, go: (String) -> Unit) {
    val s by c.settings.flow.collectAsStateWithLifecycle()
    val keys by c.secrets.changes.collectAsStateWithLifecycle()
    Page(tr("AI Providers", "AI প্রোভাইডার"), back) {
        item {
            Section(tr("Which AI answers", "কোন AI উত্তর দেবে")) {
                ProviderId.entries.forEach { id ->
                    Row(Modifier.fillMaxWidth().selectable(s.provider == id, role = Role.RadioButton) { c.settings.update { it.copy(provider = id) } }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(s.provider == id, null)
                        Column(Modifier.weight(1f)) {
                            Text(id.label)
                            Hint(if (remember(keys, s, id) { c.providers.isConfigured(id) }) c.providers.model(id) else tr("not set up", "সেট আপ করা নেই"))
                        }
                    }
                }
                SwitchRow(
                    tr("Automatic fallback", "স্বয়ংক্রিয় বিকল্প"), s.automaticFallback,
                    tr("If the chosen AI fails, the others you set up are tried. Your request is then sent to them too.", "নির্বাচিত AI ব্যর্থ হলে সেট আপ করা অন্যগুলো চেষ্টা করা হয়। তখন আপনার অনুরোধ তাদের কাছেও যায়।"),
                ) { x -> c.settings.update { it.copy(automaticFallback = x) } }
                SwitchRow(
                    tr("Quick commands without AI", "AI ছাড়া ছোট কমান্ড"), s.quickCommands,
                    tr("“Open…”, reminders, flashlight and similar run on the phone at once.", "“…খোলো”, রিমাইন্ডার, টর্চ ইত্যাদি সরাসরি ফোনেই চলে।"),
                ) { x -> c.settings.update { it.copy(quickCommands = x) } }
            }
        }
        items(listOf(ProviderId.CLAUDE, ProviderId.OPENAI, ProviderId.GEMINI), { it.name }) { ProviderCard(c, s, it) }
        item {
            Section(ProviderId.LOCAL.label, tr("Runs on the phone, free and private, but weaker and slower than cloud AI.", "ফোনেই চলে, বিনামূল্যে ও গোপনীয়; তবে ক্লাউড AI-র চেয়ে দুর্বল ও ধীর।")) {
                OutlinedButton({ go("models") }) { Text(tr("Manage local models", "লোকাল মডেল")) }
            }
        }
        item {
            Hint(tr(
                "Keys are encrypted with the Android Keystore and never shown again or exported. Direct-key mode is for your own phone: someone with full control of the phone could still use the key. Set a spending limit with the provider, or use your own backend proxy.",
                "key Android Keystore দিয়ে এনক্রিপ্ট থাকে; আর দেখানো বা এক্সপোর্ট করা হয় না। সরাসরি key ব্যবহার শুধু নিজের ফোনের জন্য: ফোনের পূর্ণ নিয়ন্ত্রণ কারও হাতে গেলে সে key ব্যবহার করতে পারে। প্রোভাইডারে খরচের সীমা দিন, অথবা নিজের ব্যাকএন্ড প্রক্সি ব্যবহার করুন।",
            ))
        }
    }
}

@Composable
private fun ProviderCard(c: Container, s: AppSettings, id: ProviderId) {
    val scope = rememberCoroutineScope()
    val config = s.config(id)
    val name = SecretStore.apiKey(id)
    var saved by remember { mutableStateOf(c.secrets.has(name)) }
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var models by remember { mutableStateOf(emptyList<ModelInfo>()) }
    var more by remember { mutableStateOf(false) }
    var custom by remember(config.model) { mutableStateOf(config.model) }
    var url by remember(config.baseUrl) { mutableStateOf(config.baseUrl) }
    var proxy by remember(config.viaProxy) { mutableStateOf(config.viaProxy) }
    var input by remember { mutableStateOf(config.price?.input?.toString().orEmpty()) }
    var output by remember { mutableStateOf(config.price?.output?.toString().orEmpty()) }

    fun test() {
        busy = true; result = null
        scope.launch {
            result = try {
                models = c.providers.test(id)
                val known = models.any { it.id == c.providers.model(id) }
                if (known || models.isEmpty()) true to tr("Connected. ${models.size} models available.", "সংযোগ হয়েছে। ${models.size}টি মডেল পাওয়া গেছে।")
                else false to tr("Connected, but “${c.providers.model(id)}” is not in the list. Choose a model below.", "সংযোগ হয়েছে, কিন্তু “${c.providers.model(id)}” তালিকায় নেই। নিচে থেকে মডেল বাছুন।").also { more = true }
            } catch (e: LlmException) { false to e.message.orEmpty() } catch (e: IllegalArgumentException) { false to e.message.orEmpty() }
            busy = false
        }
    }
    Section(id.label) {
        OutlinedTextField(
            key, { key = it }, Modifier.fillMaxWidth(), singleLine = true, visualTransformation = PasswordVisualTransformation(),
            label = { Text(if (config.viaProxy) tr("Proxy access token", "প্রক্সির টোকেন") else "API key") },
            placeholder = { if (saved) Text(tr("Saved. Enter a new one to replace it.", "সেভ করা আছে। বদলাতে নতুন key দিন।")) },
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ c.secrets.put(name, key); key = ""; saved = true; test() }, enabled = key.isNotBlank() && !busy) { Text(tr("Save and test", "সেভ ও পরীক্ষা")) }
            if (saved) OutlinedButton(::test, enabled = !busy) { Text(tr("Test", "পরীক্ষা")) }
            if (saved) TextButton({ c.secrets.put(name, null); saved = false; result = null }) { Text(tr("Delete", "মুছুন")) }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        result?.let { (ok, text) -> if (ok) Text(text, color = MaterialTheme.colorScheme.primary) else ErrorText(text) }
        Hint(tr("Model: ", "মডেল: ") + c.providers.model(id))
        TextButton({ more = !more }) { Text(if (more) tr("Fewer options", "কম অপশন") else tr("Model, cost and address", "মডেল, খরচ ও ঠিকানা")) }
        if (more) {
            if (models.isNotEmpty()) {
                val now = c.providers.model(id)
                Choice(tr("Choose from your account's models", "আপনার অ্যাকাউন্টের মডেল"), models, models.firstOrNull { it.id == now } ?: ModelInfo(now), { if (it.displayName == it.id) it.id else "${it.displayName} (${it.id})" }) { m ->
                    c.settings.update { x -> x.with(id) { copy(model = m.id, price = if (m.id == model) price else null) } }
                }
            } else Hint(tr("Press Test to load the list of models.", "মডেলের তালিকা আনতে “পরীক্ষা” চাপুন।"))
            Field(tr("Model ID", "মডেল ID"), custom, supporting = tr("Empty uses the default", "ফাঁকা রাখলে ডিফল্ট")) { custom = it }
            Choice(tr("Thinking effort", "চিন্তার গভীরতা"), listOf("", "low", "medium", "high"), config.effort, { it.ifEmpty { tr("model default", "মডেলের ডিফল্ট") } }) { e -> c.settings.update { x -> x.with(id) { copy(effort = e) } } }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(tr("Input $/1M", "ইনপুট $/১০ লাখ"), input, Modifier.weight(1f)) { input = it }
                Field(tr("Output $/1M", "আউটপুট $/১০ লাখ"), output, Modifier.weight(1f)) { output = it }
            }
            Hint(if (id == ProviderId.CLAUDE) tr("Prices of common Claude models are built in; enter your own to override them.", "প্রচলিত Claude মডেলের দাম দেওয়া আছে; চাইলে নিজে লিখুন।") else tr("Enter the provider's current prices to see cost estimates.", "খরচের হিসাব দেখতে প্রোভাইডারের বর্তমান দাম লিখুন।"))
            Field(tr("Server address", "সার্ভার ঠিকানা"), url, supporting = tr("Empty uses the official address", "ফাঁকা রাখলে অফিসিয়াল ঠিকানা")) { url = it }
            SwitchRow(tr("This address is my backend proxy", "এটি আমার ব্যাকএন্ড প্রক্সি"), proxy) { proxy = it }
            val changed = url.trim() != config.baseUrl || proxy != config.viaProxy
            if (changed) Hint(tr("Saving a new address deletes the stored key, so that it is never sent to another server by accident.", "নতুন ঠিকানা সেভ করলে আগের key মুছে যায়, যাতে ভুল করে অন্য সার্ভারে না যায়।"))
            Button({
                val u = url.trim().trimEnd('/')
                if (u.isNotEmpty() && u.toHttpUrlOrNull()?.isHttps != true) { result = false to tr("The address must start with https://", "ঠিকানা https:// দিয়ে শুরু হতে হবে"); return@Button }
                if (changed) { c.secrets.put(name, null); saved = false; models = emptyList() }
                val a = input.toDoubleOrNull(); val b = output.toDoubleOrNull()
                c.settings.update { x -> x.with(id) { copy(model = custom.trim(), baseUrl = u, viaProxy = proxy && u.isNotEmpty(), price = if (a != null && b != null && a >= 0 && b >= 0) Price(a, b) else null) } }
                result = true to tr("Saved.", "সেভ হয়েছে।")
            }) { Text(tr("Save options", "অপশন সেভ করুন")) }
        }
    }
}

@Composable
fun ModelsScreen(c: Container, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by c.settings.flow.collectAsStateWithLifecycle()
    val models by c.models.models.collectAsStateWithLifecycle()
    val status by c.llama.status.collectAsStateWithLifecycle()
    val work by remember { Downloads.observe(context) }.collectAsStateWithLifecycle(emptyList())
    var progress by remember { mutableStateOf<Float?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var remove by remember { mutableStateOf<LocalModel?>(null) }
    var url by remember { mutableStateOf("") }
    var wifi by remember { mutableStateOf(true) }
    val memory = remember { c.models.memory() }
    LaunchedEffect(work.count { it.state == WorkInfo.State.SUCCEEDED }) { c.models.refresh() }
    fun use(id: String) = c.settings.update { it.with(ProviderId.LOCAL) { copy(model = id) } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        // The application scope finishes a long copy even if this screen closes.
        if (uri != null) c.scope.launch {
            error = null; progress = 0f
            try { val m = c.models.import(uri) { progress = it }; if (s.config(ProviderId.LOCAL).model.isBlank()) use(m.id) } catch (e: IOException) { error = e.message }
            progress = null
        }
    }
    Page(tr("AI Models", "AI মডেল"), back) {
        item {
            Section(tr("Mode", "মোড")) {
                val local = s.provider == ProviderId.LOCAL
                SwitchRow(tr("Use Local AI", "লোকাল AI ব্যবহার"), local, tr("On: the phone answers by itself. Off: a cloud AI answers.", "চালু: ফোন নিজেই উত্তর দেয়। বন্ধ: ক্লাউড AI উত্তর দেয়।")) { x ->
                    c.settings.update { it.copy(provider = if (x) ProviderId.LOCAL else ProviderId.entries.firstOrNull { p -> p != ProviderId.LOCAL && c.providers.isConfigured(p) } ?: ProviderId.CLAUDE) }
                }
                Hint(tr("Memory: ${gigabytes(memory.availMem)} free of ${gigabytes(memory.totalMem)}. Storage: ${gigabytes(c.models.freeSpace())} free.", "মেমরি: ${gigabytes(memory.totalMem)}-এর মধ্যে ${gigabytes(memory.availMem)} খালি। স্টোরেজ: ${gigabytes(c.models.freeSpace())} খালি।"))
                if (status.loading) Text(tr("Loading the model…", "মডেল লোড হচ্ছে…"))
                status.loadedModel?.let { Text(tr("In memory: ", "মেমরিতে আছে: ") + it); TextButton({ scope.launch { c.llama.unload() } }) { Text(tr("Free the memory", "মেমরি খালি করুন")) } }
                status.last?.let { Hint(tr("Last answer: %.1f tokens/s, %d in, %d out, first token after %.1f s", "শেষ উত্তর: %.1f টোকেন/সে., ইনপুট %d, আউটপুট %d, শুরু হতে %.1f সে.").format(it.tokensPerSecond, it.promptTokens, it.generatedTokens, it.promptMicros / 1e6)) }
            }
        }
        item {
            Section(tr("On this phone", "এই ফোনে")) {
                if (models.isEmpty()) Hint(tr("No model installed yet.", "এখনও কোনো মডেল নেই।"))
                models.forEach { m ->
                    val selected = s.config(ProviderId.LOCAL).model == m.id
                    Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton) { use(m.id) }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected, null)
                        Column(Modifier.weight(1f)) {
                            Text(m.info.name ?: m.id)
                            Hint("${gigabytes(m.info.fileSize)} · ${m.info.quantization} · ${m.info.architecture}")
                            when (c.models.fit(m.info, s.local.contextSize)) {
                                Fit.GOOD -> Hint(tr("Fits this phone's memory", "এই ফোনের মেমরিতে ভালোভাবে চলবে"))
                                Fit.TIGHT -> Hint(tr("Memory is tight; close other apps", "মেমরি কম; অন্য অ্যাপ বন্ধ রাখুন"))
                                Fit.TOO_LARGE -> ErrorText(tr("Too large for the free memory right now", "এখনকার খালি মেমরির তুলনায় বেশি বড়"))
                            }
                        }
                        TextButton({ remove = m }) { Text(tr("Delete", "মুছুন")) }
                    }
                }
                progress?.let { p -> LinearProgressIndicator({ p }, Modifier.fillMaxWidth()) }
                error?.let { ErrorText(it) }
                OutlinedButton({ pick.launch(arrayOf("*/*")) }, enabled = progress == null) { Text(tr("Import a GGUF file", "GGUF ফাইল যোগ করুন")) }
            }
        }
        item {
            Section(tr("Download", "ডাউনলোড")) {
                SwitchRow(tr("Only on Wi-Fi", "শুধু ওয়াই-ফাই দিয়ে"), wifi) { wifi = it }
                MODEL_CATALOG.forEach { m ->
                    val w = work.lastOrNull { "file:${m.file}" in it.tags && !it.state.isFinished }
                    val have = models.any { it.id == m.file }
                    Column {
                        Text(m.name, style = MaterialTheme.typography.titleSmall)
                        Hint("${gigabytes(m.sizeBytes)} · ${m.license}\n" + tr(m.noteEn, m.noteBn))
                        when {
                            have -> Text(tr("Installed", "ইনস্টল করা আছে"), color = MaterialTheme.colorScheme.primary)
                            w == null -> OutlinedButton({ Downloads.start(context, m.url, m.file, m.sha256, wifi) }) { Text(tr("Download", "ডাউনলোড")) }
                        }
                    }
                }
                Field(tr("Or an https link to a .gguf file", "অথবা .gguf ফাইলের https লিংক"), url) { url = it }
                OutlinedButton({ Downloads.start(context, url.trim(), ModelStore.safeName(url.trim().substringBefore('?')), null, wifi); url = "" }, enabled = Downloads.isValidUrl(url.trim())) { Text(tr("Download from link", "লিংক থেকে ডাউনলোড")) }
                Hint(tr("Files from other links are not checked against a known fingerprint. Use sources you trust.", "অন্য লিংকের ফাইল যাচাই করা যায় না। বিশ্বস্ত উৎস ব্যবহার করুন।"))
                work.filter { !it.state.isFinished || it.state == WorkInfo.State.FAILED }.forEach { w ->
                    val file = w.tags.firstOrNull { it.startsWith("file:") }?.removePrefix("file:").orEmpty()
                    if (w.state == WorkInfo.State.FAILED) ErrorText("$file: ${w.outputData.getString("error").orEmpty()}")
                    else {
                        Text(file)
                        if (w.state == WorkInfo.State.RUNNING) { val p = w.progress.getFloat("progress", 0f); LinearProgressIndicator({ p }, Modifier.fillMaxWidth()) }
                        else Hint(tr("Waiting for the network…", "নেটওয়ার্কের অপেক্ষায়…"))
                        TextButton({ Downloads.cancel(context, file) }) { Text(tr("Cancel", "বাতিল")) }
                    }
                }
            }
        }
        item {
            Section(tr("Settings for local models", "লোকাল মডেলের সেটিংস")) {
                fun set(change: LocalConfig.() -> LocalConfig) = c.settings.update { it.copy(local = it.local.change()) }
                Choice(tr("Context size (more needs more memory)", "কনটেক্সট (বেশি হলে মেমরি বেশি লাগে)"), listOf(2048, 4096, 8192), s.local.contextSize, { "$it" + if (it == MemoryAdvisor.recommendedContext(memory.totalMem)) tr(" (recommended)", " (প্রস্তাবিত)") else "" }) { set { copy(contextSize = it) } }
                Number(tr("Processor threads", "প্রসেসর থ্রেড"), s.local.threads.toFloat(), 1f..8f, 6, "%.0f") { set { copy(threads = it.toInt()) } }
                Number(tr("Creativity (temperature)", "সৃজনশীলতা (temperature)"), s.local.temperature, 0f..1.5f, 14, "%.1f") { set { copy(temperature = it) } }
                Number("Top-p", s.local.topP, 0.1f..1f, 17, "%.2f") { set { copy(topP = it) } }
                Number(tr("Longest answer (tokens)", "সর্বোচ্চ উত্তর (টোকেন)"), s.local.maxTokens.toFloat(), 128f..2048f, 14, "%.0f") { set { copy(maxTokens = it.toInt()) } }
                Number(tr("Free the memory after (minutes)", "মেমরি খালি হবে (মিনিট)"), s.local.unloadAfterMinutes.toFloat(), 1f..30f, 28, "%.0f") { set { copy(unloadAfterMinutes = it.toInt()) } }
                TextButton({ set { LocalConfig(contextSize = MemoryAdvisor.recommendedContext(memory.totalMem)) } }) { Text(tr("Recommended settings", "প্রস্তাবিত সেটিংস")) }
            }
        }
    }
    remove?.let { m ->
        Confirm(tr("Delete this model?", "মডেলটি মুছবেন?"), "${m.id} (${gigabytes(m.info.fileSize)})", tr("Delete", "মুছুন"), { remove = null }) {
            scope.launch { if (status.loadedModel == m.id) c.llama.unload(); c.models.delete(m); if (s.config(ProviderId.LOCAL).model == m.id) use("") }
        }
    }
}

@Composable
private fun Number(title: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int, format: String, onChange: (Float) -> Unit) {
    var x by remember(value) { mutableFloatStateOf(value) }
    Column {
        Text("$title: ${format.format(x)}")
        Slider(x, { x = it }, valueRange = range, steps = steps, onValueChangeFinished = { onChange(x) })
    }
}
