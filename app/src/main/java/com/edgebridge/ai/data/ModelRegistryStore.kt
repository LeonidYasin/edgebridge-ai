package com.edgebridge.ai.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.edgebridge.ai.core.BackendCoordinator
import com.edgebridge.ai.core.EngineType
import com.edgebridge.ai.core.ModelFormat
import com.edgebridge.ai.core.ModelRuntimeSettings
import com.edgebridge.ai.core.RegisteredModel
import com.edgebridge.ai.engine.tflite.LiteRtTfliteBackend
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class PersistedModelList(
    val models: List<RegisteredModel> = emptyList(),
)

class ModelRegistryStore(
    private val context: Context,
    private val coordinator: BackendCoordinator,
) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }
    private val mutex = Mutex()
    private val registryFile = File(context.filesDir, "edgebridge_models.json")
    val modelsDir = File(context.filesDir, "models").apply { mkdirs() }

    private val _models = MutableStateFlow<List<RegisteredModel>>(emptyList())
    val models: StateFlow<List<RegisteredModel>> = _models.asStateFlow()

    suspend fun loadRegistry() {
        mutex.withLock {
            val loaded = withContext(Dispatchers.IO) {
                if (!registryFile.exists()) return@withContext emptyList()
                runCatching {
                    val decoded = json.decodeFromString<PersistedModelList>(registryFile.readText())
                    decoded.models.filter { File(it.filePath).exists() }
                }.getOrDefault(emptyList())
            }
            _models.value = loaded
        }
    }

    suspend fun importFromUri(uri: Uri): RegisteredModel = withContext(Dispatchers.IO) {
        val displayFileName = resolveDisplayName(uri) ?: "model-${System.currentTimeMillis()}.litertlm"
        val format = ModelFormat.fromFileName(displayFileName)
        require(format != ModelFormat.UNKNOWN) {
            "Unsupported model file extension: $displayFileName. Expected .litertlm, .task, .tflite, or .gguf"
        }
        val safeFileName = displayFileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val destFile = uniqueDestinationFile(safeFileName)

        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(destFile).use { output ->
                input.copyTo(output, bufferSize = 256 * 1024)
            }
        } ?: error("Unable to open selected file URI: $uri")

        registerLocalFile(file = destFile, sourceRepo = null)
    }

    suspend fun attachTokenizerFromUri(modelId: String, uri: Uri): RegisteredModel = withContext(Dispatchers.IO) {
        val existing = _models.value.firstOrNull { it.id == modelId }
            ?: error("Model '$modelId' not found")
        val modelFile = File(existing.filePath)
        val tokDest = File(modelsDir, "${modelFile.nameWithoutExtension}.sentencepiece.model")
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tokDest).use { output ->
                input.copyTo(output, bufferSize = 64 * 1024)
            }
        } ?: error("Unable to read tokenizer file URI: $uri")

        val caps = coordinator.inspectModel(existing.engineType, existing.filePath)
        mutex.withLock {
            val updated = _models.value.map { m ->
                if (m.id == modelId) m.copy(tokenizerPath = tokDest.absolutePath, capabilities = caps) else m
            }
            _models.value = updated
            persistLocked(updated)
            updated.first { it.id == modelId }
        }
    }

    suspend fun registerLocalFile(
        file: File,
        sourceRepo: String?,
        displayNameOverride: String? = null,
    ): RegisteredModel {
        val format = ModelFormat.fromFileName(file.name)
        val engineType = when (format) {
            ModelFormat.LITERTLM -> EngineType.LITERT_LM
            ModelFormat.TFLITE -> EngineType.LITERT_TFLITE
            ModelFormat.GGUF -> EngineType.LLAMA_CPP
            ModelFormat.UNKNOWN -> error("Unsupported model format: ${file.name}")
        }
        val companionTokenizer = if (format == ModelFormat.TFLITE) {
            LiteRtTfliteBackend.findCompanionTokenizer(file, null)?.absolutePath
        } else {
            null
        }
        val capabilities = coordinator.inspectModel(engineType, file.absolutePath)
        val baseId = file.nameWithoutExtension
            .lowercase()
            .replace(Regex("[^a-z0-9._-]+"), "-")
            .trim('-')
            .ifBlank { "local-model" }

        return mutex.withLock {
            val uniqueId = makeUniqueId(baseId, file.absolutePath)
            val model = RegisteredModel(
                id = uniqueId,
                displayName = displayNameOverride ?: file.nameWithoutExtension,
                filePath = file.absolutePath,
                format = format,
                engineType = engineType,
                fileSizeBytes = file.length(),
                sourceRepo = sourceRepo,
                tokenizerPath = companionTokenizer,
                capabilities = capabilities,
            )
            val updated = _models.value.filterNot { it.filePath == file.absolutePath } + model
            _models.value = updated
            persistLocked(updated)
            model
        }
    }

    suspend fun updateRuntimeSettings(modelId: String, settings: ModelRuntimeSettings) {
        mutex.withLock {
            val updated = _models.value.map { model ->
                if (model.id == modelId) model.copy(runtimeSettings = settings) else model
            }
            _models.value = updated
            persistLocked(updated)
        }
    }

    suspend fun reinspectModel(modelId: String) {
        val existing = _models.value.firstOrNull { it.id == modelId } ?: return
        val caps = coordinator.inspectModel(existing.engineType, existing.filePath)
        mutex.withLock {
            val updated = _models.value.map { model ->
                if (model.id == modelId) model.copy(capabilities = caps) else model
            }
            _models.value = updated
            persistLocked(updated)
        }
    }

    suspend fun removeModel(modelId: String, deleteFile: Boolean = true) {
        if (coordinator.state.value.loadedModelId == modelId) {
            coordinator.unloadAll()
        }
        mutex.withLock {
            val target = _models.value.firstOrNull { it.id == modelId }
            val updated = _models.value.filterNot { it.id == modelId }
            _models.value = updated
            persistLocked(updated)
            if (deleteFile && target != null) {
                withContext(Dispatchers.IO) {
                    val file = File(target.filePath)
                    if (file.exists() && file.absolutePath.startsWith(modelsDir.absolutePath)) {
                        file.delete()
                    }
                }
            }
        }
    }

    fun findModel(query: String): RegisteredModel? {
        val list = _models.value
        return list.firstOrNull { it.id.equals(query, ignoreCase = true) }
            ?: list.firstOrNull { it.displayName.equals(query, ignoreCase = true) }
    }

    private suspend fun persistLocked(models: List<RegisteredModel>) = withContext(Dispatchers.IO) {
        registryFile.writeText(json.encodeToString(PersistedModelList(models)))
    }

    private fun makeUniqueId(baseId: String, filePath: String): String {
        val existing = _models.value.filterNot { it.filePath == filePath }.map { it.id }.toSet()
        if (baseId !in existing) return baseId
        var idx = 2
        while ("$baseId-$idx" in existing) idx++
        return "$baseId-$idx"
    }

    private fun uniqueDestinationFile(fileName: String): File {
        var candidate = File(modelsDir, fileName)
        if (!candidate.exists()) return candidate
        val stem = fileName.substringBeforeLast('.')
        val ext = fileName.substringAfterLast('.', "")
        var idx = 2
        while (candidate.exists()) {
            val name = if (ext.isNotEmpty()) "$stem-$idx.$ext" else "$stem-$idx"
            candidate = File(modelsDir, name)
            idx++
        }
        return candidate
    }

    private fun resolveDisplayName(uri: Uri): String? {
        if (uri.scheme == "content") {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) return cursor.getString(idx)
                    }
                }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }
}
