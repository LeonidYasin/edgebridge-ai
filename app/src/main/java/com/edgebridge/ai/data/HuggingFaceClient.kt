package com.edgebridge.ai.data

import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

@Serializable
data class HfModelSummary(
    val id: String,
    val author: String? = null,
    val downloads: Long = 0,
    val likes: Long = 0,
    val tags: List<String> = emptyList(),
)

@Serializable
data class HfSiblingFile(
    val rfilename: String,
    val size: Long? = null,
) {
    fun downloadUrl(repoId: String): String =
        "https://huggingface.co/$repoId/resolve/main/$rfilename"

    fun isSupportedModelFile(): Boolean {
        val lower = rfilename.lowercase()
        return lower.endsWith(".litertlm") ||
            lower.endsWith(".task") ||
            lower.endsWith(".tflite") ||
            lower.endsWith(".gguf")
    }

    fun isTokenizerFile(): Boolean {
        val lower = rfilename.lowercase().substringAfterLast('/')
        return lower == "sentencepiece.model" || lower == "tokenizer.model" || lower.endsWith(".spiece.model")
    }
}

data class HfRepoFilesResult(
    val modelFiles: List<HfSiblingFile>,
    val companionTokenizer: HfSiblingFile? = null,
)

@Serializable
private data class HfModelDetailResponse(
    val id: String,
    val siblings: List<HfSiblingFile> = emptyList(),
)

class HuggingFaceClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .retryOnConnectionFailure(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build(),
) {
    private val json = Json { ignoreUnknownKeys = true }

    private fun executeGet(url: String, token: String): String {
        val reqBuilder = Request.Builder().url(url).get()
        if (token.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer ${token.trim()}")
        }
        return try {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("Hugging Face API HTTP ${resp.code}: ${body.take(200)}")
                }
                body
            }
        } catch (t: Throwable) {
            httpClient.connectionPool.evictAll()
            throw t
        }
    }

    suspend fun searchModels(
        query: String,
        author: String? = null,
        token: String = "",
        limit: Int = 25,
    ): List<HfModelSummary> = withContext(Dispatchers.IO) {
        val params = buildList {
            if (query.isNotBlank()) add("search=${URLEncoder.encode(query.trim(), "UTF-8")}")
            if (!author.isNullOrBlank()) add("author=${URLEncoder.encode(author.trim(), "UTF-8")}")
            add("sort=downloads")
            add("direction=-1")
            add("limit=$limit")
        }.joinToString("&")

        val body = executeGet("https://huggingface.co/api/models?$params", token)
        json.decodeFromString<List<HfModelSummary>>(body)
    }

    suspend fun listRepoModelFiles(
        repoId: String,
        token: String = "",
    ): HfRepoFilesResult = withContext(Dispatchers.IO) {
        val cleanRepo = repoId.trim().trim('/')
        val body = executeGet("https://huggingface.co/api/models/$cleanRepo?blobs=true", token)
        val detail = json.decodeFromString<HfModelDetailResponse>(body)
        val modelFiles = detail.siblings.filter { it.isSupportedModelFile() }
        val tokenizer = detail.siblings.firstOrNull { it.isTokenizerFile() }
        HfRepoFilesResult(modelFiles = modelFiles, companionTokenizer = tokenizer)
    }
}
