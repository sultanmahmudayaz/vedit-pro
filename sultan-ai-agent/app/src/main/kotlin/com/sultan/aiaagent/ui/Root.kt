package com.sultan.aiaagent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.sultan.aiaagent.Container
import com.sultan.aiaagent.Entry
import com.sultan.aiaagent.agent.AgentState
import com.sultan.aiaagent.agent.phaseLabel
import com.sultan.aiaagent.data.tr

private class Tab(val route: String, val icon: ImageVector, val label: () -> String)

private val TABS = listOf(
    Tab("home", Icons.Filled.Home) { tr("Home", "হোম") },
    Tab("chat", Icons.AutoMirrored.Filled.Chat) { tr("Chat", "চ্যাট") },
    Tab("voice", Icons.Filled.Mic) { tr("Voice", "ভয়েস") },
    Tab("automation", Icons.Filled.AutoAwesome) { tr("Automate", "অটোমেশন") },
    Tab("more", Icons.Filled.Menu) { tr("More", "আরও") },
)
private val ROUTES = setOf("home", "chat", "voice", "automation", "more", "models", "providers", "apps", "memory", "history", "permissions", "security", "about")

private fun NavHostController.tab(route: String) = navigate(route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}

@Composable
fun AgentRoot(c: Container, entry: Entry?, onEntryUsed: () -> Unit) {
    val settings by c.settings.flow.collectAsStateWithLifecycle()
    if (!settings.onboarded) return Onboarding(c)
    val nav = rememberNavController()
    val state by c.agent.state.collectAsStateWithLifecycle()
    var conversation by rememberSaveable { mutableLongStateOf(0L) }
    var draft by rememberSaveable { mutableStateOf("") }
    val route = nav.currentBackStackEntryAsState().value?.destination?.route

    LaunchedEffect(entry) {
        val e = entry ?: return@LaunchedEffect
        if (e.draft != null) { conversation = 0; draft = e.draft }
        if (e.conversation > 0) conversation = e.conversation
        e.route?.takeIf { it in ROUTES }?.let { if (it != nav.currentDestination?.route) nav.tab(it) }
        onEntryUsed()
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                TABS.forEach { t ->
                    NavigationBarItem(route == t.route, { if (route != t.route) nav.tab(t.route) }, { Icon(t.icon, null) }, label = { Text(t.label(), maxLines = 1) })
                }
            }
        },
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0),
    ) { p ->
        Column(Modifier.padding(p).consumeWindowInsets(p).fillMaxSize()) {
            NavHost(nav, "home", Modifier.weight(1f)) {
                val back: () -> Unit = { nav.popBackStack() }
                val go: (String) -> Unit = { nav.navigate(it) { launchSingleTop = true } }
                composable("home") { HomeScreen(c, state, { if (it in TABS.map { t -> t.route }) nav.tab(it) else go(it) }) { conversation = it; nav.tab("chat") } }
                composable("chat") { ChatScreen(c, state, conversation, { conversation = it }, draft, { draft = it }, go) }
                composable("voice") { VoiceScreen(c, state, conversation) { conversation = it } }
                composable("automation") { AutomationScreen(c, go) }
                composable("more") { MoreScreen(c, go) }
                composable("models") { ModelsScreen(c, back) }
                composable("providers") { ProvidersScreen(c, back, go) }
                composable("apps") { AppsScreen(c, back) }
                composable("memory") { MemoryScreen(c, back) }
                composable("history") { HistoryScreen(c, back) }
                composable("permissions") { PermissionsScreen(c, back) }
                composable("security") { SecurityScreen(c, back) }
                composable("about") { AboutScreen(c, back) }
            }
            if (state.running) RunningBar(state) { c.agent.stop() }
        }
    }
    state.approval?.let { a -> ApprovalDialog(a.description, a.reason) { yes -> c.agent.decide(a.id, yes) } }
    if (state.approval == null) state.requirement?.let { r ->
        AlertDialog(
            onDismissRequest = c.agent::dismissRequirement, title = { Text(tr("Something is missing", "একটি অনুমতি দরকার")) }, text = { Text(r.message) },
            confirmButton = { TextButton({ c.agent.dismissRequirement(); nav.navigate("permissions") { launchSingleTop = true } }) { Text(tr("Permission Center", "অনুমতি কেন্দ্র")) } },
            dismissButton = { TextButton(c.agent::dismissRequirement) { Text(tr("Not now", "এখন না")) } },
        )
    }
}

