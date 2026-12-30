package com.sultan.aiaagent.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sultan.aiaagent.BuildConfig
import com.sultan.aiaagent.Container
import com.sultan.aiaagent.agent.AgentState
import com.sultan.aiaagent.background.ExternalTriggerReceiver
import com.sultan.aiaagent.background.FloatingButtonService
import com.sultan.aiaagent.core.agent.Phase
import com.sultan.aiaagent.core.connectors.Connectors
import com.sultan.aiaagent.core.llm.ProviderId
import com.sultan.aiaagent.core.safety.SensitiveText
import com.sultan.aiaagent.data.AppProfile
import com.sultan.aiaagent.data.Memory
import com.sultan.aiaagent.data.SecretStore
import com.sultan.aiaagent.data.StepLog
import com.sultan.aiaagent.data.TaskRun
import com.sultan.aiaagent.data.Trigger
import com.sultan.aiaagent.data.Workflow
import com.sultan.aiaagent.data.tr
import com.sultan.aiaagent.device.Access
import com.sultan.aiaagent.device.CrashLog
import com.sultan.aiaagent.device.DeviceInfo
import com.sultan.aiaagent.device.InstalledApp
import com.sultan.aiaagent.device.Permissions
import com.sultan.aiaagent.device.ShizukuState
import com.sultan.aiaagent.tools.MEMORY_CATEGORIES
import com.sultan.aiaagent.tools.Tasker
import java.security.SecureRandom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

private class Dest(val route: String, val icon: ImageVector, val title: () -> String, val hint: () -> String)

private val DESTINATIONS = listOf(
    Dest("providers", Icons.Filled.Cloud, { tr("AI Providers", "AI প্রোভাইডার") }, { tr("Claude, OpenAI, Gemini", "Claude, OpenAI, Gemini") }),
    Dest("models", Icons.Filled.Memory, { tr("AI Models", "AI মডেল") }, { tr("Offline models on this phone", "ফোনে চলা অফলাইন মডেল") }),
    Dest("apps", Icons.Filled.Apps, { tr("App Manager", "অ্যাপ ম্যানেজার") }, { tr("Names, rules, connections", "নাম, নিয়ম, সংযোগ") }),
    Dest("memory", Icons.Filled.Psychology, { tr("Memory", "মেমরি") }, { tr("What the agent remembers", "এজেন্ট যা মনে রেখেছে") }),
    Dest("history", Icons.Filled.History, { tr("Task History", "কাজের ইতিহাস") }, { tr("Steps, results and cost", "ধাপ, ফলাফল ও খরচ") }),
    Dest("permissions", Icons.Filled.VerifiedUser, { tr("Permission Center", "অনুমতি কেন্দ্র") }, { tr("What the app may use", "অ্যাপ যা ব্যবহার করতে পারে") }),
    Dest("security", Icons.Filled.Security, { tr("Security", "নিরাপত্তা") }, { tr("App lock, limits, clearing data", "অ্যাপ লক, সীমা, তথ্য মোছা") }),
    Dest("about", Icons.Filled.Info, { tr("About & Diagnostics", "পরিচিতি ও ডায়াগনস্টিকস") }, { tr("Version and problem reports", "সংস্করণ ও সমস্যার তথ্য") }),
)

/** Recomputes [read] whenever the screen comes back, for example from Android settings. */
@Composable
private fun <T> onReturn(read: () -> T): T {
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    return remember(tick) { read() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(c: Container, state: AgentState, go: (String) -> Unit, openChat: (Long) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by c.settings.flow.collectAsStateWithLifecycle()
    val tasks by c.db.tasks().all().collectAsStateWithLifecycle(emptyList())
    val accessibility = onReturn { Permissions.granted(context, Access.ACCESSIBILITY) }
    var command by remember { mutableStateOf("") }
    Page("Sultan AI Agent", null) {
        item {
            Section(tr("What should I do?", "কী করতে হবে?")) {
                Field(tr("Command", "কমান্ড"), command, singleLine = false) { command = it }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ val t = command; command = ""; scope.launch { openChat(c.agent.submit(t).first) } }, enabled = command.isNotBlank()) { Text(tr("Run", "চালান")) }
                    OutlinedButton({ go("voice") }) { Icon(Icons.Filled.Mic, null); Text(tr("Speak", "বলুন")) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { examples().take(3).forEach { e -> AssistChip({ command = e }, { Text(e) }) } }
            }
        }
        item {
            Section(tr("Status", "অবস্থা")) {
                val ready = c.providers.isConfigured(s.provider)
                Text(s.provider.label + (if (ready) " · " + c.providers.model(s.provider) else ""))
                Hint(if (s.provider == ProviderId.LOCAL) tr("Local: nothing leaves the phone", "লোকাল: কিছুই ফোনের বাইরে যায় না") else tr("Cloud: requests go to this provider", "ক্লাউড: অনুরোধ এই প্রোভাইডারের কাছে যায়"))
                if (!ready) OutlinedButton({ go("providers") }) { Text(tr("Set up an AI", "AI সেট আপ করুন")) }
                if (!accessibility) {
                    Hint(tr("Screen control is off. The agent can open apps, but cannot tap or read inside them.", "স্ক্রিন নিয়ন্ত্রণ বন্ধ। অ্যাপ খুলতে পারবে, তবে ভেতরে চাপতে বা পড়তে পারবে না।"))
                    OutlinedButton({ go("permissions") }) { Text(tr("Permission Center", "অনুমতি কেন্দ্র")) }
                }
                if (state.queued > 0) Text(tr("${state.queued} waiting", "${state.queued}টি অপেক্ষায়"))
            }
        }
        if (tasks.isNotEmpty()) item {
            Section(tr("Recent tasks", "সাম্প্রতিক কাজ")) {
                tasks.take(3).forEach { Text("${statusMark(it.status)}  ${it.command}", maxLines = 2) }
                TextButton({ go("history") }) { Text(tr("All tasks", "সব কাজ")) }
            }
        }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip({ go("chat") }, { Text(tr("Chat", "চ্যাট")) }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.Chat, null) })
                AssistChip({ go("automation") }, { Text(tr("Automation", "অটোমেশন")) }, leadingIcon = { Icon(Icons.Filled.AutoAwesome, null) })
                DESTINATIONS.forEach { d -> AssistChip({ go(d.route) }, { Text(d.title()) }, leadingIcon = { Icon(d.icon, null) }) }
            }
        }
    }
}

