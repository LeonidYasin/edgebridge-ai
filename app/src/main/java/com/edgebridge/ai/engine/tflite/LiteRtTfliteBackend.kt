package com.edgebridge.ai.engine.tflite

import android.content.ComponentCallbacks2
import com.edgebridge.ai.core.BackendAvailability
import com.edgebridge.ai.core.EmbeddingResult
import com.edgebridge.ai.core.EngineType
import com.edgebridge.ai.core.InferenceBackend
import com.edgebridge.ai.core.InferenceStreamEvent
import com.edgebridge.ai.core.ModelCapabilities
import com.edgebridge.ai.core.NormalizedChatRequest
import com.edgebridge.ai.core.RegisteredModel
import java.io.File
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter

/**
 * Secondary LiteRT TFLite Interpreter backend for `.tflite` embedding models
 * (such as `embeddinggemma-300M_seq*_mixed-precision.tflite` + `sentencepiece.model`,
 * or standalone `STRING`-tensor `.tflite` embedders).
 */
class LiteRtTfliteBackend : InferenceBackend {

    override val engineType: EngineType = EngineType.LITERT_TFLITE

    private val mutex = Mutex()
    private var loadedModel: RegisteredModel? = null
    private var interpreter: Interpreter? = null
    private var tokenizer: SentencePieceTokenizer? = null
    private var acceleratorLabel: String? = null

    override suspend fun checkAvailability(): BackendAvailability {
        return BackendAvailability(
            available = true,
            summary = "LiteRT TFLite Interpreter active",
            details = "Supports .tflite embedding models (STRING inputs or INT32/INT64 token IDs with sentencepiece.model).",
        )
    }

    override suspend fun inspectModel(filePath: String): ModelCapabilities = withContext(Dispatchers.IO) {
        val file = File(filePath)
        if (!file.exists() || !file.isFile) {
            return@withContext ModelCapabilities(
                isEmbeddingModel = true,
                inspectionError = "TFLite file does not exist: $filePath",
            )
        }
        try {
            val opts = Interpreter.Options().setNumThreads(2)
            Interpreter(file, opts).use { interp ->
                val sigs = runCatching { interp.signatureKeys.toList() }.getOrDefault(emptyList())
                val inTensor = if (interp.inputTensorCount > 0) interp.getInputTensor(0) else null
                val outTensor = if (interp.outputTensorCount > 0) interp.getOutputTensor(0) else null

                val inShape = inTensor?.shape() ?: intArrayOf()
                val outShape = outTensor?.shape() ?: intArrayOf()
                val seqLen = inShape.lastOrNull()?.takeIf { it > 1 } ?: 1024
                val embDim = outShape.lastOrNull()?.takeIf { it > 1 }
                val needsTokenizer = inTensor != null &&
                    (inTensor.dataType() == DataType.INT32 || inTensor.dataType() == DataType.INT64)
                val companion = findCompanionTokenizer(file, null)
                val missingTokenizerNote = if (needsTokenizer && companion == null) {
                    "Требуется файл токенизатора sentencepiece.model / tokenizer.model рядом с .tflite (будет запрошен при запуске)."
                } else {
                    null
                }

                ModelCapabilities(
                    supportsText = true,
                    supportsVision = false,
                    supportsAudio = false,
                    supportsVideo = false,
                    supportsThinking = false,
                    supportsToolCalling = false,
                    supportsStructuredOutput = false,
                    isEmbeddingModel = true,
                    maxContextTokens = seqLen,
                    embeddingDimension = embDim,
                    supportedAccelerators = listOf("CPU"),
                    architecture = if (sigs.isNotEmpty()) "tflite (${sigs.joinToString(",")})" else "tflite",
                    inspectionError = missingTokenizerNote,
                )
            }
        } catch (t: Throwable) {
            ModelCapabilities(
                isEmbeddingModel = true,
                inspectionError = t.message ?: "Failed to inspect .tflite graph",
            )
        }
    }

    override suspend fun ensureLoaded(model: RegisteredModel) {
        mutex.withLock {
            if (loadedModel?.id == model.id && interpreter != null) return
            unloadLocked()
            withContext(Dispatchers.IO) {
                loadLocked(model)
            }
        }
    }

    override suspend fun unload() {
        mutex.withLock {
            unloadLocked()
        }
    }

    override suspend fun unloadLlm() = Unit

    override suspend fun unloadEmbedding() = unload()

    override fun loadedModelId(): String? = loadedModel?.id

    override fun loadedLlmModelId(): String? = null

    override fun loadedEmbeddingModelId(): String? = loadedModel?.id

    override fun activeAcceleratorName(): String? = acceleratorLabel

    override fun llmAcceleratorName(): String? = null

    override fun embeddingAcceleratorName(): String? = acceleratorLabel

