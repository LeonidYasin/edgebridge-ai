package com.edgebridge.ai.engine.tflite

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/**
 * Pure-Kotlin SentencePiece (`ModelProto`) reader and encoder supporting both Unigram (Viterbi)
 * and BPE merges with `<0xXX>` byte fallback, used for `.tflite` text embedding models
 * (e.g., `embeddinggemma-300m` paired with `sentencepiece.model`).
 */
class SentencePieceTokenizer private constructor(
    private val pieces: List<PieceEntry>,
    private val pieceToId: Map<String, Int>,
    private val byteFallbackIds: IntArray,
    private val maxPieceLen: Int,
    val modelType: ModelType,
    val unkId: Int,
    val bosId: Int,
    val eosId: Int,
    val padId: Int,
    val addDummyPrefix: Boolean,
    val removeExtraWhitespaces: Boolean,
    val escapeWhitespaces: Boolean,
) {
    enum class ModelType(val protoValue: Int) {
        UNIGRAM(1),
        BPE(2),
        WORD(3),
        CHAR(4),
        ;

        companion object {
            fun fromProto(value: Int): ModelType = entries.firstOrNull { it.protoValue == value } ?: UNIGRAM
        }
    }

    enum class PieceType(val protoValue: Int) {
        NORMAL(1),
        UNKNOWN(2),
        CONTROL(3),
        USER_DEFINED(4),
        UNUSED(5),
        BYTE(6),
        ;

        companion object {
            fun fromProto(value: Int): PieceType = entries.firstOrNull { it.protoValue == value } ?: NORMAL
        }
    }

    data class PieceEntry(
        val piece: String,
        val score: Float,
        val type: PieceType,
    )

    val vocabSize: Int get() = pieces.size

    fun encode(
        rawText: String,
        addBos: Boolean = bosId >= 0,
        addEos: Boolean = eosId >= 0,
    ): IntArray {
        val normalized = normalizeText(rawText)
        val bodyIds = when (modelType) {
            ModelType.BPE -> encodeBpe(normalized)
            ModelType.CHAR -> encodeChar(normalized)
            ModelType.UNIGRAM, ModelType.WORD -> encodeUnigram(normalized)
        }
        val out = ArrayList<Int>(bodyIds.size + 2)
        if (addBos && bosId >= 0) out.add(bosId)
        out.addAll(bodyIds)
        if (addEos && eosId >= 0) out.add(eosId)
        return out.toIntArray()
    }

    fun encodePadded(
        rawText: String,
        sequenceLength: Int,
        addBos: Boolean = bosId >= 0,
        addEos: Boolean = eosId >= 0,
    ): Pair<IntArray, IntArray> {
        val tokens = encode(rawText, addBos = addBos, addEos = addEos)
        val effectivePad = if (padId >= 0) padId else 0
        val inputIds = IntArray(sequenceLength) { effectivePad }
        val attentionMask = IntArray(sequenceLength) { 0 }

        val copyCount = min(tokens.size, sequenceLength)
        for (i in 0 until copyCount) {
            inputIds[i] = tokens[i]
            attentionMask[i] = 1
        }
        // Preserve EOS at the final token slot if truncated and EOS is enabled.
        if (tokens.size > sequenceLength && addEos && eosId >= 0 && sequenceLength > 1) {
            inputIds[sequenceLength - 1] = eosId
        }
        return inputIds to attentionMask
    }

    private fun normalizeText(rawText: String): String {
        var s = rawText.trim()
        if (removeExtraWhitespaces) {
            s = s.replace(Regex("\\s+"), " ")
        }
        if (s.isEmpty()) return ""
        if (escapeWhitespaces) {
            s = s.replace(' ', '▁')
            if (addDummyPrefix && !s.startsWith('▁')) {
                s = "▁$s"
            }
        }
        return s
    }

    private fun encodeUnigram(text: String): List<Int> {
        val n = text.length
        if (n == 0) return emptyList()

        val bestScore = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }
        val backLen = IntArray(n + 1)
        val backIds = arrayOfNulls<List<Int>>(n + 1)
        bestScore[0] = 0f

        for (i in 0 until n) {
            val cur = bestScore[i]
            if (cur == Float.NEGATIVE_INFINITY) continue

            var matchedAny = false
            val limit = min(n, i + maxPieceLen)
            for (end in (i + 1)..limit) {
                val sub = text.substring(i, end)
                val id = pieceToId[sub] ?: continue
                val entry = pieces[id]
                if (entry.type == PieceType.UNUSED || entry.type == PieceType.CONTROL) continue
                matchedAny = true
                val candScore = cur + entry.score
                if (candScore > bestScore[end]) {
                    bestScore[end] = candScore
                    backLen[end] = end - i
                    backIds[end] = listOf(id)
                }
            }

            // Advance by 1 Unicode code point with byte fallback / unk if no piece matched cleanly
            val cpLen = Character.charCount(text.codePointAt(i))
            val next = i + cpLen
            if (!matchedAny || bestScore[next] == Float.NEGATIVE_INFINITY) {
                val fallbackIds = encodeFallbackCodePoint(text.substring(i, next))
                val penalty = -25.0f * fallbackIds.size
                if (cur + penalty > bestScore[next]) {
                    bestScore[next] = cur + penalty
                    backLen[next] = cpLen
                    backIds[next] = fallbackIds
                }
            }
        }

        val reversed = ArrayList<List<Int>>()
        var pos = n
        while (pos > 0) {
            val step = backLen[pos].coerceAtLeast(1)
            val ids = backIds[pos] ?: listOf(unkId.coerceAtLeast(0))
            reversed.add(ids)
            pos -= step
        }
        val out = ArrayList<Int>(n)
        for (i in reversed.indices.reversed()) {
            out.addAll(reversed[i])
        }
        return out
    }

    private fun encodeBpe(text: String): List<Int> {
        if (text.isEmpty()) return emptyList()
        val symbols = ArrayList<String>(text.length)
        var i = 0
        while (i < text.length) {
            val cpLen = Character.charCount(text.codePointAt(i))
            symbols.add(text.substring(i, i + cpLen))
            i += cpLen
        }

        while (symbols.size >= 2) {
            var bestIdx = -1
            var bestScore = Float.NEGATIVE_INFINITY
            var bestMerged: String? = null

            for (idx in 0 until symbols.size - 1) {
                val merged = symbols[idx] + symbols[idx + 1]
                val id = pieceToId[merged] ?: continue
                val entry = pieces[id]
                if (entry.type == PieceType.UNUSED || entry.type == PieceType.CONTROL) continue
                if (entry.score > bestScore) {
                    bestScore = entry.score
                    bestIdx = idx
                    bestMerged = merged
                }
            }
            if (bestIdx < 0 || bestMerged == null) break
            symbols[bestIdx] = bestMerged
            symbols.removeAt(bestIdx + 1)
        }

        val out = ArrayList<Int>(symbols.size)
        for (sym in symbols) {
            val direct = pieceToId[sym]
            if (direct != null) {
                out.add(direct)
            } else {
                out.addAll(encodeFallbackCodePoint(sym))
            }
        }
        return out
    }

    private fun encodeChar(text: String): List<Int> {
        val out = ArrayList<Int>(text.length)
        var i = 0
        while (i < text.length) {
            val cpLen = Character.charCount(text.codePointAt(i))
            val ch = text.substring(i, i + cpLen)
            val id = pieceToId[ch]
            if (id != null) out.add(id) else out.addAll(encodeFallbackCodePoint(ch))
            i += cpLen
        }
        return out
    }

    private fun encodeFallbackCodePoint(segment: String): List<Int> {
        val bytes = segment.toByteArray(Charsets.UTF_8)
        val out = ArrayList<Int>(bytes.size)
        var allBytesMapped = true
        for (b in bytes) {
            val mapped = byteFallbackIds[b.toInt() and 0xFF]
            if (mapped >= 0) {
                out.add(mapped)
            } else {
                allBytesMapped = false
                break
            }
        }
        if (allBytesMapped && out.isNotEmpty()) return out
        return listOf(unkId.coerceAtLeast(0))
    }

    companion object {
        private val BYTE_PIECE_REGEX = Regex("^<0x([0-9A-Fa-f]{2})>$")

        fun fromFile(file: File): SentencePieceTokenizer = fromBytes(file.readBytes())

        fun fromBytes(bytes: ByteArray): SentencePieceTokenizer {
            val pieces = mutableListOf<PieceEntry>()
            var modelType = ModelType.UNIGRAM
            var unkId = 0
            var bosId = 1
            var eosId = 2
            var padId = -1
            var addDummyPrefix = true
            var removeExtraWhitespaces = true
            var escapeWhitespaces = true

            val reader = ProtoReader(bytes, 0, bytes.size)
            while (reader.hasRemaining()) {
                val tag = reader.readVarint() ?: break
                val fieldNumber = (tag ushr 3).toInt()
                val wireType = (tag and 0x7L).toInt()
                when (fieldNumber) {
                    1 if wireType == 2 -> {
                        val sub = reader.readBytesSlice()
                        pieces.add(parseSentencePiece(sub))
                    }
                    2 if wireType == 2 -> {
                        val sub = reader.readBytesSlice()
                        val specReader = ProtoReader(sub, 0, sub.size)
                        while (specReader.hasRemaining()) {
                            val sTag = specReader.readVarint() ?: break
                            val sField = (sTag ushr 3).toInt()
                            val sWire = (sTag and 0x7L).toInt()
                            when {
                                sField == 3 && sWire == 0 -> modelType = ModelType.fromProto((specReader.readVarint() ?: 1L).toInt())
                                sField == 40 && sWire == 0 -> unkId = (specReader.readVarint() ?: 0L).toInt()
                                sField == 41 && sWire == 0 -> bosId = (specReader.readVarint() ?: 1L).toInt()
                                sField == 42 && sWire == 0 -> eosId = (specReader.readVarint() ?: 2L).toInt()
                                sField == 43 && sWire == 0 -> padId = (specReader.readVarint() ?: -1L).toInt()
                                else -> specReader.skipField(sWire)
                            }
                        }
                    }
                    3 if wireType == 2 -> {
                        val sub = reader.readBytesSlice()
                        val normReader = ProtoReader(sub, 0, sub.size)
                        while (normReader.hasRemaining()) {
                            val nTag = normReader.readVarint() ?: break
                            val nField = (nTag ushr 3).toInt()
                            val nWire = (nTag and 0x7L).toInt()
                            when {
                                nField == 4 && nWire == 0 -> addDummyPrefix = (normReader.readVarint() ?: 1L) != 0L
                                nField == 5 && nWire == 0 -> removeExtraWhitespaces = (normReader.readVarint() ?: 1L) != 0L
                                nField == 6 && nWire == 0 -> escapeWhitespaces = (normReader.readVarint() ?: 1L) != 0L
                                else -> normReader.skipField(nWire)
                            }
                        }
                    }
                    else -> reader.skipField(wireType)
                }
            }

            require(pieces.isNotEmpty()) { "Invalid SentencePiece model: vocabulary is empty." }

            val pieceToId = HashMap<String, Int>(pieces.size * 2)
            val byteFallbackIds = IntArray(256) { -1 }
            var maxLen = 1

            pieces.forEachIndexed { idx, entry ->
                pieceToId.putIfAbsent(entry.piece, idx)
                if (entry.type != PieceType.CONTROL && entry.type != PieceType.UNUSED) {
                    if (entry.piece.length > maxLen) maxLen = entry.piece.length
                }
                val m = BYTE_PIECE_REGEX.matchEntire(entry.piece)
                if (m != null) {
                    val bVal = m.groupValues[1].toInt(16)
                    if (bVal in 0..255) byteFallbackIds[bVal] = idx
                }
                if (entry.piece == "<pad>" && padId < 0) padId = idx
            }

            return SentencePieceTokenizer(
                pieces = pieces,
                pieceToId = pieceToId,
                byteFallbackIds = byteFallbackIds,
                maxPieceLen = maxLen,
                modelType = modelType,
                unkId = unkId,
                bosId = bosId,
                eosId = eosId,
                padId = padId,
                addDummyPrefix = addDummyPrefix,
                removeExtraWhitespaces = removeExtraWhitespaces,
                escapeWhitespaces = escapeWhitespaces,
            )
        }

        private fun parseSentencePiece(bytes: ByteArray): PieceEntry {
            var piece = ""
            var score = 0f
            var type = PieceType.NORMAL
            val r = ProtoReader(bytes, 0, bytes.size)
            while (r.hasRemaining()) {
                val tag = r.readVarint() ?: break
                val field = (tag ushr 3).toInt()
                val wire = (tag and 0x7L).toInt()
                when {
                    field == 1 && wire == 2 -> piece = r.readBytesSlice().toString(Charsets.UTF_8)
                    field == 2 && wire == 5 -> score = r.readFloat32()
                    field == 3 && wire == 0 -> type = PieceType.fromProto((r.readVarint() ?: 1L).toInt())
                    else -> r.skipField(wire)
                }
            }
            return PieceEntry(piece = piece, score = score, type = type)
        }
    }

    private class ProtoReader(
        private val data: ByteArray,
        private var pos: Int,
        private val limit: Int,
    ) {
        fun hasRemaining(): Boolean = pos < limit

        fun readVarint(): Long? {
            if (pos >= limit) return null
            var result = 0L
            var shift = 0
            while (pos < limit && shift < 64) {
                val b = data[pos++].toInt() and 0xFF
                result = result or ((b.toLong() and 0x7FL) shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
            }
            return result
        }

        fun readBytesSlice(): ByteArray {
            val len = (readVarint() ?: 0L).toInt().coerceAtLeast(0)
            val end = (pos + len).coerceAtMost(limit)
            val slice = data.copyOfRange(pos, end)
            pos = end
            return slice
        }

        fun readFloat32(): Float {
            if (pos + 4 > limit) {
                pos = limit
                return 0f
            }
            val bb = ByteBuffer.wrap(data, pos, 4).order(ByteOrder.LITTLE_ENDIAN)
            pos += 4
            return bb.float
        }

        fun skipField(wireType: Int) {
            when (wireType) {
                0 -> readVarint()
                1 -> pos = (pos + 8).coerceAtMost(limit)
                2 -> {
                    val len = (readVarint() ?: 0L).toInt().coerceAtLeast(0)
                    pos = (pos + len).coerceAtMost(limit)
                }
                5 -> pos = (pos + 4).coerceAtMost(limit)
                else -> pos = limit
            }
        }
    }
}