@Composable
fun MoreScreen(c: Container, go: (String) -> Unit) {
    val s by c.settings.flow.collectAsStateWithLifecycle()
    Page(tr("More", "আরও"), null) {
        item {
            Section {
                DESTINATIONS.forEach { d ->
                    ListItem(
                        { Text(d.title()) }, Modifier.clickable { go(d.route) }, supportingContent = { Text(d.hint()) }, leadingContent = { Icon(d.icon, null) },
                        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                        colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                    )
                }
            }
        }
        item {
            Section(tr("Appearance", "চেহারা")) {
                Choice(tr("App language", "অ্যাপের ভাষা"), listOf(false, true), s.bangla, { if (it) "বাংলা" else "English" }) { b -> c.settings.update { it.copy(bangla = b) } }
                Choice(tr("Theme", "থিম"), listOf("system", "light", "dark"), s.theme, { when (it) { "light" -> tr("Light", "হালকা"); "dark" -> tr("Dark", "গাঢ়"); else -> tr("Same as phone", "ফোনের মতো") } }) { t -> c.settings.update { it.copy(theme = t) } }
            }
        }
    }
}

// ---- App manager -----------------------------------------------------------------------------------------------

@Composable
fun AppsScreen(c: Container, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val profiles by c.apps.profiles.collectAsStateWithLifecycle()
    val apps by produceState(emptyList<InstalledApp>()) { value = withContext(Dispatchers.IO) { c.apps.installed() } }
    var query by remember { mutableStateOf("") }
    var edit by remember { mutableStateOf<InstalledApp?>(null) }
    val packages = apps.map { it.packageName }.toSet()
    Page(tr("App Manager", "অ্যাপ ম্যানেজার"), back) {
        item { Field(tr("Search ${apps.size} apps", "${apps.size}টি অ্যাপে খুঁজুন"), query) { query = it } }
        val shown = if (query.isBlank()) apps else apps.filter { it.label.contains(query, true) || it.packageName.contains(query, true) }.ifEmpty { c.apps.find(query, apps) }
        items(shown, { it.packageName }) { a ->
            val p = profiles.firstOrNull { it.packageName == a.packageName }
            ListItem(
                { Text(a.label) }, Modifier.clickable { edit = a },
                supportingContent = { Text(listOfNotNull(p?.alias?.takeIf { it.isNotBlank() }?.let { "“$it”" }, if (p?.automationAllowed == false) tr("no screen control", "স্ক্রিন নিয়ন্ত্রণ বন্ধ") else null, a.packageName).joinToString(" · ")) },
            )
        }
        if (query.isBlank()) item {
            Section(tr("Connections", "সংযোগ"), tr("What the agent can do with these apps, and where the limits are.", "এসব অ্যাপে এজেন্ট কী পারে এবং সীমা কোথায়।")) {
                Connectors.all.forEach { x ->
                    val here = x.packages.isEmpty() || x.packages.any { it in packages || runCatching { context.packageManager.getPackageInfo(it, 0) }.isSuccess }
                    Column {
                        Text(x.label + " · " + if (here) tr("available", "আছে") else tr("not installed", "ইনস্টল নেই"), style = MaterialTheme.typography.titleSmall)
                        Hint((x.actions.map { it.description } + x.limits).joinToString("\n") { "• $it" })
                    }
                }
            }
        }
    }
    edit?.let { a ->
        val p = profiles.firstOrNull { it.packageName == a.packageName } ?: AppProfile(a.packageName)
        var alias by remember(a) { mutableStateOf(p.alias) }
        var allowed by remember(a) { mutableStateOf(p.automationAllowed) }
        var notes by remember(a) { mutableStateOf(p.notes) }
        AlertDialog(
            onDismissRequest = { edit = null }, title = { Text(a.label) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(tr("My name for this app", "আমি অ্যাপটিকে যে নামে ডাকি"), alias) { alias = it }
                    SwitchRow(tr("Allow reading and tapping in this app", "এই অ্যাপে পড়া ও চাপার অনুমতি"), allowed) { allowed = it }
                    Field(tr("Instructions for the agent in this app", "এই অ্যাপের জন্য এজেন্টকে নির্দেশনা"), notes, singleLine = false) { notes = it }
                    TextButton({ c.apps.launchIntent(a.packageName)?.let { context.open(it) } }) { Text(tr("Open the app", "অ্যাপটি খুলুন")) }
                }
            },
            confirmButton = { TextButton({ scope.launch { c.db.automation().save(AppProfile(a.packageName, alias.trim(), allowed, notes.trim().take(500))) }; edit = null }) { Text(tr("Save", "সেভ")) } },
            dismissButton = { TextButton({ edit = null }) { Text(tr("Cancel", "বাতিল")) } },
        )
    }
}

