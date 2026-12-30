package com.sultan.aiaagent.core

import com.sultan.aiaagent.core.agent.toolSpec
import com.sultan.aiaagent.core.llm.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class ProviderTest {
    private val server = MockWebServer()
    private val client = defaultHttpClient()
    private val tool = toolSpec("open_app", "Open an app") { string("name", "App name") }

    @Before fun up() = server.start()
    @After fun down() = server.shutdown()

    private fun endpoint(proxy: Boolean = false) = Endpoint(server.url("/").toString(), "test-key", proxy)
    private fun sse(vararg data: String) = server.enqueue(MockResponse().setHeader("content-type", "text/event-stream")
        .setBody(data.joinToString("") { "event: x\ndata: $it\n\n" }))
    private fun sentBody() = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
    private fun request(vararg m: ChatMessage) = LlmRequest("m", "sys", m.toList(), listOf(tool))

    private val claudeToolTurn = arrayOf(
        """{"type":"message_start","message":{"model":"claude-x","usage":{"input_tokens":10,"cache_read_input_tokens":5,"output_tokens":1}}}""",
        """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":"","signature":""}}""",
        """{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"SIG"}}""",
        """{"type":"content_block_stop","index":0}""",
        """{"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}""",
        """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"খুলছি"}}""",
        """{"type":"content_block_start","index":2,"content_block":{"type":"tool_use","id":"toolu_1","name":"open_app","input":{}}}""",
        """{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"{\"name\":"}}""",
        """{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"\"WhatsApp\"}"}}""",
        """{"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":20}}""",
        """{"type":"message_stop"}""",
    )

    @Test fun `claude streams text, tool call and usage, and replays thinking verbatim`() = runBlocking {
        sse(*claudeToolTurn)
        val p = ClaudeProvider(endpoint(), client)
        val text = StringBuilder()
        val r = p.chat(request(ChatMessage.user("WhatsApp খোলো")), text::append)
        assertEquals("খুলছি", text.toString())
        assertEquals(StopReason.TOOL_USE, r.stop)
        assertEquals("WhatsApp", r.message.toolCalls.single().args["name"]!!.jsonPrimitive.content)
        assertEquals(Usage(15, 20, 5), r.usage)
        val first = server.takeRequest()
        assertEquals("/v1/messages", first.path)
        assertEquals("test-key", first.getHeader("x-api-key"))
        assertEquals("2026-10-21", first.getHeader("anthropic-version"))

        sse(*claudeToolTurn)
        p.chat(request(ChatMessage.user("a"), r.message, ChatMessage.tools(listOf(ToolResult("toolu_1", "open_app", "ok")))), {})
        val msgs = sentBody()["messages"]!!.jsonArray
        val replay = msgs[1].jsonObject["content"]!!.jsonArray
        assertEquals("SIG", replay[0].jsonObject["signature"]!!.jsonPrimitive.content)
        assertEquals("WhatsApp", replay[2].jsonObject["input"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals("tool_result", msgs[2].jsonObject["content"]!!.jsonArray[0].jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test fun `claude does not run malformed or truncated tool calls`() = runBlocking {
        sse(*claudeToolTurn.copyOf().also { it[8] = """{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"\"What"}}""" })
        val bad = ClaudeProvider(endpoint(), client).chat(request(ChatMessage.user("x")), {})
        assertNotNull(bad.message.toolCalls.single().argsError)
        sse(*claudeToolTurn.copyOf().also { it[9] = """{"type":"message_delta","delta":{"stop_reason":"max_tokens"}}""" })
        val cut = ClaudeProvider(endpoint(), client).chat(request(ChatMessage.user("x")), {})
        assertEquals(StopReason.MAX_TOKENS, cut.stop)
        assertTrue(cut.message.toolCalls.isEmpty())
    }

    @Test fun `claude drops tool calls made before a model fallback`() = runBlocking {
        sse(
            """{"type":"message_start","message":{"model":"b"}}""",
            """{"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"t1","name":"open_app","input":{}}}""",
            """{"type":"content_block_start","index":1,"content_block":{"type":"fallback","from":{"model":"a"},"to":{"model":"b"}}}""",
            """{"type":"content_block_start","index":2,"content_block":{"type":"text","text":"Hi"}}""",
            """{"type":"message_delta","delta":{"stop_reason":"end_turn"}}""", """{"type":"message_stop"}""",
        )
        val r = ClaudeProvider(endpoint(), client).chat(LlmRequest("claude-opus-5-6", "", listOf(ChatMessage.user("x"))), {})
        assertEquals(listOf("fallback", "text"), r.message.raw!!.jsonArray.map { it.jsonObject["type"]!!.jsonPrimitive.content })
        assertEquals("server-side-fallback-2026-07-01", server.takeRequest().getHeader("anthropic-beta"))
    }

    @Test fun `openai parses function calls and replays only encrypted reasoning`() = runBlocking {
        sse(
            """{"type":"response.output_text.delta","delta":"Hello"}""",
            """{"type":"response.completed","response":{"model":"gpt-x","status":"completed","output":[{"type":"reasoning","id":"rs1"},{"type":"reasoning","id":"rs2","encrypted_content":"E"},{"type":"message","role":"assistant","content":[{"type":"output_text","text":"Hello"}]},{"type":"function_call","call_id":"c1","name":"open_app","arguments":"{\"name\":\"Chrome\"}"}],"usage":{"input_tokens":7,"output_tokens":3,"input_tokens_details":{"cached_tokens":2}}}}""",
        )
        val p = OpenAiProvider(endpoint(), client)
        val r = p.chat(request(ChatMessage.user("x")), {})
        assertEquals("c1", r.message.toolCalls.single().id)
        assertEquals(Usage(7, 3, 2), r.usage)
        assertEquals("Hello", r.message.text)
        val body = sentBody()
        assertEquals("false", body["store"]!!.jsonPrimitive.content)
        sse("""{"type":"response.completed","response":{"status":"completed","output":[]}}""")
        p.chat(request(ChatMessage.user("x"), r.message, ChatMessage.tools(listOf(ToolResult("c1", "open_app", "no", true)))), {})
        val input = sentBody()["input"]!!.jsonArray
        assertEquals(1, input.count { it.jsonObject["type"]?.jsonPrimitive?.content == "reasoning" })
        assertEquals("ERROR: no", input.last().jsonObject["output"]!!.jsonPrimitive.content)
    }

    @Test fun `openai retries without encrypted reasoning when the model rejects it`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Encrypted content is not supported with this model."}}"""))
        sse("""{"type":"response.completed","response":{"status":"completed","output":[]}}""")
        assertEquals(StopReason.COMPLETE, OpenAiProvider(endpoint(), client).chat(request(ChatMessage.user("x")), {}).stop)
        assertNotNull(sentBody()["include"])
        assertNull(sentBody()["include"])
    }

    @Test fun `gemini hides thoughts, keeps signatures and links results`() = runBlocking {
        sse(
            """{"candidates":[{"content":{"role":"model","parts":[{"text":"secret","thought":true}]}}]}""",
            """{"candidates":[{"content":{"role":"model","parts":[{"text":"ok "},{"functionCall":{"name":"open_app","args":{"name":"Maps"}},"thoughtSignature":"TS"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":9,"candidatesTokenCount":4,"thoughtsTokenCount":6}}""",
        )
        val p = GeminiProvider(endpoint(), client)
        val text = StringBuilder()
        val r = p.chat(request(ChatMessage.user("x")), text::append)
        assertEquals("ok ", text.toString())
        assertEquals(StopReason.TOOL_USE, r.stop)
        assertEquals(10, r.usage.outputTokens)
        val sent = server.takeRequest()
        assertEquals("test-key", sent.getHeader("x-goog-api-key"))
        assertFalse(sent.path!!.contains("test-key"))
        assertFalse(sent.body.readUtf8().contains("additionalProperties"))
        sse("""{"candidates":[{"content":{"parts":[{"text":"done"}]},"finishReason":"STOP"}]}""")
        p.chat(request(ChatMessage.user("x"), r.message, ChatMessage.tools(listOf(ToolResult(r.message.toolCalls[0].id, "open_app", "ok")))), {})
        val c = sentBody()["contents"]!!.jsonArray
        assertTrue(c[1].toString().contains("TS"))
        assertNull(c[2].jsonObject["parts"]!!.jsonArray[0].jsonObject["functionResponse"]!!.jsonObject["id"])
    }

    @Test fun `history from one provider is accepted by the others`() = runBlocking {
        sse(*claudeToolTurn)
        val turn = ClaudeProvider(endpoint(), client).chat(request(ChatMessage.user("x")), {}).message
        server.takeRequest()
        val history = arrayOf(ChatMessage.user("x"), turn, ChatMessage.tools(listOf(ToolResult("toolu_1", "open_app", "ok"))))
        sse("""{"type":"response.completed","response":{"status":"completed","output":[]}}""")
        OpenAiProvider(endpoint(), client).chat(request(*history), {})
        assertFalse(sentBody().toString().contains("SIG"))
        sse("""{"candidates":[{"content":{"parts":[{"text":"d"}]},"finishReason":"STOP"}]}""")
        GeminiProvider(endpoint(), client).chat(request(*history), {})
        assertFalse(sentBody().toString().contains("SIG"))
    }

    private fun kindOf(block: suspend () -> Unit): ErrorKind = runBlocking {
        try { block(); throw AssertionError("expected failure") } catch (e: LlmException) { e.kind }
    }

    @Test fun `errors are classified`() {
        val p = ClaudeProvider(endpoint(), client)
        val g = GeminiProvider(endpoint(), client)
        fun reply(code: Int, body: String = "{}") = server.enqueue(MockResponse().setResponseCode(code).setBody(body))
        reply(401); assertEquals(ErrorKind.AUTH, kindOf { p.listModels() })
        reply(400, """{"error":{"message":"API key not valid"}}"""); assertEquals(ErrorKind.AUTH, kindOf { g.listModels() })
        reply(429); assertEquals(ErrorKind.RATE_LIMIT, kindOf { p.listModels() })
        reply(529); assertEquals(ErrorKind.SERVER, kindOf { p.listModels() })
        assertEquals(ErrorKind.NETWORK, kindOf { ClaudeProvider(Endpoint("http://localhost:1", "k"), client).listModels() })
        sse(claudeToolTurn[0]); assertEquals(ErrorKind.NETWORK, kindOf { p.chat(request(ChatMessage.user("x")), {}) })
    }

    @Test fun `credentials only travel over https and in proxy mode as bearer token`() {
        assertThrows(LlmException::class.java) { Endpoint("http://example.com", "k") }
        assertThrows(LlmException::class.java) { Endpoint("https://example.com", "bad key") }
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"claude-a","display_name":"A"}]}"""))
        val m = runBlocking { ClaudeProvider(endpoint(true), client).listModels() }
        assertEquals(ModelInfo("claude-a", "A"), m.single())
        val r = server.takeRequest()
        assertEquals("Bearer test-key", r.getHeader("Authorization"))
        assertNull(r.getHeader("x-api-key"))
    }

    @Test fun `cancelling aborts the request quickly`() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val job = async { ClaudeProvider(endpoint(), client).chat(request(ChatMessage.user("x")), {}) }
        delay(500)
        val start = System.nanoTime()
        job.cancel()
        try { job.await(); fail() } catch (_: CancellationException) { }
        assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start) < 5)
    }
}
