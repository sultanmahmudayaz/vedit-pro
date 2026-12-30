package com.sultan.aiaagent.core

import com.sultan.aiaagent.core.agent.toolSpec
import com.sultan.aiaagent.core.llm.*
import com.sultan.aiaagent.core.local.*
import com.sultan.aiaagent.core.offline.OfflineCommand
import com.sultan.aiaagent.core.offline.OfflineCommands
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OfflineAndLocalTest {
    private val now = LocalDateTime.of(2026, 12, 30, 14, 0) // Wednesday
    private fun p(s: String) = OfflineCommands.parse(s, now)

    @Test fun `opens apps in three languages`() {
        mapOf("WhatsApp খোলো।" to "whatsapp", "open YouTube" to "youtube", "Chrome kholo" to "chrome", "Google Maps open koro" to "google maps",
            "ক্যামেরা চালু করো" to "ক্যামেরা", "launch the Camera app" to "camera").forEach { (k, v) -> assertEquals(k, OfflineCommand.OpenApp(v), p(k)) }
        assertEquals(OfflineCommand.OpenUrl("https://example.com/a"), p("open example.com/a"))
    }

    @Test fun `leaves anything complex to the AI`() {
        listOf("Open WhatsApp, find my latest conversation and prepare an update", "WhatsApp খুলে রহিমকে মেসেজ দাও", "open whatsapp and send hi",
            "আমার আজকের ইমেইলগুলো সংক্ষেপে বলো।", "remind me about the meeting", "what is an open app").forEach { assertNull(it, p(it)) }
    }

    @Test fun `reminders`() {
        fun at(s: String) = (p(s) as? OfflineCommand.Reminder)?.at
        val tomorrow8 = LocalDateTime.of(2026, 12, 31, 8, 0)
        assertEquals(tomorrow8, at("আগামীকাল সকাল ৮টায় আমাকে মনে করিয়ে দিও।"))
        assertEquals(tomorrow8, at("remind me tomorrow at 8 am to call Rahim"))
        assertEquals(tomorrow8, at("kal sokal 8 tay amake mone koriye dio"))
        assertEquals(now.plusMinutes(10), at("remind me in 10 minutes to check the oven"))
        assertEquals(now.plusMinutes(10), at("১০ মিনিট পর মনে করিয়ে দিও"))
        assertEquals(LocalDateTime.of(2026, 12, 30, 21, 30), at("আজ রাত ৯:৩০ মনে করিয়ে দিও ওষুধ খেতে"))
        assertEquals(LocalDateTime.of(2026, 12, 30, 17, 0), at("remind me at 5 to pray"))
        assertEquals(LocalDateTime.of(2027, 1, 1, 15, 0), at("remind me on friday at 3pm to leave"))
        assertEquals(tomorrow8, at("আগামীকাল সকাল ৮টায় মনে করিয়ে দিও".replace("\u09af\u09bc", "\u09df")))
        assertNull(at("remind me to buy 3 eggs"))
        assertNull(at("remind me today at 9 am to run"))
        assertEquals("call rahim", (p("remind me tomorrow at 8 am to call Rahim") as OfflineCommand.Reminder).text)
        assertEquals("ওষুধ খেতে", (p("আজ রাত ৯:৩০ মনে করিয়ে দিও ওষুধ খেতে") as OfflineCommand.Reminder).text)
    }

    @Test fun `device commands`() {
        assertEquals(OfflineCommand.Flashlight(true), p("torch on")); assertEquals(OfflineCommand.Flashlight(false), p("টর্চ বন্ধ করো"))
        assertEquals(OfflineCommand.Navigate("home"), p("Go home"))
    }

    private fun gguf(vararg kv: Pair<String, Any>): File {
        val o = ByteArrayOutputStream()
        fun le(n: Int, f: ByteBuffer.() -> Unit) = o.write(ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN).apply(f).array())
        fun str(s: String) { le(8) { putLong(s.toByteArray().size.toLong()) }; o.write(s.toByteArray()) }
        o.write("GGUF".toByteArray()); le(4) { putInt(3) }; le(8) { putLong(0) }; le(8) { putLong(kv.size.toLong()) }
        kv.forEach { (k, v) ->
            str(k)
            when (v) {
                is String -> { le(4) { putInt(8) }; str(v) }
                is Int -> { le(4) { putInt(4) }; le(4) { putInt(v) } }
                is List<*> -> { le(4) { putInt(9) }; le(4) { putInt(8) }; le(8) { putLong(v.size.toLong()) }; v.forEach { str(it as String) } }
            }
        }
        return File.createTempFile("model", ".gguf").apply { deleteOnExit(); writeBytes(o.toByteArray()) }
    }

    @Test fun `reads gguf metadata and rejects other files`() {
        val f = gguf("general.architecture" to "qwen2", "tokenizer.ggml.tokens" to listOf("a", "bb"), "general.name" to "Q", "general.file_type" to 15,
            "qwen2.context_length" to 32768, "qwen2.block_count" to 28, "qwen2.embedding_length" to 1536, "qwen2.attention.head_count" to 12, "qwen2.attention.head_count_kv" to 2)
        val i = GgufParser.parse(f)
        assertEquals("Q4_K_M", i.quantization); assertEquals(32768L, i.contextLength); assertEquals("Q", i.name)
        val kv = MemoryAdvisor.estimate(i, 4096) - f.length() - 300L * 1024 * 1024
        assertEquals(28L * 4096 * 128 * 2 * 4, kv)
        val bad = File.createTempFile("model", ".gguf").apply { deleteOnExit(); writeBytes(ByteArray(100) { 7 }) }
        assertThrows(InvalidModelException::class.java) { GgufParser.parse(bad) }
        val cut = File.createTempFile("model", ".gguf").apply { deleteOnExit(); writeBytes(f.readBytes().copyOf(60)) }
        assertThrows(InvalidModelException::class.java) { GgufParser.parse(cut) }
    }

    @Test fun `memory advice`() {
        val gb = 1024L * 1024 * 1024
        assertEquals(Fit.GOOD, MemoryAdvisor.fit(gb * 3 / 2, 8 * gb, 4 * gb)); assertEquals(Fit.TOO_LARGE, MemoryAdvisor.fit(5 * gb, 8 * gb, 6 * gb))
        assertEquals(Fit.TOO_LARGE, MemoryAdvisor.fit(3 * gb, 8 * gb, 2 * gb))
    }

    private class FakeEngine(val reply: String) : LocalEngine {
        var turns: List<LocalTurn> = emptyList()
        override suspend fun installedModels() = emptyList<ModelInfo>()
        override suspend fun generate(model: String, turns: List<LocalTurn>, maxTokens: Int, onToken: (String) -> Unit): LocalResult {
            this.turns = turns; reply.chunked(3).forEach(onToken); return LocalResult(reply, 5, 6, false)
        }
    }

    private fun local(reply: String): Pair<LlmResponse, String> = runBlocking {
        val out = StringBuilder()
        LocalProvider(FakeEngine(reply)).chat(LlmRequest("m", "s", listOf(ChatMessage.user("x")), listOf(toolSpec("open_app", "Open") { string("name", "n") })), out::append) to out.toString()
    }

    @Test fun `local model tool calls`() {
        val (r, shown) = local("<think>hmm {</think>```json\n{\"tool\":\"open_app\",\"args\":{\"name\":\"a } b\"}}\n```")
        assertEquals("a } b", r.message.toolCalls.single().args["name"].toString().trim('"')); assertEquals("", shown)
        val (t, text) = local("<think>x</think>Hello there")
        assertEquals("Hello there", t.message.text); assertEquals("Hello there", text)
        assertEquals("{\"tool\":\"rm\"}", local("{\"tool\":\"rm\"}").second)
    }

    @Test fun `answers wrapped in json are unwrapped`() {
        assertEquals("ঢাকা", LocalProvider.unwrap("""{"answer":"ঢাকা"}"""))
        for (t in listOf("plain", """{"a":"x","b":"y"}""", "{broken}")) assertEquals(t, LocalProvider.unwrap(t))
    }
}