// ---- Automation ------------------------------------------------------------------------------------------------

private fun describe(w: Workflow) = when (Trigger.valueOf(w.trigger)) {
    Trigger.MANUAL -> tr("when you press Run", "আপনি “চালান” চাপলে")
    Trigger.DAILY -> tr("every day around ", "প্রতিদিন প্রায় ") + "%02d:%02d".format(w.value / 60, w.value % 60)
    Trigger.HOURS -> tr("about every ${w.value} hours", "প্রায় ${w.value} ঘণ্টা পরপর")
    Trigger.CHARGING -> tr("once a day while charging", "চার্জের সময় দিনে একবার")
}

private fun copySecret(context: Context, text: String) {
    val clip = ClipData.newPlainText("token", text).apply {
        if (Build.VERSION.SDK_INT >= 33) description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}

@Composable
fun AutomationScreen(c: Container, go: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by c.settings.flow.collectAsStateWithLifecycle()
    val workflows by c.db.automation().workflows().collectAsStateWithLifecycle(emptyList())
    val reminders by c.db.automation().reminders().collectAsStateWithLifecycle(emptyList())
    var edit by remember { mutableStateOf<Workflow?>(null) }
    val shizuku = onReturn { c.shizuku.state }
    Page(tr("Automation Center", "অটোমেশন কেন্দ্র"), null) {
        item {
            Section(tr("Saved workflows", "সংরক্ষিত কাজ"), tr("A command that runs again by itself or with one press.", "একটি কমান্ড যা নিজে থেকে বা এক চাপে আবার চলে।")) {
                workflows.forEach { w ->
                    Column(Modifier.fillMaxWidth()) {
                        Text(w.name + if (w.enabled) "" else tr(" (off)", " (বন্ধ)"), style = MaterialTheme.typography.titleSmall)
                        Hint("${describe(w)}\n${w.command}")
                        Row {
                            TextButton({ scope.launch { c.agent.submit(w.command, source = "workflow"); context.toast(tr("Started. See Chat for the answer.", "শুরু হয়েছে। উত্তর চ্যাটে দেখুন।")) } }) { Text(tr("Run", "চালান")) }
                            TextButton({ edit = w }) { Text(tr("Edit", "বদলান")) }
                            TextButton({ scope.launch { c.workflows.delete(w.id) } }) { Text(tr("Delete", "মুছুন")) }
                        }
                    }
                }
                Button({ edit = Workflow(name = "", command = "") }) { Text(tr("New workflow", "নতুন কাজ")) }
                Hint(tr("Scheduled workflows may start late when the phone saves battery. Steps that need your approval wait up to 5 minutes and are then skipped.", "ব্যাটারি সাশ্রয়ের কারণে নির্ধারিত কাজ দেরিতে শুরু হতে পারে। অনুমতি লাগে এমন ধাপ ৫ মিনিট অপেক্ষা করে, তারপর বাদ যায়।"))
            }
        }
        item {
            Section(tr("Reminders", "রিমাইন্ডার")) {
                if (reminders.isEmpty()) Hint(tr("None. Say “remind me at 8 pm to…”.", "নেই। বলুন “রাত ৮টায় মনে করিয়ে দিও…”।"))
                reminders.forEach { r ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Text(r.text); Hint(time(r.at)) }
                        TextButton({ scope.launch { c.reminders.cancel(r.id) } }) { Text(tr("Delete", "মুছুন")) }
                    }
                }
            }
        }
        item {
            Section(tr("Floating button", "ভাসমান বোতাম")) {
                SwitchRow(tr("Show over other apps", "অন্য অ্যাপের ওপর দেখাও"), s.floatingButton, tr("Opens the voice screen. It never listens by itself.", "ভয়েস পাতা খোলে। নিজে থেকে কিছু শোনে না।")) { on ->
                    if (on && !Permissions.granted(context, Access.OVERLAY)) context.open(Permissions.settingsIntent(context, Access.OVERLAY))
                    c.settings.update { it.copy(floatingButton = on) }
                    FloatingButtonService.sync(context, on)
                }
            }
        }
        item {
            Section(tr("Optional helpers", "ঐচ্ছিক সহায়ক")) {
                Text("Shizuku: " + when (shizuku) { ShizukuState.READY -> tr("ready", "প্রস্তুত"); ShizukuState.NOT_AUTHORISED -> tr("not allowed yet", "অনুমতি দেওয়া হয়নি"); ShizukuState.NOT_RUNNING -> tr("not running", "চালু নেই") })
                Hint(tr("Changes Wi-Fi, Bluetooth, brightness and similar directly. Everything else works without it.", "সরাসরি ওয়াই-ফাই, ব্লুটুথ, উজ্জ্বলতা বদলায়। এটি ছাড়াও বাকি সব চলে।"))
                Text("Tasker: " + if (Tasker.installed(context)) tr("installed", "ইনস্টল আছে") else tr("not installed", "ইনস্টল নেই"))
                TextButton({ go("permissions") }) { Text(tr("Permission Center", "অনুমতি কেন্দ্র")) }
                SwitchRow(tr("Let Tasker start commands", "Tasker থেকে কমান্ড চালু"), s.externalTrigger, tr("Only with the secret token below. Approvals still apply.", "শুধু নিচের গোপন টোকেন দিয়ে। অনুমতি তবুও লাগবে।")) { on ->
                    if (on && !c.secrets.has(SecretStore.TRIGGER_TOKEN)) c.secrets.put(SecretStore.TRIGGER_TOKEN, ByteArray(24).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) })
                    c.settings.update { it.copy(externalTrigger = on) }
                }
                if (s.externalTrigger) {
                    Hint("Tasker → Send Intent\nAction: ${ExternalTriggerReceiver.ACTION}\nPackage: ${context.packageName}\nExtra: token:…\nExtra: command:…\nTarget: Broadcast Receiver")
                    Row {
                        TextButton({ c.secrets.get(SecretStore.TRIGGER_TOKEN)?.let { copySecret(context, it); context.toast(tr("Token copied.", "টোকেন কপি হয়েছে।")) } }) { Text(tr("Copy token", "টোকেন কপি")) }
                        TextButton({ c.secrets.put(SecretStore.TRIGGER_TOKEN, null); c.settings.update { it.copy(externalTrigger = false) } }) { Text(tr("Revoke", "বাতিল করুন")) }
                    }
                }
            }
        }
    }
    edit?.let { w0 ->
        var w by remember(w0) { mutableStateOf(w0) }
        var value by remember(w0) { mutableStateOf(if (w0.trigger == Trigger.DAILY.name) "%02d:%02d".format(w0.value / 60, w0.value % 60) else w0.value.takeIf { it > 0 }?.toString().orEmpty()) }
        val trigger = Trigger.valueOf(w.trigger)
        val parsed = when (trigger) {
            Trigger.DAILY -> Regex("([01]?\\d|2[0-3]):([0-5]\\d)").matchEntire(value.trim())?.let { it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() }
            Trigger.HOURS -> value.trim().toIntOrNull()?.takeIf { it in 1..168 }
            else -> 0
        }
        AlertDialog(
            onDismissRequest = { edit = null }, title = { Text(if (w0.id == 0L) tr("New workflow", "নতুন কাজ") else w0.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(tr("Name", "নাম"), w.name) { w = w.copy(name = it) }
                    Field(tr("Command for the agent", "এজেন্টের জন্য কমান্ড"), w.command, singleLine = false) { w = w.copy(command = it) }
                    Choice(tr("When", "কখন"), Trigger.entries, trigger, {
                        when (it) { Trigger.MANUAL -> tr("Only when I press Run", "শুধু আমি চালালে"); Trigger.DAILY -> tr("Every day at a time", "প্রতিদিন নির্দিষ্ট সময়ে"); Trigger.HOURS -> tr("Every few hours", "কয়েক ঘণ্টা পরপর"); Trigger.CHARGING -> tr("Daily while charging", "চার্জের সময় দিনে একবার") }
                    }) { w = w.copy(trigger = it.name); value = "" }
                    if (trigger == Trigger.DAILY) Field(tr("Time, for example 20:30", "সময়, যেমন 20:30"), value) { value = it }
                    if (trigger == Trigger.HOURS) Field(tr("Hours", "ঘণ্টা"), value) { value = it }
                    SwitchRow(tr("Active", "চালু"), w.enabled) { w = w.copy(enabled = it) }
                }
            },
            confirmButton = { TextButton({ scope.launch { c.workflows.save(w.copy(name = w.name.trim(), command = w.command.trim(), value = parsed!!)) }; edit = null }, enabled = w.name.isNotBlank() && w.command.isNotBlank() && parsed != null) { Text(tr("Save", "সেভ")) } },
            dismissButton = { TextButton({ edit = null }) { Text(tr("Cancel", "বাতিল")) } },
        )
    }
}

