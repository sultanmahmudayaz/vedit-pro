package com.sultan.aiaagent.ai

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import com.sultan.aiaagent.core.llm.ErrorKind
import com.sultan.aiaagent.core.llm.LlmException
import com.sultan.aiaagent.core.llm.ModelInfo
import com.sultan.aiaagent.core.local.Fit
import com.sultan.aiaagent.core.local.GgufInfo
import com.sultan.aiaagent.core.local.GgufParser
import com.sultan.aiaagent.core.local.InvalidModelException
import com.sultan.aiaagent.core.local.LocalEngine
import com.sultan.aiaagent.core.local.LocalResult
import com.sultan.aiaagent.core.local.LocalTurn
import com.sultan.aiaagent.core.local.MemoryAdvisor
import com.sultan.aiaagent.data.SettingsStore
import com.sultan.aiaagent.llama.GenerationStats
import com.sultan.aiaagent.llama.LlamaBridge
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class LocalModel(val file: File, val info: GgufInfo) { val id: String get() = file.name }

/** GGUF files in app-private storage. */
class ModelStore(private val context: Context) {
    val dir: File get() = File(context.getExternalFilesDir(null) ?: context.filesDir, "models").apply { mkdirs() }
    private val state = MutableStateFlow<List<LocalModel>>(emptyList())
    val models: StateFlow<List<LocalModel>> = state.asStateFlow()

    suspend fun refresh() = withContext(Dispatchers.IO) {
        state.value = dir.listFiles { f -> f.name.endsWith(".gguf") }.orEmpty().sortedBy { it.name }
            .mapNotNull { f -> runCatching { LocalModel(f, GgufParser.parse(f)) }.getOrNull() }
    }

    fun freeSpace(): Long = StatFs(dir.path).availableBytes

    /** Copies a user-selected file and keeps it only when it is a readable GGUF model. */
    suspend fun import(uri: Uri, onProgress: (Float) -> Unit): LocalModel = withContext(Dispatchers.IO) {
        var name = "model.gguf"
        var size = -1L
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) { c.getString(0)?.let { name = it }; if (!c.isNull(1)) size = c.getLong(1) }
        }
        if (size > 0 && size + RESERVE > freeSpace()) throw IOException("Not enough free storage")
        val target = File(dir, safeName(name))
        if (target.exists()) throw IOException("A model named ${target.name} already exists")
        val part = File(dir, target.name + ".part")
        try {
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("The file cannot be opened")
            input.use { source ->
                part.outputStream().use { out ->
                    val buffer = ByteArray(1 shl 20)
                    var done = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = source.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        done += n
                        if (size > 0) onProgress(done.toFloat() / size)
                    }
                }
            }
            finish(part, target)
        } finally {
            part.delete()
        }
    }

    suspend fun finish(part: File, target: File): LocalModel {
        val info = GgufParser.parse(part)
        if (!part.renameTo(target)) throw IOException("The model could not be saved")
        refresh()
        return LocalModel(target, info)
    }

    suspend fun delete(model: LocalModel) { withContext(Dispatchers.IO) { model.file.delete() }; refresh() }

    fun memory(): ActivityManager.MemoryInfo =
        ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }

    fun fit(info: GgufInfo, contextSize: Int): Fit = memory().let { MemoryAdvisor.fit(MemoryAdvisor.estimate(info, contextSize), it.totalMem, it.availMem) }

    companion object {
        const val RESERVE = 500L * 1024 * 1024
        fun safeName(raw: String): String {
            val base = raw.substringAfterLast('/').removeSuffix(".gguf").replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.', '_').take(80)
            return base.ifEmpty { "model" } + ".gguf"
        }
    }
}

data class LocalStatus(val loadedModel: String? = null, val loading: Boolean = false, val last: GenerationStats? = null, val processor: String = "")