/** Visible on every screen while a task runs. */
@Composable
private fun RunningBar(s: AgentState, stop: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(phaseLabel(s.phase), style = MaterialTheme.typography.labelLarge)
                Text(s.steps.lastOrNull()?.description ?: s.command, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            }
            Button(stop) { Text(tr("Stop", "থামান")) }
        }
    }
}

@Composable
fun ApprovalDialog(description: String, reason: String, decide: (Boolean) -> Unit) = AlertDialog(
    onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
    title = { Text(tr("Allow this?", "এটি করার অনুমতি দেবেন?")) },
    text = {
        // A tap that passed through another app's overlay must not count as consent.
        val view = LocalView.current
        SideEffect { view.filterTouchesWhenObscured = true }
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) { Text(description); if (reason.isNotBlank()) Hint(reason) }
    },
    confirmButton = { Button({ decide(true) }) { Text(tr("Allow", "হ্যাঁ, করুন")) } },
    dismissButton = { OutlinedButton({ decide(false) }) { Text(tr("Don't allow", "না")) } },
)

@Composable
fun LockScreen(unlock: () -> Unit) = Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), Alignment.Center) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(Icons.Filled.Lock, null, tint = MaterialTheme.colorScheme.primary)
        Button(unlock) { Text(tr("Unlock", "আনলক করুন")) }
    }
}

@Composable
private fun Onboarding(c: Container) = Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    val settings by c.settings.flow.collectAsStateWithLifecycle()
    Column(Modifier.systemBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Sultan AI Agent", style = MaterialTheme.typography.headlineMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(false to "English", true to "বাংলা").forEach { (bn, name) ->
                if (settings.bangla == bn) Button({}) { Text(name) } else OutlinedButton({ c.settings.update { it.copy(bangla = bn) } }) { Text(name) }
            }
        }
        Text(tr("Tell the agent what you need, by text or voice. It plans the steps, uses your apps and reports what it did.", "লিখে বা বলে জানান কী দরকার। এজেন্ট ধাপ ঠিক করে, আপনার অ্যাপ ব্যবহার করে এবং কী করেছে তা জানায়।"))
        Section(tr("You stay in control", "নিয়ন্ত্রণ আপনার হাতে")) {
            Text(tr("• Sending, publishing, deleting and settings changes always ask you first.", "• কিছু পাঠানো, পোস্ট করা, মুছে ফেলা বা সেটিংস বদলানোর আগে সবসময় আপনাকে জিজ্ঞেস করবে।"))
            Text(tr("• Passwords, OTPs, banking and payment apps are off limits.", "• পাসওয়ার্ড, OTP, ব্যাংক ও পেমেন্ট অ্যাপে কাজ করবে না।"))
            Text(tr("• A Stop button is visible whenever it is working.", "• কাজ চলার সময় সবসময় “থামান” বোতাম দেখা যাবে।"))
            Text(tr("• The microphone listens only after you press it.", "• আপনি চাপ না দিলে মাইক্রোফোন চালু হয় না।"))
        }
        Section(tr("What leaves your phone", "কোন তথ্য ফোনের বাইরে যায়")) {
            Text(tr("With a cloud AI (Claude, OpenAI or Gemini), your messages, the memories you saved and the screen text a task needs are sent to that company. With Local AI everything stays on the phone.", "ক্লাউড AI (Claude, OpenAI বা Gemini) ব্যবহার করলে আপনার বার্তা, সংরক্ষিত মেমরি ও কাজের জন্য দরকারি স্ক্রিনের লেখা ওই কোম্পানির কাছে যায়। লোকাল AI ব্যবহার করলে সব ফোনেই থাকে।"))
        }
        Hint(tr("Next: add an AI in More → AI Providers. Quick commands such as “open YouTube” work without one.", "এরপর: “আরও → AI প্রোভাইডার” থেকে AI যোগ করুন। “ইউটিউব খোলো”-র মতো ছোট কমান্ড AI ছাড়াই চলে।"))
        Button({ c.settings.update { it.copy(onboarded = true) } }, Modifier.fillMaxWidth()) { Text(tr("Start", "শুরু করুন")) }
    }
}