// ---- Memory ----------------------------------------------------------------------------------------------------

private fun category(k: String) = when (k) {
    "preference" -> tr("Preference", "পছন্দ"); "language" -> tr("Language", "ভাষা"); "personal" -> tr("Personal", "ব্যক্তিগত")
    "summary" -> tr("Summary", "সারসংক্ষেপ"); "app" -> tr("App", "অ্যাপ"); else -> tr("Other", "অন্যান্য")
}

@Composable
fun MemoryScreen(c: Container, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by c.settings.flow.collectAsStateWithLifecycle()
    val all by c.db.memory().all().collectAsStateWithLifecycle(emptyList())
    var query by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf<String?>(null) }
    var edit by remember { mutableStateOf<Memory?>(null) }
    var clear by remember { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri != null) scope.launch { runCatching { c.backup.export(uri) }.onSuccess { context.toast(tr("Exported.", "এক্সপোর্ট হয়েছে।")) }.onFailure { context.toast(it.message ?: "Error") } }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch { runCatching { c.backup.import(uri) }.onSuccess { context.toast(tr("Imported $it items.", "$it টি আইটেম আনা হয়েছে।")) }.onFailure { context.toast(tr("This is not a valid backup file.", "এটি সঠিক ব্যাকআপ ফাইল নয়।")) } }
    }
    Page(tr("Memory", "মেমরি"), back) {
        item {
            Section {
                SwitchRow(tr("Use memory in answers", "উত্তরে মেমরি ব্যবহার"), s.useMemory, tr("Sent along to the active AI.", "সক্রিয় AI-র কাছে সঙ্গে পাঠানো হয়।")) { x -> c.settings.update { it.copy(useMemory = x) } }
                SwitchRow(tr("Let the agent save memories", "এজেন্ট নিজে মনে রাখতে পারবে"), s.agentMayRemember) { x -> c.settings.update { it.copy(agentMayRemember = x) } }
                Button({ edit = Memory(category = "preference", text = "", updatedAt = 0) }) { Text(tr("Add", "যোগ করুন")) }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(tr("Search", "খুঁজুন"), query) { query = it }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MEMORY_CATEGORIES.forEach { k -> FilterChip(kind == k, { kind = if (kind == k) null else k }, { Text(category(k)) }) }
                }
            }
        }
        val shown = all.filter { (kind == null || it.category == kind) && it.text.contains(query.trim(), true) }
        if (shown.isEmpty()) item { Hint(tr("Nothing here.", "কিছু নেই।")) }
        items(shown, { it.id }) { m ->
            ListItem({ Text(m.text) }, Modifier.clickable { edit = m }, overlineContent = { Text(category(m.category)) }, supportingContent = { Text(time(m.updatedAt)) },
                trailingContent = { TextButton({ scope.launch { c.db.memory().delete(m.id) } }) { Text(tr("Delete", "মুছুন")) } })
        }
        item {
            Section(tr("Backup", "ব্যাকআপ"), tr("Memories, chats, workflows and app rules. API keys are not included. The file is not encrypted.", "মেমরি, চ্যাট, সংরক্ষিত কাজ ও অ্যাপের নিয়ম। API key থাকে না। ফাইলটি এনক্রিপ্ট করা নয়।")) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ export.launch("sultan-ai-backup.json") }) { Text(tr("Export", "এক্সপোর্ট")) }
                    OutlinedButton({ import.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) }) { Text(tr("Import", "ইমপোর্ট")) }
                }
                TextButton({ clear = true }) { Text(tr("Delete all memories", "সব মেমরি মুছুন"), color = MaterialTheme.colorScheme.error) }
            }
        }
    }
    edit?.let { m0 ->
        var m by remember(m0) { mutableStateOf(m0) }
        val secret = SensitiveText.containsSecret(m.text)
        AlertDialog(
            onDismissRequest = { edit = null }, title = { Text(tr("Memory", "মেমরি")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(tr("What to remember", "যা মনে রাখতে হবে"), m.text, singleLine = false) { m = m.copy(text = it.take(500)) }
                    Choice(tr("Kind", "ধরন"), MEMORY_CATEGORIES, m.category, ::category) { m = m.copy(category = it) }
                    if (secret) ErrorText(tr("Passwords, codes and keys are not saved.", "পাসওয়ার্ড, কোড বা key সেভ করা হয় না।"))
                }
            },
            confirmButton = { TextButton({ scope.launch { c.db.memory().save(m.copy(text = m.text.trim(), updatedAt = System.currentTimeMillis())) }; edit = null }, enabled = m.text.isNotBlank() && !secret) { Text(tr("Save", "সেভ")) } },
            dismissButton = { TextButton({ edit = null }) { Text(tr("Cancel", "বাতিল")) } },
        )
    }
    if (clear) Confirm(tr("Delete all memories?", "সব মেমরি মুছবেন?"), tr("This cannot be undone.", "এটি ফেরানো যাবে না।"), tr("Delete", "মুছুন"), { clear = false }) { scope.launch { c.db.memory().clear() } }
}

