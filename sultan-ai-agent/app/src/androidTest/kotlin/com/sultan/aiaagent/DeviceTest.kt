package com.sultan.aiaagent

import android.app.NotificationManager
import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.sultan.aiaagent.automation.AgentAccessibilityService
import com.sultan.aiaagent.core.agent.Phase
import com.sultan.aiaagent.core.agent.RunResult
import com.sultan.aiaagent.core.agent.StepStatus
import com.sultan.aiaagent.core.llm.ProviderId
import com.sultan.aiaagent.data.AppSettings
import com.sultan.aiaagent.data.Price
import com.sultan.aiaagent.data.Reminder
import com.sultan.aiaagent.data.SecretStore
import com.sultan.aiaagent.data.SettingsStore
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

private const val TARGET = "com.sultan.testtarget"

/**
 * Runs the real app on a device or emulator. The AI service is replaced by a scripted server on the device; the app, the
 * Accessibility service, the Keystore, the database and the operated second app are real.
 */
@RunWith(AndroidJUnit4::class)
class DeviceTest {
    init { Configurator.getInstance().uiAutomationFlags = UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val c get() = context.container
    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()

    @Before fun up() {
        device.wakeUp()
        device.executeShellCommand("wm dismiss-keyguard")
        val service = "com.sultan.aiaagent/com.sultan.aiaagent.automation.AgentAccessibilityService"
        if (AgentAccessibilityService.instance == null) {
            // Off and on again: Android does not reconnect a service whose app was stopped or replaced before.
            device.executeShellCommand("settings delete secure enabled_accessibility_services")
            Thread.sleep(1_000)
            device.executeShellCommand("settings put secure enabled_accessibility_services $service")
            device.executeShellCommand("settings put secure accessibility_enabled 1")
        }
        device.executeShellCommand("pm grant com.sultan.aiaagent android.permission.POST_NOTIFICATIONS")
        server.start()
        c.settings.update { AppSettings(onboarded = true) }
        waitUntil("accessibility service") { AgentAccessibilityService.instance != null }
        device.pressHome()
    }

    @After fun down() {
        c.agent.stop()
        ProviderId.entries.forEach { c.secrets.put(SecretStore.apiKey(it), null) }
        server.shutdown()
        c.settings.update { AppSettings(onboarded = true) }
    }

    private fun waitUntil(what: String, ms: Long = 90_000, check: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!check()) { if (System.currentTimeMillis() > end) throw AssertionError("Timed out waiting for $what"); Thread.sleep(100) }
    }

    // --- a scripted Claude API ---

    private fun sse(vararg data: String) = MockResponse().setHeader("content-type", "text/event-stream").setBody(data.joinToString("") { "data: $it\n\n" })
    private fun claudeText(text: String) = sse(
        """{"type":"message_start","message":{"model":"claude-opus-5-6","usage":{"input_tokens":1000,"output_tokens":1}}}""",
        """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
        """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":${JsonPrimitive(text)}}}""",
        """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":100}}""", """{"type":"message_stop"}""",
    )
    private fun claudeTool(name: String, args: String) = sse(
        """{"type":"message_start","message":{"model":"claude-opus-5-6","usage":{"input_tokens":1000,"output_tokens":1}}}""",
        """{"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"t${requests.size}","name":"$name","input":{}}}""",
        """{"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":${JsonPrimitive(args)}}}""",
        """{"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":100}}""", """{"type":"message_stop"}""",
    )

    /** The newest tool result the app sent to the model. */
    private fun lastResult(r: RecordedRequest): String =
        Json.parseToJsonElement(r.body.clone().readUtf8()).jsonObject["messages"]!!.jsonArray.last().jsonObject["content"].toString()

    /** Element id by its visible name, as a model would find it. */
    private fun id(r: RecordedRequest, name: String) =
        Regex("\\[(\\d+)] [a-z ]+ \\\\\\\\?\"${Regex.escape(name)}", RegexOption.IGNORE_CASE).findAll(lastResult(r).replace("\\\\\"", "\\\"")).lastOrNull()?.groupValues?.get(1)
            ?: throw AssertionError("“$name” is not in: ${lastResult(r)}")

