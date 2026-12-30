package com.sultan.aiaagent.core.local

import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException

/** Metadata read from a GGUF header without loading the weights. */
data class GgufInfo(
    val version: Int,
    val architecture: String,
    val name: String?,
    val quantization: String,
    val contextLength: Long?,
    val blockCount: Long?,
    val embeddingLength: Long?,
    val headCount: Long?,
    val headCountKv: Long?,
    val keyLength: Long?,
    val hasChatTemplate: Boolean,
    val fileSize: Long,
)

class InvalidModelException(message: String) : IOException(message)

object GgufParser {
    private const val MAX_STRING = 32L * 1024 * 1024
    private const val MAX_ENTRIES = 100_000L

    fun parse(file: File): GgufInfo {
        if (file.length() < 24) throw InvalidModelException("The file is too small to be a GGUF model")
        try {
            return DataInputStream(file.inputStream().buffered(1 shl 16)).use { Reader(it).read(file.length()) }
        } catch (e: EOFException) {
            throw InvalidModelException("The model file is incomplete")
        }
    }

    private class Reader(private val input: DataInputStream) {
        fun u32(): Long = Integer.reverseBytes(input.readInt()).toLong() and 0xffffffffL
        fun u64(): Long = java.lang.Long.reverseBytes(input.readLong())

        fun string(): String {
            val length = u64()
            if (length !in 0..MAX_STRING) throw InvalidModelException("Corrupt model metadata")
            return ByteArray(length.toInt()).also { input.readFully(it) }.decodeToString()
        }

        private fun skip(bytes: Long) {
            var left = bytes
            while (left > 0) {
                val n = input.skip(left)
                if (n <= 0) { input.readByte(); left-- } else left -= n
            }
        }

        private fun size(type: Long): Long = when (type) {
            0L, 1L, 7L -> 1
            2L, 3L -> 2
            4L, 5L, 6L -> 4
            10L, 11L, 12L -> 8
            else -> throw InvalidModelException("Unknown metadata type $type")
        }

        fun value(type: Long): Any? = when (type) {
            4L -> u32()
            5L -> Integer.reverseBytes(input.readInt()).toLong()
            10L, 11L -> u64()
            8L -> string()
            9L -> { array(); null }
            else -> { skip(size(type)); null }
        }

        private fun array() {
            val type = u32()
            val count = u64()
            if (count !in 0..50_000_000L) throw InvalidModelException("Corrupt model metadata")
            when (type) {
                8L -> repeat(count.toInt()) {
                    val n = u64()
                    if (n !in 0..MAX_STRING) throw InvalidModelException("Corrupt model metadata")
                    skip(n)
                }
                9L -> repeat(count.toInt()) { array() }
                else -> skip(count * size(type))
            }
        }

        fun read(fileSize: Long): GgufInfo {
            if (input.readInt() != 0x47475546) throw InvalidModelException("This is not a GGUF model file")
            val version = u32().toInt()
            if (version !in 2..3) throw InvalidModelException("GGUF version $version is not supported")
            u64() // tensor count
            val entries = u64()
            if (entries !in 0..MAX_ENTRIES) throw InvalidModelException("Corrupt model metadata")
            val kv = HashMap<String, Any?>()
            repeat(entries.toInt()) { val key = string(); kv[key] = value(u32()) }
            val arch = kv["general.architecture"] as? String ?: throw InvalidModelException("The model has no architecture")
            fun num(key: String) = kv["$arch.$key"] as? Long
            return GgufInfo(
                version, arch, kv["general.name"] as? String,
                (kv["general.file_type"] as? Long)?.let { FILE_TYPES[it] ?: "type $it" } ?: "unknown",
                num("context_length"), num("block_count"), num("embedding_length"),
                num("attention.head_count"), num("attention.head_count_kv"), num("attention.key_length"),
                kv.containsKey("tokenizer.chat_template"), fileSize,
            )
        }
    }

    private val FILE_TYPES = mapOf(
        0L to "F32", 1L to "F16", 2L to "Q4_0", 3L to "Q4_1", 7L to "Q8_0", 8L to "Q5_0", 9L to "Q5_1", 10L to "Q2_K",
        11L to "Q3_K_S", 12L to "Q3_K_M", 13L to "Q3_K_L", 14L to "Q4_K_S", 15L to "Q4_K_M", 16L to "Q5_K_S",
        17L to "Q5_K_M", 18L to "Q6_K", 19L to "IQ2_XXS", 22L to "IQ3_XS", 23L to "IQ3_XXS", 24L to "IQ1_S",
        25L to "IQ4_NL", 26L to "IQ3_S", 27L to "IQ3_M", 30L to "IQ4_XS", 32L to "BF16",
    )
}

enum class Fit { GOOD, TIGHT, TOO_LARGE }

object MemoryAdvisor {
    private const val MB = 1024L * 1024
    private const val COMPUTE_BUFFERS = 300 * MB

    /** Weights + a 16-bit KV cache + compute buffers. */
    fun estimate(info: GgufInfo, context: Int): Long {
        val layers = info.blockCount ?: 32
        val heads = (info.headCount ?: 32).coerceAtLeast(1)
        val perHead = info.keyLength ?: ((info.embeddingLength ?: 4096) / heads)
        val kv = layers * context * perHead * (info.headCountKv ?: heads) * 2 * 2
        return info.fileSize + kv + COMPUTE_BUFFERS
    }

    /** Android kills processes well before memory runs out, so usage is judged against total *and* available RAM. */
    fun fit(required: Long, totalRam: Long, availableRam: Long): Fit = when {
        required > totalRam * 6 / 10 || required > availableRam -> Fit.TOO_LARGE
        required > totalRam * 4 / 10 || required > availableRam * 8 / 10 -> Fit.TIGHT
        else -> Fit.GOOD
    }

    fun recommendedContext(totalRam: Long): Int = if (totalRam >= 7000 * MB) 4096 else 2048
}
