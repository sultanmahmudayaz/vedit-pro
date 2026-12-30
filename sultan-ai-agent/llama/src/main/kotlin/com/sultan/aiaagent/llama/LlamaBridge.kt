package com.sultan.aiaagent.llama

/** Receives UTF-8 text; every call holds only complete characters. */
fun interface TokenSink {
    fun onToken(utf8: ByteArray)
}

data class GenerationStats(
    val promptTokens: Int, val generatedTokens: Int, val truncated: Boolean, val reusedTokens: Int,
    val promptMicros: Long, val generationMicros: Long,
) {
    val tokensPerSecond get() = if (generationMicros > 0) generatedTokens * 1_000_000.0 / generationMicros else 0.0
}

/** Thin wrapper over the native library. Not thread-safe, except for [abort]. */
class LlamaBridge private constructor() {
    private external fun nativeInit(backendDir: ByteArray)
    private external fun nativeLoad(path: ByteArray, contextSize: Int, threads: Int): Long
    private external fun nativeGenerate(
        handle: Long, roles: Array<ByteArray>, contents: Array<ByteArray>, maxTokens: Int, temperature: Float, topP: Float, sink: TokenSink,
    ): LongArray
    private external fun nativeAbort(handle: Long)
    private external fun nativeFree(handle: Long)
    private external fun nativeSystemInfo(): String

    fun load(path: String, contextSize: Int, threads: Int): Long = nativeLoad(path.toByteArray(), contextSize, threads)

    fun generate(handle: Long, turns: List<Pair<String, String>>, maxTokens: Int, temperature: Float, topP: Float, sink: TokenSink): GenerationStats {
        val r = nativeGenerate(
            handle, Array(turns.size) { turns[it].first.toByteArray() }, Array(turns.size) { turns[it].second.toByteArray() },
            maxTokens, temperature, topP, sink,
        )
        return GenerationStats(r[0].toInt(), r[1].toInt(), r[2] != 0L, r[3].toInt(), r[4], r[5])
    }

    fun abort(handle: Long) = nativeAbort(handle)
    fun free(handle: Long) = nativeFree(handle)
    fun systemInfo(): String = nativeSystemInfo()

    companion object {
        /** [backendDir] is the folder that holds the CPU-specific libggml-cpu-*.so files. */
        fun create(backendDir: String): LlamaBridge {
            System.loadLibrary("sultan-llama")
            return LlamaBridge().apply { nativeInit(backendDir.toByteArray()) }
        }
    }
}