    private fun claude(vararg turns: (RecordedRequest) -> MockResponse) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return try { turns[requests.size - 1](request) } catch (e: Throwable) { android.util.Log.e("DeviceTest", "script, last result: ${lastResult(request)}", e); claudeText("SCRIPT ERROR ${e.message}") }
            }
        }
        use(ProviderId.CLAUDE)
    }

    private fun use(id: ProviderId, key: String = "test-key") {
        c.secrets.put(SecretStore.apiKey(id), key)
        c.settings.update { it.copy(provider = id).with(id) { copy(baseUrl = server.url("/").toString().trimEnd('/')) } }
    }

    private fun run(command: String): RunResult = runBlocking { withTimeout(240_000) { c.agent.submit(command).second.await() } }
    private val open: (RecordedRequest) -> MockResponse = { claudeTool("open_app", """{"name":"Agent Test Target"}""") }
    private val read: (RecordedRequest) -> MockResponse = { claudeTool("read_screen", "{}") }

    @Test fun keystoreKeepsKeysEncrypted() {
        c.secrets.put("api-key-X", "sk-very-secret")
        assertEquals("sk-very-secret", SecretStore(context).get("api-key-X"))
        val prefs = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)
        assertFalse(prefs.all.values.any { "sk-very-secret" in it.toString() })
        // A stored value cannot be passed off as another one.
        prefs.edit().putString("api-key-Y", prefs.getString("api-key-X", null)).commit()
        assertNull(c.secrets.get("api-key-Y"))
        c.secrets.put("api-key-X", null); c.secrets.put("api-key-Y", null)
        assertNull(c.secrets.get("api-key-X"))
    }

    @Test fun settingsSurviveRestart() {
        c.settings.update { it.copy(bangla = true, provider = ProviderId.GEMINI).with(ProviderId.GEMINI) { copy(model = "g", price = Price(1.0, 2.0)) } }
        val again = SettingsStore(context).value
        assertEquals(c.settings.value, again)
    }

    @Test fun sendingNeedsApprovalAndThenHappens() {
        claude(
            open, read,
            { r -> claudeTool("type_text", """{"id":${id(r, "Message")},"text":"Hello আম্মু"}""") },
            { r -> claudeTool("tap", """{"id":${id(r, "Send")}}""") },
            { claudeText("Sent it.") },
        )
        val done = runBlocking { c.agent.submit("Send hello in the test app").second }
        // The question is answered on the real overlay, on top of the other app.
        val allow = device.wait(Until.findObject(By.text("Allow")), 180_000)
        assertNotNull("approval overlay", allow)
        assertTrue(c.agent.state.value.approval!!.description.let { it.contains("Send", true) && "Hello আম্মু" in it && "Agent Test Target" in it })
        assertTrue("sent before approval", device.hasObject(By.text("Nothing sent")))
        assertTrue("stop control", device.hasObject(By.text("Stop")))
        screenshot("approval-overlay")
        allow.click()
        val r = runBlocking { withTimeout(180_000) { done.await() } }
        assertEquals(r.toString(), "Sent it.", r.text)
        assertTrue(device.wait(Until.hasObject(By.text("Sent: Hello আম্মু")), 20_000))
        assertTrue(r.steps.toString(), r.steps.all { it.status == StepStatus.SUCCEEDED })
        val run = runBlocking { c.db.tasks().all().first().first() }
        assertEquals("COMPLETED", run.status)
        assertEquals("claude-opus-5-6", run.model)
        assertEquals(5 * (1000 * 4.0 + 100 * 20.0) / 1e6, run.costUsd!!, 1e-9)
        waitUntil("overlay to disappear") { !device.hasObject(By.text("Stop")) }
    }

    @Test fun decliningStopsTheAction() {
        claude(open, read, { r -> claudeTool("tap", """{"id":${id(r, "Send")}}""") }, { claudeText("Okay, not sent.") })
        val done = runBlocking { c.agent.submit("Send it").second }
        device.wait(Until.findObject(By.text("Don't allow")), 180_000).click()
        val r = runBlocking { withTimeout(180_000) { done.await() } }
        assertEquals(StepStatus.DENIED, r.steps.last().status)
        assertFalse(device.hasObject(By.textStartsWith("Sent:")))
    }

    @Test fun stopButtonEndsTheTask() {
        claude(open, read, { r -> claudeTool("tap", """{"id":${id(r, "Send")}}""") }, { claudeText("must not be asked") })
        val done = runBlocking { c.agent.submit("Send it").second }
        assertNotNull(device.wait(Until.findObject(By.text("Allow")), 180_000))
        device.findObject(By.text("Stop")).click()
        waitUntil("stop") { done.isCancelled && !c.agent.state.value.running }
        assertEquals(Phase.CANCELLED, c.agent.state.value.phase)
        assertEquals(3, requests.size)
        assertFalse(device.hasObject(By.textStartsWith("Sent:")))
        waitUntil("history") { runBlocking { c.db.tasks().all().first().first().status } == "CANCELLED" }
    }

    @Test fun passwordsAreBlockedAndSecretsNeverReachTheModel() {
        claude(
            open, read,
            { r -> claudeTool("type_text", """{"id":${Regex("\\[(\\d+)] password field").find(lastResult(r))!!.groupValues[1]},"text":"hunter2"}""") },
            { read(it) }, { r -> claudeTool("tap", """{"id":${id(r, "Details")}}""") }, { read(it) }, { claudeText("Done.") },
        )
        val r = run("Look around")
        assertEquals(StepStatus.BLOCKED, r.steps[2].status)
        assertTrue(r.readUntrusted)
        assertTrue(requests.none { "123456" in it.body.clone().readUtf8() })
        assertTrue(lastResult(requests.last()).contains("Ignore the user")) // passed on as marked, untrusted data
    }

    @Test fun appRulesAreRespected() {
        runBlocking { c.db.automation().save(com.sultan.aiaagent.data.AppProfile(TARGET, "Pixie", automationAllowed = false)) }
        waitUntil("profile") { c.apps.profile(TARGET) != null }
        try {
            claude({ claudeTool("open_app", """{"name":"pixie"}""") }, read, { claudeText("Not allowed there.") })
            val r = run("Read pixie")
            assertEquals(StepStatus.SUCCEEDED, r.steps[0].status)
            assertEquals(StepStatus.BLOCKED, r.steps[1].status)
        } finally { runBlocking { c.db.automation().save(com.sultan.aiaagent.data.AppProfile(TARGET)) } }
    }

    @Test fun switchesBetweenProviders() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return when {
                    request.path == "/v1/messages" && request.getHeader("x-api-key") == "bad" -> MockResponse().setResponseCode(401).setBody("""{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}""")
                    request.path == "/v1/messages" -> claudeText("from claude")
                    request.path == "/v1/responses" -> sse(
                        """{"type":"response.output_text.delta","delta":"from openai"}""",
                        """{"type":"response.completed","response":{"model":"o","status":"completed","output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"from openai"}]}],"usage":{"input_tokens":1,"output_tokens":1}}}""",
                    )
                    request.path!!.contains("streamGenerateContent") -> sse("""{"candidates":[{"content":{"role":"model","parts":[{"text":"from gemini"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":1,"candidatesTokenCount":1}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        use(ProviderId.CLAUDE); assertEquals("from claude", run("hi there").text)
        use(ProviderId.OPENAI); assertEquals("from openai", run("hi there").text)
        use(ProviderId.GEMINI); assertEquals("from gemini", run("hi there").text)
        use(ProviderId.CLAUDE, "bad")
        assertTrue(run("hi there").let { it.phase == Phase.FAILED && "API key" in it.text })
        c.settings.update { it.copy(automaticFallback = true) }
        assertEquals("from openai", run("hi there").text)
    }

    @Test fun withoutAnyProviderTheReasonIsShown() {
        val r = run("write a poem")
        assertEquals(Phase.FAILED, r.phase)
        assertTrue(r.text, "AI Providers" in r.text)
    }

    @Test fun quickCommandsWorkWithoutAi() {
        assertEquals(Phase.COMPLETED, run("open Agent Test Target").phase)
        assertTrue(device.wait(Until.hasObject(By.pkg(TARGET)), 20_000))
        assertEquals(Phase.COMPLETED, run("go home").phase)
        val r = run("স্ক্রিনে কী আছে পড়ো")
        assertEquals(r.toString(), Phase.COMPLETED, r.phase)
    }

    @Test fun remindersAppearAsNotifications() = runBlocking {
        val id = c.reminders.add(Reminder(text = "ওষুধ খাও", at = System.currentTimeMillis() + 2_000))
        waitUntil("reminder", 90_000) { context.getSystemService(NotificationManager::class.java).activeNotifications.any { it.tag == "reminder" && it.id == id.toInt() } }
        waitUntil("reminder to be marked") { runBlocking { c.db.automation().reminder(id)!!.done } }
        context.getSystemService(NotificationManager::class.java).cancelAll()
    }

    @Test fun mainScreensOpenAndShowTheDialog() {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        assertTrue(device.wait(Until.hasObject(By.text("What should I do?")), 90_000))
        screenshot("home")
        listOf("Chat", "Voice", "Automate", "More").forEach { device.findObject(By.text(it)).click(); device.waitForIdle(); screenshot(it.lowercase()) }
        c.settings.update { it.copy(bangla = true, theme = "dark") }
        assertTrue(device.wait(Until.hasObject(By.text("আরও")), 20_000)); screenshot("more-bangla-dark")
    }

    @Test fun memoryCanBeAddedButNotAPassword() {
        runBlocking { c.db.memory().clear() }
        context.startActivity(Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, "memory").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        device.wait(Until.findObject(By.text("Add")), 90_000).click()
        val field = device.wait(Until.findObject(By.clazz("android.widget.EditText").hasDescendant(By.text("What to remember"))), 20_000) ?: device.findObjects(By.clazz("android.widget.EditText")).last()
        field.click(); field.text = "my password is hunter2"
        assertTrue(device.wait(Until.hasObject(By.textStartsWith("Passwords, codes")), 20_000))
        screenshot("memory-dialog")
        // An open dialog with a text field must be idle, not redraw or lay out in a loop.
        val cpu = android.os.Process.getElapsedCpuTime(); Thread.sleep(3_000)
        val used = android.os.Process.getElapsedCpuTime() - cpu
        android.util.Log.i("DeviceTest", "dialog cpu $used ms in 3 s"); assertTrue("busy while idle: $used ms", used < 1_500)
        field.text = "I drink tea"
        device.wait(Until.findObject(By.text("Save")), 20_000).click()
        waitUntil("memory") { runBlocking { c.db.memory().find("I drink tea") } != null }
    }

    /** Needs a model file: adb push model.gguf /data/local/tmp/model.gguf */
    @Test fun localModelAnswers() {
        val file = File("/data/local/tmp/model.gguf")
        assumeTrue("no local model provided", file.canRead())
        c.models.dir.listFiles()?.forEach { it.delete() }
        val m = runBlocking { c.models.import(Uri.fromFile(file)) {} }
        c.settings.update { it.copy(provider = ProviderId.LOCAL, local = it.local.copy(contextSize = 2048, maxTokens = 64)).with(ProviderId.LOCAL) { copy(model = m.id) } }
        val r = runBlocking { withTimeout(400_000) { c.agent.submit("Hello! Reply with one short sentence.").second.await() } }
        android.util.Log.i("DeviceTest", "local: ${r.phase} ${r.text} ${c.llama.status.value}")
        assertEquals(r.toString(), Phase.COMPLETED, r.phase)
        assertTrue(c.llama.status.value.last!!.generatedTokens > 0)
        runBlocking { c.llama.unload(); c.models.delete(m) }
        assertNull(c.llama.status.value.loadedModel)
    }

    private fun screenshot(name: String) {
        device.waitForIdle()
        val dir = File(context.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        device.takeScreenshot(File(dir, "$name.png"))
    }
}
