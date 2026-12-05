package com.edgebridge.ai.engine.llamacpp

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class GgufMetadata(
    val version: Int,
    val tensorCount: Long,
    val architecture: String?,
    val modelName: String?,
    val contextLength: Int?,
    val embeddingLength: Int?,
    val fileTypeCode: Int?,
    val quantizationLabel: String?,
    val hasChatTemplate: Boolean,
    val supportsThinkingTemplate: Boolean,
    val supportsToolTemplate: Boolean,
    val supportsVision: Boolean,
)

/**
 * Pure-Kotlin streaming binary parser for GGUF v2/v3 headers.
 * Reads metadata key-value pairs safely while skipping large vocabulary arrays in O(1) memory.
 */
object GgufMetadataParser {

    private const val GGUF_MAGIC_LE = 0x46554747 // "GGUF" in little-endian
    private const val MAX_STRING_BYTES = 1024 * 1024 // 1 MiB safety cap per metadata string

    // GGUF value types (gguf_type)
    private const val TYPE_UINT8 = 0
    private const val TYPE_INT8 = 1
    private const val TYPE_UINT16 = 2
    private const val TYPE_INT16 = 3
    private const val TYPE_UINT32 = 4
    private const val TYPE_INT32 = 5
    private const val TYPE_FLOAT32 = 6
    private const val TYPE_BOOL = 7
    private const val TYPE_STRING = 8
    private const val TYPE_ARRAY = 9
    private const val TYPE_UINT64 = 10
    private const val TYPE_INT64 = 11
    private const val TYPE_FLOAT64 = 12

    fun parseFile(file: File): GgufMetadata {
        BufferedInputStream(FileInputStream(file), 64 * 1024).use { stream ->
            return parseStream(stream)
        }
    }

    fun parseStream(input: InputStream): GgufMetadata {
        val reader = LittleEndianReader(DataInputStream(input))
        val magic = reader.readInt()
        require(magic == GGUF_MAGIC_LE) {
            "Invalid GGUF magic header: 0x${magic.toUInt().toString(16)}"
        }
        val version = reader.readInt()
        require(version in 2..3) {
            "Unsupported GGUF version: $version (expected 2 or 3)"
        }
        val tensorCount = reader.readLong()
        val kvCount = reader.readLong()
        require(kvCount in 0..100_000) {
            "Unreasonable GGUF metadata KV count: $kvCount"
        }

        var architecture: String? = null
        var modelName: String? = null
        var fileTypeCode: Int? = null
        var chatTemplate: String? = null
        var supportsVision = false
        val intProperties = mutableMapOf<String, Int>()

        for (i in 0 until kvCount) {
            val key = reader.readString()
            val valueType = reader.readInt()
            when (valueType) {
                TYPE_STRING -> {
                    val value = reader.readString()
                    when (key) {
                        "general.architecture" -> architecture = value
                        "general.name" -> modelName = value
                        "tokenizer.chat_template" -> chatTemplate = value
                    }
                }
                TYPE_UINT32, TYPE_INT32 -> {
                    val value = reader.readInt()
                    if (key == "general.file_type") {
                        fileTypeCode = value
                    } else if (key.endsWith(".context_length") || key.endsWith(".embedding_length")) {
                        intProperties[key] = value
                    }
                }
                TYPE_UINT64, TYPE_INT64 -> {
                    val value = reader.readLong()
                    if (key.endsWith(".context_length") || key.endsWith(".embedding_length")) {
                        intProperties[key] = value.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
                    }
                }
                else -> reader.skipValue(valueType)
            }
            if (key.contains("vision") || key.startsWith("clip.")) {
                supportsVision = true
            }
        }

        val archPrefix = architecture?.lowercase()
        val contextLen = archPrefix?.let { intProperties["$it.context_length"] }
            ?: intProperties.entries.firstOrNull { it.key.endsWith(".context_length") }?.value
        val embLen = archPrefix?.let { intProperties["$it.embedding_length"] }
            ?: intProperties.entries.firstOrNull { it.key.endsWith(".embedding_length") }?.value

        val tplLower = chatTemplate?.lowercase().orEmpty()
        val supportsThinking = tplLower.contains("thought") ||
            tplLower.contains("think") ||
            tplLower.contains("enable_thinking")
        val supportsTools = tplLower.contains("tool_call") || tplLower.contains("tools")

        return GgufMetadata(
            version = version,
            tensorCount = tensorCount,
            architecture = architecture,
            modelName = modelName,
            contextLength = contextLen,
            embeddingLength = embLen,
            fileTypeCode = fileTypeCode,
            quantizationLabel = mapFileTypeToQuantization(fileTypeCode),
            hasChatTemplate = !chatTemplate.isNullOrBlank(),
            supportsThinkingTemplate = supportsThinking,
            supportsToolTemplate = supportsTools,
            supportsVision = supportsVision,
        )
    }

