package com.edgebridge.ai.data

import com.edgebridge.ai.core.ModelFormat

enum class RecommendedRole(val label: String) {
    LLM("Чат / Агент (LLM)"),
    EMBEDDING("Эмбеддинги / RAG"),
}

data class RecommendedModelSpec(
    val id: String,
    val title: String,
    val role: RecommendedRole,
    val repoId: String,
    val fileName: String,
    val companionTokenizerFile: String? = null,
    val format: ModelFormat,
    val approxSizeMb: Int,
    val isPrimaryRecommendation: Boolean,
    val requiresHfToken: Boolean = false,
    val badge: String,
    val summary: String,
) {
    fun downloadUrl(): String = "https://huggingface.co/$repoId/resolve/main/$fileName"

    fun companionDownloadUrl(): String? =
        companionTokenizerFile?.let { "https://huggingface.co/$repoId/resolve/main/$it" }

    fun matchesInstalledFile(installedFilePath: String, sourceRepo: String?): Boolean {
        val cleanName = installedFilePath.substringAfterLast('/')
        return cleanName.equals(fileName, ignoreCase = true) ||
            (sourceRepo != null && sourceRepo.equals(repoId, ignoreCase = true) && cleanName.startsWith(fileName.substringBeforeLast('.'), ignoreCase = true))
    }
}

/**
 * Grounded catalog of Hugging Face models tuned for ARM64 Android (MediaTek Helio G99 / 11 GB RAM),
 * prioritizing open `.litertlm` bundles for GPU/CPU while also offering `.tflite` embedding support.
 */
object RecommendedModelsCatalog {
    val entries: List<RecommendedModelSpec> = listOf(
        RecommendedModelSpec(
            id = "rec-gemma4-e2b-gpu",
            title = "Gemma 4 E2B (GPU, .litertlm)",
            role = RecommendedRole.LLM,
            repoId = "litert-community/gemma-4-E2B-it-litert-lm",
            fileName = "gemma-4-E2B-it-gpu.litertlm",
            format = ModelFormat.LITERTLM,
            approxSizeMb = 2232,
            isPrimaryRecommendation = true,
            requiresHfToken = false,
            badge = "Оптимальная LLM",
            summary = "Лучший баланс скорости и качества для этого устройства (OpenCL GPU, 8K контекст, Vision + Audio + Tools + Thinking, открыта без токена).",
        ),
        RecommendedModelSpec(
            id = "rec-embeddinggemma-2-270m",
            title = "EmbeddingGemma 2 Text 270M (.litertlm)",
            role = RecommendedRole.EMBEDDING,
            repoId = "litert-community/embeddinggemma-2-text-270m-litert-lm",
            fileName = "embeddinggemma-2-text-270m.litertlm",
            format = ModelFormat.LITERTLM,
            approxSizeMb = 157,
            isPrimaryRecommendation = true,
            requiresHfToken = false,
            badge = "Оптимальный Embedding",
            summary = "1 компактный .litertlm файл со встроенным токенизатором. Работает в памяти одновременно с Gemma 4.",
        ),
        RecommendedModelSpec(
            id = "rec-gemma4-e4b-gpu",
            title = "Gemma 4 E4B (GPU, .litertlm)",
            role = RecommendedRole.LLM,
            repoId = "litert-community/gemma-4-E4B-it-litert-lm",
            fileName = "gemma-4-E4B-it-gpu.litertlm",
            format = ModelFormat.LITERTLM,
            approxSizeMb = 3158,
            isPrimaryRecommendation = false,
            requiresHfToken = false,
            badge = "Макс. качество",
            summary = "Старшая мультимодальная Gemma 4 (GPU, ~3.1 ГБ, медленнее на Helio G99, но точнее в сложных задачах).",
        ),
        RecommendedModelSpec(
            id = "rec-embeddinggemma-2-740m",
            title = "EmbeddingGemma 2 740M (.litertlm)",
            role = RecommendedRole.EMBEDDING,
            repoId = "litert-community/embeddinggemma-2-740m-litert-lm",
            fileName = "embeddinggemma-2-740m.litertlm",
            format = ModelFormat.LITERTLM,
            approxSizeMb = 462,
            isPrimaryRecommendation = false,
            requiresHfToken = false,
            badge = "Мультимодальный Embedding",
            summary = "Крупный .litertlm эмбеддер с поддержкой текста и изображений (~462 МБ, открытая загрузка).",
        ),
        RecommendedModelSpec(
            id = "rec-embeddinggemma-300m-tflite",
            title = "EmbeddingGemma 300M (.tflite)",
            role = RecommendedRole.EMBEDDING,
            repoId = "litert-community/embeddinggemma-300m",
            fileName = "embeddinggemma-300M_seq1024_mixed-precision.tflite",
            companionTokenizerFile = "sentencepiece.model",
            format = ModelFormat.TFLITE,
            approxSizeMb = 179,
            isPrimaryRecommendation = false,
            requiresHfToken = true,
            badge = "TFLite формат",
            summary = "Классическая .tflite модель (+ sentencepiece.model скачается автоматически). Требует HF Token и принятия лицензии Google.",
        ),
    )
}
