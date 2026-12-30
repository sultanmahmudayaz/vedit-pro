package com.sultan.aiaagent

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.sultan.aiaagent.background.ExternalTriggerReceiver
import com.sultan.aiaagent.background.Workflows
import com.sultan.aiaagent.core.agent.Phase
import com.sultan.aiaagent.data.Conversation
import com.sultan.aiaagent.data.Memory
import com.sultan.aiaagent.data.Message
import com.sultan.aiaagent.data.TaskRun
import com.sultan.aiaagent.ai.Downloads
import com.sultan.aiaagent.ai.ModelStore
import com.sultan.aiaagent.ui.markdown
import java.io.File
import java.time.LocalDateTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2000dp")
class ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val c get() = app.container

    @Before fun start() { c.settings.update { it.copy(onboarded = true) } }

    @Test fun `every screen opens in both languages and themes`() {
        listOf(false, true).forEach { bn ->
            c.settings.update { it.copy(bangla = bn, theme = if (bn) "dark" else "light") }
            val more = if (bn) "আরও" else "More"
            fun tab(t: String) { rule.onAllNodesWithText(t).onFirst().performClick(); rule.waitForIdle() }
            listOf(if (bn) "চ্যাট" else "Chat", if (bn) "ভয়েস" else "Voice", if (bn) "অটোমেশন" else "Automate", more).forEach(::tab)
            val screens = if (bn) listOf("AI প্রোভাইডার", "AI মডেল", "অ্যাপ ম্যানেজার", "মেমরি", "কাজের ইতিহাস", "অনুমতি কেন্দ্র", "নিরাপত্তা", "পরিচিতি ও ডায়াগনস্টিকস")
            else listOf("AI Providers", "AI Models", "App Manager", "Memory", "Task History", "Permission Center", "Security", "About & Diagnostics")
            screens.forEach { s ->
                rule.onAllNodesWithText(s).onFirst().performClick()
                rule.waitForIdle()
                rule.onAllNodes(androidx.compose.ui.test.hasContentDescription(if (bn) "পেছনে" else "Back")).onFirst().performClick()
                rule.waitForIdle()
            }
        }
    }

    @Test fun `a quick command runs without AI and is recorded`() = runBlocking {
        val name = ComponentName("org.example.notes", "org.example.notes.Main")
        shadowOf(app.packageManager).apply {
            addActivityIfNotPresent(name)
            addIntentFilterForActivity(name, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
            installPackage(android.content.pm.PackageInfo().apply {
                packageName = name.packageName
                applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = name.packageName; nonLocalizedLabel = "Notes" }
                activities = arrayOf(ActivityInfo().apply { packageName = name.packageName; this.name = name.className; nonLocalizedLabel = "Notes"; applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = name.packageName } })
            })
        }
        val (id, done) = c.agent.submit("open notes")
        val r = withTimeout(10_000) { done.await() }
        assertEquals(r.toString(), Phase.COMPLETED, r.phase)
        assertEquals("org.example.notes", generateSequence { shadowOf(app).nextStartedActivity }.first { it.component?.packageName == "org.example.notes" }.component!!.packageName)
        assertEquals(listOf(true, false), c.db.chat().recent(id, 5).map { it.fromUser })
        assertEquals("COMPLETED", c.db.tasks().all().first().first().status)
    }

    @Test fun `secrets are not stored in chat or history`() = runBlocking {
        val (id, done) = c.agent.submit("my password is hunter2, remember it")
        withTimeout(10_000) { done.await() }
        assertFalse((c.db.chat().recent(id, 5).joinToString { it.text } + c.db.chat().conversations().first() + c.db.tasks().all().first()).contains("hunter2"))
    }

    @Test fun `database keeps, removes and backs up data`() = runBlocking {
        val id = c.db.chat().insert(Conversation(title = "t", updatedAt = 1))
        c.db.chat().insert(Message(conversationId = id, fromUser = true, text = "হ্যালো", createdAt = 1))
        c.db.memory().save(Memory(category = "other", text = "fact", updatedAt = 1))
        val task = c.db.tasks().insert(TaskRun(command = "x", source = "chat", status = "RUNNING", startedAt = 1))
        c.db.tasks().closeInterrupted(5)
        assertEquals("INTERRUPTED", c.db.tasks().all().first().first { it.id == task }.status)
        val file = File(app.cacheDir, "b.json")
        shadowOf(app.contentResolver).registerOutputStream(android.net.Uri.fromFile(file), file.outputStream())
        c.backup.export(android.net.Uri.fromFile(file))
        assertTrue("হ্যালো" in file.readText())
        c.db.chat().delete(id)
        assertEquals(0, c.db.chat().allMessages().size)
        shadowOf(app.contentResolver).registerInputStream(android.net.Uri.fromFile(file), file.inputStream())
        c.backup.import(android.net.Uri.fromFile(file))
        assertEquals("হ্যালো", c.db.chat().allMessages().single().text)
        assertEquals(1, c.db.memory().latest(100).count { it.text == "fact" })
    }

    @Test fun `helpers`() {
        val noon = LocalDateTime.of(2026, 1, 1, 12, 0)
        assertEquals(60, Workflows.untilNext(13 * 60, noon).toMinutes())
        assertEquals(24 * 60, Workflows.untilNext(12 * 60, noon).toMinutes())
        assertFalse(ExternalTriggerReceiver.accepts(null, null)); assertFalse(ExternalTriggerReceiver.accepts("", "")); assertFalse(ExternalTriggerReceiver.accepts("a", "b"))
        assertTrue(ExternalTriggerReceiver.accepts("abc", "abc"))
        assertEquals("etc_passwd.gguf", ModelStore.safeName("../../etc passwd"))
        assertFalse(Downloads.isValidUrl("http://x.org/a.gguf")); assertTrue(Downloads.isValidUrl("https://x.org/a.gguf?download=true"))
        assertEquals("Title\n• a bold and code\nx < y", markdown("# Title\n- a **bold** and `code`\nx < y").text)
    }
}
