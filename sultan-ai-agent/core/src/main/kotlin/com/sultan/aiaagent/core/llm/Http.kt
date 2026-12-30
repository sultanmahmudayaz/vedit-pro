package com.sultan.aiaagent.core.llm

import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

val LenientJson = Json { ignoreUnknownKeys = true }

internal fun JsonElement?.obj(): JsonObject? = this as? JsonObject
internal fun JsonElement?.arr(): JsonArray? = this as? JsonArray
internal fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
internal fun JsonElement?.long(): Long? = (this as? JsonPrimitive)?.longOrNull

/** How requests are authenticated: directly with the user's own key, or through their backend proxy. */
data class Endpoint(val baseUrl: String, val secret: String, val viaProxy: Boolean = false) {
    init {
        val url = baseUrl.toHttpUrlOrNull()
            ?: throw LlmException(ErrorKind.NOT_CONFIGURED, "Invalid server address: $baseUrl")
        // Credentials must never travel in clear text; loopback is allowed for on-device servers and tests.
        if (!url.isHttps && url.host !in setOf("localhost", "127.0.0.1", "::1")) {
            throw LlmException(ErrorKind.NOT_CONFIGURED, "The server address must use HTTPS")
        }
        if (secret.isBlank()) throw LlmException(ErrorKind.NOT_CONFIGURED, "No API key is configured")
        if (secret.any { it.code !in 0x21..0x7e }) {
            throw LlmException(ErrorKind.NOT_CONFIGURED, "The API key contains spaces or invalid characters")
        }
    }

    fun url(path: String) = baseUrl.trimEnd('/') + path
}

fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(20, TimeUnit.SECONDS)
    .writeTimeout(60, TimeUnit.SECONDS)
    // Reasoning models can be silent for a while between events.
    .readTimeout(180, TimeUnit.SECONDS)
    // Never forward credentials to another host through a redirect.
    .followRedirects(false)
    .followSslRedirects(false)
    .build()

internal class HttpJson(private val client: OkHttpClient) {
    suspend fun get(url: String, headers: Headers): JsonObject =
        execute(Request.Builder().url(url).headers(headers).build()) { parse(it.body!!.string()) }

    /** POSTs [body] and feeds every SSE `data:` payload to [onEvent]. */
    suspend fun stream(url: String, headers: Headers, body: JsonObject, onEvent: (JsonObject) -> Unit) {
        val request = Request.Builder().url(url).headers(headers)
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        execute(request) { response ->
            val source = response.body!!.source()
            val data = StringBuilder()
            fun flush() {
                if (data.isEmpty()) return
                val payload = data.toString()
                data.clear()
                if (payload.trim() != "[DONE]") onEvent(parse(payload))
            }
            while (true) {
                val line = source.readUtf8Line() ?: break
                when {
                    line.isEmpty() -> flush()
                    line.startsWith("data:") -> {
                        if (data.isNotEmpty()) data.append('\n')
                        data.append(line.substring(5).removePrefix(" "))
                    }
                }
            }
            flush()
        }
    }

    private fun parse(text: String): JsonObject = try {
        LenientJson.parseToJsonElement(text).obj() ?: throw LlmException(ErrorKind.PROTOCOL, "Unexpected server response")
    } catch (e: SerializationException) {
        throw LlmException(ErrorKind.PROTOCOL, "The server sent an unreadable response", cause = e)
    }

    private suspend fun <T> execute(request: Request, block: (Response) -> T): T = withContext(Dispatchers.IO) {
        val call = client.newCall(request)
        // The call blocks its thread, so cancellation has to reach the socket from another coroutine.
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { call.cancel() } }
        try {
            call.execute().use { if (it.isSuccessful) block(it) else throw errorFor(it) }
        } catch (e: IOException) {
            // A cancelled call surfaces as an IOException; report it as cancellation, not as a network failure.
            currentCoroutineContext().ensureActive()
            throw when (e) {
                is InterruptedIOException -> LlmException(ErrorKind.TIMEOUT, "The AI server took too long to respond", cause = e)
                else -> LlmException(ErrorKind.NETWORK, "Could not reach the AI server. Check the internet connection.", cause = e)
            }
        } finally {
            watcher.cancel()
        }
    }

    private fun errorFor(response: Response): LlmException {
        val raw = runCatching { response.peekBody(64 * 1024).string() }.getOrDefault("")
        val message = runCatching {
            val root = LenientJson.parseToJsonElement(raw).let { it.obj() ?: it.arr()?.firstOrNull().obj() }
            root?.get("error").let { it.obj()?.get("message").str() ?: it.str() } ?: root?.get("detail").str()
        }.getOrNull() ?: "HTTP ${response.code}"
        val kind = when (response.code) {
            401, 403 -> ErrorKind.AUTH
            // Gemini reports a wrong key as 400.
            400 -> if (message.contains("API key", ignoreCase = true)) ErrorKind.AUTH else ErrorKind.BAD_REQUEST
            404 -> ErrorKind.NOT_FOUND
            408 -> ErrorKind.TIMEOUT
            429 -> ErrorKind.RATE_LIMIT
            in 500..599 -> ErrorKind.SERVER
            else -> ErrorKind.BAD_REQUEST
        }
        val retryAfter = response.header("retry-after")?.toDoubleOrNull()?.let { (it * 1000).toLong() }
        return LlmException(kind, message.take(500), response.code, retryAfter)
    }
}