    fun mapFileTypeToQuantization(code: Int?): String? = when (code) {
        0 -> "F32"
        1 -> "F16"
        2 -> "Q4_0"
        3 -> "Q4_1"
        7 -> "Q8_0"
        8 -> "Q5_0"
        9 -> "Q5_1"
        10 -> "Q2_K"
        11 -> "Q3_K_S"
        12 -> "Q3_K_M"
        13 -> "Q3_K_L"
        14 -> "Q4_K_S"
        15 -> "Q4_K_M"
        16 -> "Q5_K_S"
        17 -> "Q5_K_M"
        18 -> "Q6_K"
        19 -> "IQ2_XXS"
        20 -> "IQ2_XS"
        21 -> "Q2_K_S"
        22 -> "IQ3_XS"
        23 -> "IQ3_XXS"
        24 -> "IQ1_S"
        25 -> "IQ4_NL"
        26 -> "IQ3_S"
        27 -> "IQ3_M"
        28 -> "IQ2_S"
        29 -> "IQ2_M"
        30 -> "IQ4_XS"
        31 -> "IQ1_M"
        32 -> "BF16"
        else -> code?.let { "GGUF_TYPE_$it" }
    }

    private class LittleEndianReader(private val stream: DataInputStream) {
        private val buf8 = ByteArray(8)

        fun readByte(): Int {
            val b = stream.read()
            if (b < 0) throw EOFException("Unexpected EOF in GGUF")
            return b
        }

        fun readShort(): Short {
            stream.readFully(buf8, 0, 2)
            return ByteBuffer.wrap(buf8, 0, 2).order(ByteOrder.LITTLE_ENDIAN).short
        }

        fun readInt(): Int {
            stream.readFully(buf8, 0, 4)
            return ByteBuffer.wrap(buf8, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
        }

        fun readLong(): Long {
            stream.readFully(buf8, 0, 8)
            return ByteBuffer.wrap(buf8, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
        }

        fun readString(): String {
            val lenLong = readLong()
            require(lenLong in 0..MAX_STRING_BYTES) {
                "GGUF string length out of bounds: $lenLong"
            }
            val len = lenLong.toInt()
            if (len == 0) return ""
            val bytes = ByteArray(len)
            stream.readFully(bytes)
            return bytes.toString(Charsets.UTF_8)
        }

        fun skipBytesFully(count: Long) {
            var remaining = count
            while (remaining > 0) {
                val skipped = stream.skip(remaining)
                if (skipped > 0) {
                    remaining -= skipped
                } else {
                    if (stream.read() < 0) throw EOFException("Unexpected EOF skipping GGUF bytes")
                    remaining--
                }
            }
        }

        fun skipValue(valueType: Int) {
            when (valueType) {
                TYPE_UINT8, TYPE_INT8, TYPE_BOOL -> skipBytesFully(1)
                TYPE_UINT16, TYPE_INT16 -> skipBytesFully(2)
                TYPE_UINT32, TYPE_INT32, TYPE_FLOAT32 -> skipBytesFully(4)
                TYPE_UINT64, TYPE_INT64, TYPE_FLOAT64 -> skipBytesFully(8)
                TYPE_STRING -> {
                    val len = readLong()
                    require(len in 0..16_777_216) { "GGUF string skip too large: $len" }
                    skipBytesFully(len)
                }
                TYPE_ARRAY -> {
                    val elemType = readInt()
                    val count = readLong()
                    require(count in 0..10_000_000) { "GGUF array count out of bounds: $count" }
                    val fixedSize = fixedElementSize(elemType)
                    if (fixedSize > 0) {
                        skipBytesFully(fixedSize * count)
                    } else {
                        for (i in 0 until count) {
                            skipValue(elemType)
                        }
                    }
                }
                else -> throw IllegalArgumentException("Unknown GGUF metadata type: $valueType")
            }
        }

        private fun fixedElementSize(valueType: Int): Long = when (valueType) {
            TYPE_UINT8, TYPE_INT8, TYPE_BOOL -> 1L
            TYPE_UINT16, TYPE_INT16 -> 2L
            TYPE_UINT32, TYPE_INT32, TYPE_FLOAT32 -> 4L
            TYPE_UINT64, TYPE_INT64, TYPE_FLOAT64 -> 8L
            else -> -1L
        }
    }
}