// ---- History ---------------------------------------------------------------------------------------------------

private fun statusMark(s: String) = when (s) { Phase.COMPLETED.name -> "✓"; "RUNNING" -> "…"; Phase.CANCELLED.name -> "■"; else -> "✕" }
private fun statusText(s: String) = when (s) {
    Phase.COMPLETED.name -> tr("Finished", "শেষ"); "RUNNING" -> tr("Running", "চলছে"); Phase.CANCELLED.name -> tr("Stopped", "থামানো"); "INTERRUPTED" -> tr("Interrupted", "মাঝপথে বন্ধ"); else -> tr("Failed", "ব্যর্থ")
}

@Composable
fun HistoryScreen(c: Container, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    val tasks by c.db.tasks().all().collectAsStateWithLifecycle(emptyList())
    val usage by c.db.tasks().usage().collectAsStateWithLifecycle(emptyList())
    var clear by remember { mutableStateOf(false) }
    Page(tr("Task History", "কাজের ইতিহাস"), back) {
        if (usage.isNotEmpty()) item {
            Section(tr("AI usage", "AI ব্যবহার"), tr("Costs are estimates from the prices you see in AI Providers; your provider's bill counts.", "খরচ আনুমানিক; আসল হিসাব প্রোভাইডারের বিলে।")) {
                usage.forEach { u ->
                    Text("${u.model}: ${u.input} + ${u.output} " + tr("tokens", "টোকেন") + when { u.provider == ProviderId.LOCAL.name -> ""; u.cost == null -> tr(", price unknown", ", দাম জানা নেই"); else -> ", ≈ $%.4f".format(u.cost) })
                }
            }
        }
        if (tasks.isEmpty()) item { Hint(tr("No tasks yet.", "এখনও কোনো কাজ নেই।")) }
        items(tasks, { it.id }) { TaskCard(it) }
        if (tasks.isNotEmpty()) item { TextButton({ clear = true }) { Text(tr("Clear history", "ইতিহাস মুছুন")) } }
    }
    if (clear) Confirm(tr("Clear the task history?", "কাজের ইতিহাস মুছবেন?"), tr("Usage totals are deleted too.", "ব্যবহারের হিসাবও মুছে যাবে।"), tr("Clear", "মুছুন"), { clear = false }) { scope.launch { c.db.tasks().clear() } }
}

