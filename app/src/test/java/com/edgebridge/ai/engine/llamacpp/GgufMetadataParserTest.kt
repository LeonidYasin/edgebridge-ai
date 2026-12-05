package com.edgebridge.ai.engine.llamacpp

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GgufMetadataParserTest {

    @Test
    fun `parses valid GGUF v3 header with quantization, context, and chat template`() {
        val bytes = buildSampleGgufV3(
            architecture = "gemma4",
            name = "Gemma-4-E2B-it",
            fileType = 15, // Q4_K_M
            contextLength = 32768,
            embeddingLength = 2048,
            chatTemplate = "{% if enable_thinking %}<|thought|>{% endif %}{% for t in tools %}tool_call{% endfor %}",
        )

        val meta = GgufMetadataParser.parseStream(ByteArrayInputStream(bytes))

        assertEquals(3, meta.version)
        assertEquals(42L, meta.tensorCount)
        assertEquals("gemma4", meta.architecture)
        assertEquals("Gemma-4-E2B-it", meta.modelName)
        assertEquals(15, meta.fileTypeCode)
        assertEquals("Q4_K_M", meta.quantizationLabel)
        assertEquals(32768, meta.contextLength)
        assertEquals(2048, meta.embeddingLength)
        assertTrue(meta.hasChatTemplate)
        assertTrue(meta.supportsThinkingTemplate)
        assertTrue(meta.supportsToolTemplate)
        assertFalse(meta.supportsVision)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects non-GGUF magic header`() {
        val bad = byteArrayOf(0x00, 0x01, 0x02, 0x03, 3, 0, 0, 0)
        GgufMetadataParser.parseStream(ByteArrayInputStream(bad))
    }

    private fun buildSampleGgufV3(
        architecture: String,
        name: String,
        fileType: Int,
        contextLength: Int,
        embeddingLength: Int,
        chatTemplate: String,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeInt(v: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun writeLong(v: Long) = out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())
        fun writeStr(s: String) {
            val utf8 = s.toByteArray(Charsets.UTF_8)
            writeLong(utf8.size.toLong())
            out.write(utf8)
        }

        // Magic "GGUF" LE = 0x46554747
        writeInt(0x46554747)
        writeInt(3) // version 3
        writeLong(42L) // tensor_count
        writeLong(7L) // kv_count

        // 1. general.architecture (STRING = 8)
        writeStr("general.architecture")
        writeInt(8)
        writeStr(architecture)

        // 2. general.name (STRING = 8)
        writeStr("general.name")
        writeInt(8)
        writeStr(name)

        // 3. general.file_type (UINT32 = 4)
        writeStr("general.file_type")
        writeInt(4)
        writeInt(fileType)

        // 4. gemma4.context_length (UINT32 = 4)
        writeStr("$architecture.context_length")
        writeInt(4)
        writeInt(contextLength)

        // 5. gemma4.embedding_length (UINT32 = 4)
        writeStr("$architecture.embedding_length")
        writeInt(4)
        writeInt(embeddingLength)

        // 6. tokenizer.ggml.tokens (ARRAY = 9 of STRING = 8, count = 2) -> exercises array skipping!
        writeStr("tokenizer.ggml.tokens")
        writeInt(9)
        writeInt(8)
        writeLong(2L)
        writeStr("<bos>")
        writeStr("<eos>")

        // 7. tokenizer.chat_template (STRING = 8)
        writeStr("tokenizer.chat_template")
        writeInt(8)
        writeStr(chatTemplate)

        return out.toByteArray()
    }
}