    override fun streamChatCompletion(
        model: RegisteredModel,
        request: NormalizedChatRequest,
    ): Flow<InferenceStreamEvent> = flow {
        emit(
            InferenceStreamEvent.Error(
                message = "Model '${model.id}' is a .tflite embedding model and only supports POST /v1/embeddings. Use .litertlm or .gguf for chat completions.",
                code = "model_not_chat",
                statusCode = 400,
            )
        )
    }

    override suspend fun computeEmbeddings(
        model: RegisteredModel,
        inputs: List<String>,
        dimensions: Int?,
    ): EmbeddingResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (loadedModel?.id != model.id || interpreter == null) {
                unloadLocked()
                loadLocked(model)
            }
            val interp = interpreter ?: error("TFLite interpreter is not initialized.")
            val vectors = ArrayList<List<Float>>(inputs.size)
            var totalTokens = 0

            val inCount = interp.inputTensorCount
            val outCount = interp.outputTensorCount
            require(inCount >= 1 && outCount >= 1) { "TFLite model exposes no inputs/outputs." }

            val inputTypes = (0 until inCount).map { interp.getInputTensor(it).dataType() }
            val isStringInput = inputTypes[0] == DataType.STRING

            val tok = tokenizer
            if (!isStringInput && tok == null) {
                error(
                    "Модель ${model.displayName} принимает token IDs, но не найден файл sentencepiece.model / tokenizer.model. " +
                        "Импортируйте его в настройках модели или скачайте .litertlm модель embeddinggemma-2-text-270m."
                )
            }

            for (rawText in inputs) {
                val vec = if (isStringInput) {
                    runStringInference(interp, rawText)
                } else {
                    val (vecOut, tokCount) = runTokenizedInference(interp, tok!!, rawText)
                    totalTokens += tokCount
                    vecOut
                }
                if (isStringInput) {
                    totalTokens += (rawText.length / 4).coerceAtLeast(1)
                }
                val sliced = if (dimensions != null && dimensions > 0 && dimensions < vec.size) {
                    vec.copyOfRange(0, dimensions)
                } else {
                    vec
                }
                vectors.add(l2Normalize(sliced).toList())
            }