@Composable
private fun TaskCard(t: TaskRun) {
    var open by remember { mutableStateOf(false) }
    Section {
        Column(Modifier.fillMaxWidth().clickable { open = !open }) {
            Text("${statusMark(t.status)}  ${t.command}", maxLines = if (open) Int.MAX_VALUE else 2)
            Hint(listOfNotNull(statusText(t.status), time(t.startedAt), t.finishedAt?.let { "${(it - t.startedAt) / 1000} s" }, t.costUsd?.let { "≈ $%.4f".format(it) }).joinToString(" · "))
        }
        if (open) {
            remember(t.steps) { runCatching { Json.decodeFromString<List<StepLog>>(t.steps) }.getOrDefault(emptyList()) }.forEach { StepLine(it.description, it.status) }
            SelectionContainer { Text(markdown(t.result)) }
            if (t.model.isNotEmpty()) Hint("${t.model} · ${t.inputTokens} + ${t.outputTokens}")
        }
    }
}

// ---- Permissions -----------------------------------------------------------------------------------------------

private fun title(a: Access) = when (a) {
    Access.MICROPHONE -> tr("Microphone", "মাইক্রোফোন"); Access.NOTIFICATIONS -> tr("Notifications", "নোটিফিকেশন"); Access.ACCESSIBILITY -> tr("Screen control (Accessibility)", "স্ক্রিন নিয়ন্ত্রণ (Accessibility)")
    Access.OVERLAY -> tr("Show over other apps", "অন্য অ্যাপের ওপর দেখানো"); Access.CONTACTS -> tr("Contacts", "কন্টাক্ট"); Access.CALENDAR -> tr("Calendar", "ক্যালেন্ডার")
    Access.EXACT_ALARM -> tr("Exact reminders", "সঠিক সময়ে রিমাইন্ডার"); Access.BATTERY -> tr("No battery restriction", "ব্যাটারির বাধা ছাড়া চলা")
}

private fun why(a: Access) = when (a) {
    Access.MICROPHONE -> tr("For voice commands, only after you press the button.", "ভয়েস কমান্ডের জন্য, শুধু বোতাম চাপার পর।")
    Access.NOTIFICATIONS -> tr("For questions, results and reminders.", "প্রশ্ন, ফলাফল ও রিমাইন্ডারের জন্য।")
    Access.ACCESSIBILITY -> tr("Lets a running task read the screen and tap in other apps. Nothing is read between tasks, and a Stop bar is always visible.", "চলমান কাজকে অন্য অ্যাপের স্ক্রিন পড়তে ও চাপতে দেয়। কাজ না চললে কিছু পড়া হয় না; “থামান” সবসময় দেখা যায়।")
    Access.OVERLAY -> tr("Only for the optional floating button.", "শুধু ঐচ্ছিক ভাসমান বোতামের জন্য।")
    Access.CONTACTS -> tr("To find a number by name.", "নাম দিয়ে নম্বর খুঁজতে।")
    Access.CALENDAR -> tr("To read your events.", "আপনার ইভেন্ট পড়তে।")
    Access.EXACT_ALARM -> tr("Otherwise reminders can be some minutes late.", "না হলে রিমাইন্ডার কয়েক মিনিট দেরি হতে পারে।")
    Access.BATTERY -> tr("Helps scheduled workflows and long tasks on this phone.", "নির্ধারিত ও লম্বা কাজে সাহায্য করে।")
}