/** Loads a model on first use, serialises requests and frees the memory again when idle. */
@OptIn(ExperimentalCoroutinesApi::class)
class LlamaEngine(private val context: Context, private val store: ModelStore, private val settings: SettingsStore, private val scope: CoroutineScope) : LocalEngine {
    private val thread = Dispatchers.IO.limitedParallelism(1)
    private val mutex = Mutex()
    private var bridge: LlamaBridge? = null
    private var handle = 0L
    private var loadedKey = ""
    private var idle: Job? = null
    private val state = MutableStateFlow(LocalStatus())
    val status: StateFlow<LocalStatus> = state.asStateFlow()

    override suspend fun installedModels(): List<ModelInfo> {
        store.refresh()
        return store.models.value.map { ModelInfo(it.id, it.info.name ?: it.id) }
    }

    override suspend fun generate(model: String, turns: List<LocalTurn>, maxTokens: Int, onToken: (String) -> Unit): LocalResult = mutex.withLock {
        idle?.cancel()
        try {
            val config = settings.value.local
            withContext(thread) {
                val b = ensureLoaded(model)
                val h = handle
                val job = currentCoroutineContext().job
                var finished = false
                // Generation blocks this thread, so cancellation is delivered to native code from another one.
                val stopper = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { if (!finished) b.abort(h) } }
                try {
                    val text = StringBuilder()
                    val stats = b.generate(h, turns.map { it.role to it.content }, minOf(maxTokens, config.maxTokens), config.temperature, config.topP) {
                        job.ensureActive()
                        val piece = it.decodeToString()
                        text.append(piece)
                        onToken(piece)
                    }
                    state.value = state.value.copy(last = stats)
                    LocalResult(text.toString(), stats.promptTokens, stats.generatedTokens, stats.truncated)
                } catch (e: IllegalStateException) {
                    currentCoroutineContext().ensureActive()
                    throw LlmException(ErrorKind.LOCAL_MODEL, e.message ?: "The local model failed", cause = e)
                } finally {
                    finished = true
                    stopper.cancel()
                }
            }
        } finally {
            idle = scope.launch {
                delay(settings.value.local.unloadAfterMinutes.coerceAtLeast(1) * 60_000L)
                unload()
            }
        }
    }

    private fun ensureLoaded(model: String): LlamaBridge {
        val config = settings.value.local
        val key = "$model/${config.contextSize}/${config.threads}"
        bridge?.let { if (handle != 0L && key == loadedKey) return it }
        val file = File(store.dir, model)
        if (model.isBlank() || !file.exists()) throw LlmException(ErrorKind.NOT_CONFIGURED, "No local model is installed. Add one in AI Models.")
        val info = try { GgufParser.parse(file) } catch (e: InvalidModelException) { throw LlmException(ErrorKind.LOCAL_MODEL, e.message.orEmpty(), cause = e) }
        release()
        if (store.fit(info, config.contextSize) == Fit.TOO_LARGE) {
            throw LlmException(ErrorKind.LOCAL_MODEL, "Not enough free memory for this model. Close other apps, lower the context size, or choose a smaller model.")
        }
        state.value = state.value.copy(loading = true)
        try {
            val b = bridge ?: LlamaBridge.create(context.applicationInfo.nativeLibraryDir).also { bridge = it }
            handle = b.load(file.path, config.contextSize, config.threads)
            loadedKey = key
            state.value = state.value.copy(loadedModel = model, processor = b.systemInfo())
            return b
        } catch (e: IllegalStateException) {
            throw LlmException(ErrorKind.LOCAL_MODEL, e.message.orEmpty(), cause = e)
        } catch (e: UnsatisfiedLinkError) {
            throw LlmException(ErrorKind.LOCAL_MODEL, "Local AI is not supported on this processor", cause = e)
        } finally {
            state.value = state.value.copy(loading = false)
        }
    }

    private fun release() {
        if (handle != 0L) bridge?.free(handle)
        handle = 0L
        loadedKey = ""
        state.value = state.value.copy(loadedModel = null)
    }

    suspend fun unload() = mutex.withLock { withContext(thread) { release() } }

    /** Called under memory pressure; does nothing while a reply is being generated. */
    fun unloadIfIdle() {
        if (mutex.tryLock()) scope.launch(thread) { try { release() } finally { mutex.unlock() } }
    }
}