            EmbeddingResult(vectors = vectors, promptTokens = totalTokens)
        }
    }

    override suspend fun cancelActive() = Unit

    override suspend fun trimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        ) {
            unload()
        }
    }

    private fun loadLocked(model: RegisteredModel) {
        val file = File(model.filePath)
        require(file.exists() && file.isFile) { "TFLite file not found: ${model.filePath}" }
        val opts = Interpreter.Options().apply {
            setNumThreads(model.runtimeSettings.cpuThreads.coerceIn(1, 8))
            setUseXNNPACK(true)
        }
        val interp = Interpreter(file, opts)
        val companion = findCompanionTokenizer(file, model.tokenizerPath)
        val loadedTokenizer = companion?.let { SentencePieceTokenizer.fromFile(it) }

        interpreter = interp
        tokenizer = loadedTokenizer
        loadedModel = model
        acceleratorLabel = "CPU (TFLite XNNPACK)"
    }

    private fun unloadLocked() {
        runCatching { interpreter?.close() }
        interpreter = null
        tokenizer = null
        loadedModel = null
        acceleratorLabel = null
    }

    private fun runStringInference(interp: Interpreter, text: String): FloatArray {
        val inShape = interp.getInputTensor(0).shape()
        val inputObj: Any = if (inShape.size >= 2) arrayOf(arrayOf(text)) else arrayOf(text)
        val outTensor = interp.getOutputTensor(0)
        val outShape = outTensor.shape()
        val embDim = outShape.lastOrNull()?.coerceAtLeast(1) ?: 768

        return when (outShape.size) {
            2 -> {
                val outBuf = Array(outShape[0].coerceAtLeast(1)) { FloatArray(embDim) }
                interp.runForMultipleInputsOutputs(arrayOf(inputObj), mapOf(0 to outBuf))
                outBuf[0]
            }
            3 -> {
                val seq = outShape[1].coerceAtLeast(1)
                val outBuf = Array(1) { Array(seq) { FloatArray(embDim) } }
                interp.runForMultipleInputsOutputs(arrayOf(inputObj), mapOf(0 to outBuf))
                meanPool(outBuf[0], mask = null)
            }
            else -> {
                val outBuf = FloatArray(embDim)
                interp.runForMultipleInputsOutputs(arrayOf(inputObj), mapOf(0 to outBuf))
                outBuf
            }
        }
    }

    private fun runTokenizedInference(
        interp: Interpreter,
        tok: SentencePieceTokenizer,
        text: String,
    ): Pair<FloatArray, Int> {
        val inCount = interp.inputTensorCount
        val primaryTensor = interp.getInputTensor(0)
        val primaryShape = primaryTensor.shape()
        val seqLen = primaryShape.lastOrNull()?.takeIf { it > 1 } ?: 512

        val (tokenIds, mask) = tok.encodePadded(text, sequenceLength = seqLen)
        val activeTokenCount = mask.sum().coerceAtLeast(1)

        val inputs = Array<Any>(inCount) { idx ->
            val tensor = interp.getInputTensor(idx)
            val name = tensor.name().lowercase()
            val dtype = tensor.dataType()
            val shape = tensor.shape()
            val tSeq = shape.lastOrNull()?.takeIf { it > 1 } ?: seqLen

            val sourceArr = when {
                name.contains("mask") || idx == 1 && !name.contains("pos") && !name.contains("type") && !name.contains("segment") -> mask
                name.contains("pos") -> IntArray(tSeq) { it }
                name.contains("type") || name.contains("segment") -> IntArray(tSeq) { 0 }
                else -> tokenIds
            }

            convertTensorInput(sourceArr, dtype, shape)
        }

        val outIndex = findEmbeddingOutputIndex(interp)
        val outTensor = interp.getOutputTensor(outIndex)
        val outShape = outTensor.shape()
        val embDim = outShape.lastOrNull()?.coerceAtLeast(1) ?: 768

        val vec = when (outShape.size) {
            2 -> {
                val buf = Array(outShape[0].coerceAtLeast(1)) { FloatArray(embDim) }
                interp.runForMultipleInputsOutputs(inputs, mapOf(outIndex to buf))
                buf[0]
            }
            3 -> {
                val seq = outShape[1].coerceAtLeast(1)
                val buf = Array(1) { Array(seq) { FloatArray(embDim) } }
                interp.runForMultipleInputsOutputs(inputs, mapOf(outIndex to buf))
                meanPool(buf[0], mask = mask)
            }
            else -> {
                val buf = FloatArray(embDim)
                interp.runForMultipleInputsOutputs(inputs, mapOf(outIndex to buf))
                buf
            }
        }
        return vec to activeTokenCount
    }

    private fun findEmbeddingOutputIndex(interp: Interpreter): Int {
        var bestIdx = 0
        var bestRankScore = -1
        for (i in 0 until interp.outputTensorCount) {
            val t = interp.getOutputTensor(i)
            val name = t.name().lowercase()
            val shape = t.shape()
            val score = when {
                name.contains("embed") || name.contains("pool") || name.contains("sentence") -> 10
                shape.size == 2 && (shape.lastOrNull() ?: 0) >= 64 -> 6
                shape.size == 3 && (shape.lastOrNull() ?: 0) >= 64 -> 4
                else -> 1
            }
            if (score > bestRankScore) {
                bestRankScore = score
                bestIdx = i
            }
        }
        return bestIdx
    }

    private fun convertTensorInput(values: IntArray, dtype: DataType, shape: IntArray): Any {
        val len = shape.lastOrNull()?.takeIf { it > 0 } ?: values.size
        val fitted = if (values.size == len) values else IntArray(len) { if (it < values.size) values[it] else 0 }
        return when (dtype) {
            DataType.INT64 -> {
                val longs = LongArray(len) { fitted[it].toLong() }
                if (shape.size >= 2) arrayOf(longs) else longs
            }
            DataType.FLOAT32 -> {
                val floats = FloatArray(len) { fitted[it].toFloat() }
                if (shape.size >= 2) arrayOf(floats) else floats
            }
            else -> {
                if (shape.size >= 2) arrayOf(fitted) else fitted
            }
        }
    }

    private fun meanPool(tokens: Array<FloatArray>, mask: IntArray?): FloatArray {
        if (tokens.isEmpty()) return floatArrayOf()
        val dim = tokens[0].size
        val acc = FloatArray(dim)
        var count = 0
        for (i in tokens.indices) {
            val weight = if (mask != null && i < mask.size) mask[i] else 1
            if (weight == 0) continue
            count++
            val row = tokens[i]
            for (d in 0 until dim) acc[d] += row[d]
        }
        if (count > 0) {
            val inv = 1f / count.toFloat()
            for (d in 0 until dim) acc[d] *= inv
        }
        return acc
    }

    private fun l2Normalize(vec: FloatArray): FloatArray {
        var sumSq = 0.0
        for (v in vec) sumSq += v.toDouble() * v.toDouble()
        if (sumSq <= 1e-12) return vec
        val norm = sqrt(sumSq).toFloat()
        return FloatArray(vec.size) { vec[it] / norm }
    }

    companion object {
        fun findCompanionTokenizer(modelFile: File, explicitTokenizerPath: String?): File? {
            if (!explicitTokenizerPath.isNullOrBlank()) {
                val f = File(explicitTokenizerPath)
                if (f.exists() && f.isFile) return f
            }
            val dir = modelFile.parentFile ?: return null
            val stem = modelFile.nameWithoutExtension
            val candidates = listOf(
                File(dir, "$stem.sentencepiece.model"),
                File(dir, "$stem.tokenizer.model"),
                File(dir, "sentencepiece.model"),
                File(dir, "tokenizer.model"),
            )
            return candidates.firstOrNull { it.exists() && it.isFile }
        }
    }
}