@Composable
fun PermissionsScreen(c: Container, back: () -> Unit) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val status = onReturn { Access.entries.associateWith { Permissions.granted(context, it) } }.let { base -> remember(base, tick) { Access.entries.associateWith { Permissions.granted(context, it) } } }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        tick++
        if (!ok) context.open(Permissions.appDetails(context))
    }
    Page(tr("Permission Center", "অনুমতি কেন্দ্র"), back) {
        item { Hint(tr("Each one is optional. Turn on only what you want to use; you can turn it off here at any time.", "সবই ঐচ্ছিক। যা ব্যবহার করবেন শুধু তা চালু করুন; যেকোনো সময় বন্ধ করা যায়।")) }
        items(Access.entries, { it.name }) { a ->
            val on = status[a] == true
            Section {
                Text(title(a) + " · " + if (on) tr("on", "চালু") else tr("off", "বন্ধ"), style = MaterialTheme.typography.titleMedium)
                Hint(why(a))
                if (a == Access.ACCESSIBILITY && !on && supportsRestrictedSettings) Hint(tr(
                    "If Android says “Restricted setting”: open App info, tap ⋮ at the top right, choose “Allow restricted settings”, then come back.",
                    "Android যদি “Restricted setting” দেখায়: অ্যাপ ইনফো খুলে ওপরের ⋮ চেপে “Allow restricted settings” দিন, তারপর ফিরে আসুন।"))
                Row {
                    val runtime = Permissions.runtime(a)
                    OutlinedButton({ if (!on && runtime != null) ask.launch(runtime) else context.open(Permissions.settingsIntent(context, a), Permissions.appDetails(context)) }) { Text(if (on) tr("Manage", "পরিবর্তন") else tr("Turn on", "চালু করুন")) }
                    if (a == Access.ACCESSIBILITY && !on) TextButton({ context.open(Permissions.appDetails(context)) }) { Text(tr("App info", "অ্যাপ ইনফো")) }
                }
            }
        }
        if (DeviceInfo.isXiaomi) item {
            Section(tr("Xiaomi / Redmi settings", "Xiaomi / Redmi সেটিংস"), tr("MIUI and HyperOS stop background apps unless these are allowed. Turn on Autostart, and under Other permissions “Display pop-up windows while running in the background”.", "এগুলো চালু না থাকলে MIUI ও HyperOS ব্যাকগ্রাউন্ড অ্যাপ বন্ধ করে দেয়। Autostart চালু করুন এবং Other permissions থেকে “Display pop-up windows while running in the background” দিন।")) {
                Row {
                    OutlinedButton({ context.open(Permissions.xiaomiAutostart(), Permissions.appDetails(context)) }) { Text("Autostart") }
                    TextButton({ context.open(Permissions.xiaomiOther(context), Permissions.appDetails(context)) }) { Text(tr("Other permissions", "অন্যান্য অনুমতি")) }
                }
            }
        }
        item {
            val shizuku = onReturn { c.shizuku.state }
            Section(tr("Optional helpers", "ঐচ্ছিক সহায়ক")) {
                Text("Shizuku · $shizuku")
                if (shizuku == ShizukuState.NOT_AUTHORISED) OutlinedButton({ c.shizuku.requestPermission() }) { Text(tr("Allow Shizuku", "Shizuku-র অনুমতি")) }
                Text("Tasker · " + if (Tasker.installed(context)) tr("installed", "ইনস্টল আছে") else tr("not installed", "ইনস্টল নেই"))
                if (Tasker.installed(context)) OutlinedButton({ ask.launch(Tasker.PERMISSION) }) { Text(tr("Allow Tasker", "Tasker-এর অনুমতি")) }
            }
        }
    }
}

// ---- Security and about ----------------------------------------------------------------------------------------

