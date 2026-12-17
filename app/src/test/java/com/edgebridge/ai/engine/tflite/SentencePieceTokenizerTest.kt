package com.edgebridge.ai.engine.tflite

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SentencePieceTokenizerTest {

    private fun writeVarint(out: ByteArrayOutputStream, value: Int) {
        var v = value.toLong() and 0xFFFFFFFFL
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                out.write(v.toInt())
                return
            }
            out.write(((v and 0x7FL) or 0x80L).toInt())
            v = v ushr 7
        }
    }

    private fun writeTag(out: ByteArrayOutputStream, field: Int, wire: Int) {
        writeVarint(out, (field shl 3) or wire)
    }

    private fun writePieceProto(piece: String, score: Float, type: Int = 1): ByteArray {
        val out = ByteArrayOutputStream()
        val bytes = piece.toByteArray(Charsets.UTF_8)
        writeTag(out, 1, 2)
        writeVarint(out, bytes.size)
        out.write(bytes)

        writeTag(out, 2, 5)
        val bb = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(score)
        out.write(bb.array())

        writeTag(out, 3, 0)
        writeVarint(out, type)
        return out.toByteArray()
    }

    private fun buildTestModelProto(modelType: Int, pieces: List<Triple<String, Float, Int>>): ByteArray {
        val out = ByteArrayOutputStream()
        for ((p, s, t) in pieces) {
            val sp = writePieceProto(p, s, t)
            writeTag(out, 1, 2)
            writeVarint(out, sp.size)
            out.write(sp)
        }
        // TrainerSpec
        val spec = ByteArrayOutputStream()
        writeTag(spec, 3, 0); writeVarint(spec, modelType)
        writeTag(spec, 40, 0); writeVarint(spec, 0) // unk
        writeTag(spec, 41, 0); writeVarint(spec, 1) // bos
        writeTag(spec, 42, 0); writeVarint(spec, 2) // eos
        writeTag(spec, 43, 0); writeVarint(spec, 3) // pad
        val specBytes = spec.toByteArray()
        writeTag(out, 2, 2)
        writeVarint(out, specBytes.size)
        out.write(specBytes)
        return out.toByteArray()
    }

    @Test
    fun `parses Unigram SentencePiece proto and encodes with byte fallback and padding`() {
        val proto = buildTestModelProto(
            modelType = 1, // UNIGRAM
            pieces = listOf(
                Triple("<unk>", 0f, 2),
                Triple("<bos>", 0f, 3),
                Triple("<eos>", 0f, 3),
                Triple("<pad>", 0f, 3),
                Triple("▁hello", -1.0f, 1),
                Triple("▁world", -1.2f, 1),
                Triple("▁", -3.0f, 1),
                Triple("<0x21>", -5.0f, 6), // '!'
            )
        )

        val tok = SentencePieceTokenizer.fromBytes(proto)
        assertEquals(SentencePieceTokenizer.ModelType.UNIGRAM, tok.modelType)
        assertEquals(8, tok.vocabSize)

        val ids = tok.encode("hello world!", addBos = true, addEos = true)
        // [bos=1, "▁hello"=4, "▁world"=5, <0x21>=7, eos=2]
        assertArrayEquals(intArrayOf(1, 4, 5, 7, 2), ids)

        val (padded, mask) = tok.encodePadded("hello world", sequenceLength = 6)
        assertArrayEquals(intArrayOf(1, 4, 5, 2, 3, 3), padded)
        assertArrayEquals(intArrayOf(1, 1, 1, 1, 0, 0), mask)
    }

    @Test
    fun `parses BPE SentencePiece proto and merges highest-score pairs`() {
        val proto = buildTestModelProto(
            modelType = 2, // BPE
            pieces = listOf(
                Triple("<unk>", 0f, 2),
                Triple("<bos>", 0f, 3),
                Triple("<eos>", 0f, 3),
                Triple("<pad>", 0f, 3),
                Triple("▁", -10f, 1),
                Triple("a", -10f, 1),
                Triple("b", -10f, 1),
                Triple("ab", -1.0f, 1),
                Triple("▁ab", -2.0f, 1),
            )
        )

        val tok = SentencePieceTokenizer.fromBytes(proto)
        assertEquals(SentencePieceTokenizer.ModelType.BPE, tok.modelType)
        val ids = tok.encode("ab", addBos = false, addEos = false)
        assertTrue(ids.size == 1 && ids[0] == 8) // merged "▁ab"
    }
}