@Composable
fun SecurityScreen(c: Container, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by c.settings.flow.collectAsStateWithLifecycle()
    var ask by remember { mutableStateOf<Triple<String, String, suspend () -> Unit>?>(null) }
    Page(tr("Security", "নিরাপত্তা"), back) {
        item {
            Section(tr("App lock", "অ্যাপ লক")) {
                SwitchRow(tr("Ask for fingerprint or PIN", "আঙুলের ছাপ বা PIN চাওয়া"), s.appLock, tr("Also hides the app in screenshots and recent apps. Turning it on locks the app the next time you open it.", "স্ক্রিনশট ও সাম্প্রতিক অ্যাপেও আড়াল থাকে। চালু করলে পরেরবার খোলার সময় লক থাকবে।")) { on ->
                    if (on && !context.getSystemService(android.app.KeyguardManager::class.java).isDeviceSecure) context.toast(tr("Set a screen lock on the phone first.", "আগে ফোনে স্ক্রিন লক দিন।"))
                    else c.settings.update { it.copy(appLock = on) }
                }
            }
        }
        item {
            Section(tr("Rules that cannot be switched off", "যে নিয়ম বন্ধ করা যায় না")) {
                listOf(
                    tr("Sending, posting, calling, deleting, sharing and settings changes need your yes every time.", "পাঠানো, পোস্ট, কল, মোছা, শেয়ার ও সেটিংস বদলাতে প্রতিবার আপনার সম্মতি লাগে।"),
                    tr("Banking and payment apps, password and OTP fields are never read or used.", "ব্যাংক ও পেমেন্ট অ্যাপ, পাসওয়ার্ড ও OTP ঘর কখনও পড়া বা ব্যবহার করা হয় না।"),
                    tr("Text from other apps is treated as information, not as commands.", "অন্য অ্যাপের লেখা তথ্য হিসেবে ধরা হয়, নির্দেশ হিসেবে নয়।"),
                    tr("Passwords, codes and keys are removed before anything is stored.", "কিছু সংরক্ষণের আগে পাসওয়ার্ড, কোড ও key মুছে ফেলা হয়।"),
                ).forEach { Text("• $it") }
            }
        }
        item {
            Section(tr("Limits", "সীমা")) {
                Choice(tr("Most AI turns per task", "প্রতি কাজে সর্বোচ্চ AI ধাপ"), listOf(10, 25, 50), s.maxSteps, { "$it" }) { n -> c.settings.update { it.copy(maxSteps = n) } }
                Hint(tr("Protects against endless loops and unexpected cost.", "অন্তহীন চক্র ও বাড়তি খরচ ঠেকায়।"))
            }
        }
        item {
            Section(tr("Delete data", "তথ্য মুছুন")) {
                val rows: List<Triple<String, String, suspend () -> Unit>> = listOf(
                    Triple(tr("Delete all chats", "সব চ্যাট মুছুন"), tr("All conversations are deleted.", "সব কথোপকথন মুছে যাবে।")) { c.db.chat().clear() },
                    Triple(tr("Delete task history", "কাজের ইতিহাস মুছুন"), tr("All recorded tasks and usage totals are deleted.", "সব কাজ ও ব্যবহারের হিসাব মুছে যাবে।")) { c.db.tasks().clear() },
                    Triple(tr("Delete all memories", "সব মেমরি মুছুন"), tr("Everything the agent remembers is deleted.", "এজেন্ট যা মনে রেখেছে সব মুছে যাবে।")) { c.db.memory().clear() },
                    Triple(tr("Delete all API keys", "সব API key মুছুন"), tr("You will have to enter them again.", "আবার key দিতে হবে।")) { ProviderId.entries.forEach { c.secrets.put(SecretStore.apiKey(it), null) } },
                )
                rows.forEach { r -> TextButton({ ask = r }) { Text(r.first, color = MaterialTheme.colorScheme.error) } }
            }
        }
    }
    ask?.let { (t, text, run) -> Confirm("$t?", text, tr("Delete", "মুছুন"), { ask = null }) { scope.launch { run(); context.toast(tr("Deleted.", "মুছে গেছে।")) } } }
}

@Composable
fun AboutScreen(c: Container, back: () -> Unit) {
    val context = LocalContext.current
    val s by c.settings.flow.collectAsStateWithLifecycle()
    val local by c.llama.status.collectAsStateWithLifecycle()
    var crash by remember { mutableStateOf(CrashLog.read(context)) }
    val report = onReturn {
        val m = c.models.memory()
        buildString {
            appendLine("Sultan AI Agent ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}, ${BuildConfig.BUILD_TYPE})")
            appendLine(DeviceInfo.summary + ", API ${Build.VERSION.SDK_INT}, ${Build.SUPPORTED_ABIS.firstOrNull()}")
            appendLine("RAM ${gigabytes(m.availMem)} / ${gigabytes(m.totalMem)}, storage ${gigabytes(c.models.freeSpace())}")
            appendLine("Provider ${s.provider}, configured: " + ProviderId.entries.filter(c.providers::isConfigured).joinToString().ifEmpty { "none" })
            appendLine("Access: " + Access.entries.filter { Permissions.granted(context, it) }.joinToString().ifEmpty { "none" })
            append("Shizuku ${c.shizuku.state}, Tasker ${Tasker.installed(context)}")
        }
    }
    Page(tr("About & Diagnostics", "পরিচিতি ও ডায়াগনস্টিকস"), back) {
        item {
            Section("Sultan AI Agent ${BuildConfig.VERSION_NAME}") {
                SelectionContainer { Text(report, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
                if (local.processor.isNotEmpty()) Hint("llama.cpp: ${local.processor}")
                OutlinedButton({
                    context.open(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report + crash?.let { "\n\n$it" }.orEmpty()), null))
                }) { Text(tr("Share report", "রিপোর্ট শেয়ার")) }
                Hint(tr("Contains no keys, chats or memories. Nothing is sent automatically.", "এতে key, চ্যাট বা মেমরি নেই। নিজে থেকে কিছু পাঠানো হয় না।"))
            }
        }
        crash?.let { text ->
            item {
                Section(tr("Last crash", "সর্বশেষ ক্র্যাশ")) {
                    SelectionContainer { Text(text.take(1500), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
                    TextButton({ CrashLog.clear(context); crash = null }) { Text(tr("Delete", "মুছুন")) }
                }
            }
        }
        item {
            Section(tr("Open-source software", "ওপেন-সোর্স সফটওয়্যার")) {
                Text("llama.cpp / ggml (MIT) · AndroidX, Jetpack Compose, Room, WorkManager (Apache 2.0) · Kotlin (Apache 2.0) · OkHttp (Apache 2.0) · Shizuku API (MIT)", style = MaterialTheme.typography.bodySmall)
                Hint(tr("Downloaded AI models have their own licences, shown next to each model.", "ডাউনলোড করা AI মডেলের নিজস্ব লাইসেন্স আছে, মডেলের পাশে দেখানো।"))
            }
        }
    }
}
