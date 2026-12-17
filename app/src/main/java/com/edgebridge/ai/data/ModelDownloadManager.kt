package com.edgebridge.ai.data

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

enum class DownloadPhase {
    DOWNLOADING,
    INSPECTING,
    COMPLETED,
    FAILED,
    CANCELLED,
}

data class ActiveDownloadState(
    val id: String,
    val url: String,
    val fileName: String,
    val sourceRepo: String?,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val phase: DownloadPhase,
    val errorMessage: String? = null,
    val attempt: Int = 1,
    val companionUrl: String? = null,
    val companionFileName: String? = null,
) {
    val progressFraction: Float?
        get() = if (totalBytes > 0L) (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else null
}

class ModelDownloadManager(
    private val modelsDir: File,
    private val onModelReady: suspend (File, String?) -> Unit,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build(),
) {
    constructor(
        context: Context,
        registryStore: ModelRegistryStore,
    ) : this(
        modelsDir = registryStore.modelsDir,
        onModelReady = { file, sourceRepo ->
            registryStore.registerLocalFile(file = file, sourceRepo = sourceRepo)
        },
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val activeCalls = ConcurrentHashMap<String, Call>()
    private val activePartLocks = ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()

    private val _downloads = MutableStateFlow<List<ActiveDownloadState>>(emptyList())
    val downloads: StateFlow<List<ActiveDownloadState>> = _downloads.asStateFlow()

    fun startDownload(
        url: String,
        fileName: String,
        sourceRepo: String?,
        bearerToken: String = "",
        companionUrl: String? = null,
        companionFileName: String? = null,
    ): String {
        val safeName = sanitizeFileName(fileName)
        // Cancel any previous in-flight download targeting the exact same file so sockets & partFile are released.
        val previousSameFile = _downloads.value.filter { it.fileName == safeName }
        for (prev in previousSameFile) {
            activeCalls.remove(prev.id)?.cancel()
            jobs.remove(prev.id)?.cancel()
        }
        // Evict stale sockets (critical after Wi-Fi / cellular network switches).
        httpClient.connectionPool.evictAll()

        val downloadId = previousSameFile.firstOrNull()?.id ?: UUID.randomUUID().toString()
        modelsDir.mkdirs()
        val partFile = File(modelsDir, "$safeName.part")
        val targetFile = File(modelsDir, safeName)
        val existingBytes = if (partFile.exists()) partFile.length() else 0L

        upsert(
            ActiveDownloadState(
                id = downloadId,
                url = url.trim(),
                fileName = safeName,
                sourceRepo = sourceRepo,
                bytesDownloaded = existingBytes,
                totalBytes = -1L,
                phase = DownloadPhase.DOWNLOADING,
                errorMessage = null,
                attempt = 1,
                companionUrl = companionUrl?.trim()?.takeIf { it.isNotEmpty() },
                companionFileName = companionFileName,
            )
        )

        val fileMutex = activePartLocks.getOrPut(safeName) { kotlinx.coroutines.sync.Mutex() }

        val job = scope.launch {
            fileMutex.lock()
            try {
                executeWithAutoResume(
                    downloadId = downloadId,
                    url = url.trim(),
                    sourceRepo = sourceRepo,
                    bearerToken = bearerToken.trim(),
                    partFile = partFile,
                    targetFile = targetFile,
                    companionUrl = companionUrl?.trim()?.takeIf { it.isNotEmpty() },
                    companionFileName = companionFileName,
                )
            } finally {
                activeCalls.remove(downloadId)
                jobs.remove(downloadId)
                fileMutex.unlock()
            }
        }
        jobs[downloadId] = job
        return downloadId
    }

    fun retry(downloadId: String, bearerToken: String = "") {
        val existing = _downloads.value.firstOrNull { it.id == downloadId } ?: return
        startDownload(
            url = existing.url,
            fileName = existing.fileName,
            sourceRepo = existing.sourceRepo,
            bearerToken = bearerToken,
            companionUrl = existing.companionUrl,
            companionFileName = existing.companionFileName,
        )
    }

    fun cancel(downloadId: String) {
        activeCalls.remove(downloadId)?.cancel()
        jobs.remove(downloadId)?.cancel()
        updateState(downloadId) {
            it.copy(phase = DownloadPhase.CANCELLED, errorMessage = null)
        }
    }

    fun dismiss(downloadId: String, deletePartialFile: Boolean = true) {
        val target = _downloads.value.firstOrNull { it.id == downloadId }
        activeCalls.remove(downloadId)?.cancel()
        jobs.remove(downloadId)?.cancel()
        _downloads.value = _downloads.value.filterNot { it.id == downloadId }
        if (deletePartialFile && target != null) {
            File(modelsDir, "${target.fileName}.part").delete()
        }
    }

    private suspend fun executeWithAutoResume(
        downloadId: String,
        url: String,
        sourceRepo: String?,
        bearerToken: String,
        partFile: File,
        targetFile: File,
        companionUrl: String? = null,
        companionFileName: String? = null,
    ) {
        val maxAttempts = 4
        var lastError: Throwable? = null

        for (attempt in 1..maxAttempts) {
            if (!currentCoroutineContext().isActive) {
                updateState(downloadId) { it.copy(phase = DownloadPhase.CANCELLED) }
                return
            }

            updateState(downloadId) {
                it.copy(
                    phase = DownloadPhase.DOWNLOADING,
                    attempt = attempt,
                    errorMessage = if (attempt > 1) "Переподключение (попытка $attempt/$maxAttempts)…" else null,
                )
            }

            try {
                downloadOnce(
                    downloadId = downloadId,
                    url = url,
                    bearerToken = bearerToken,
                    partFile = partFile,
                )
                if (!currentCoroutineContext().isActive) {
                    updateState(downloadId) { it.copy(phase = DownloadPhase.CANCELLED) }
                    return
                }

                if (targetFile.exists()) targetFile.delete()
                if (!partFile.renameTo(targetFile)) {
                    partFile.copyTo(targetFile, overwrite = true)
                    partFile.delete()
                }

                if (companionUrl != null) {
                    val tokName = companionFileName?.let(::sanitizeFileName)
                        ?: "${targetFile.nameWithoutExtension}.sentencepiece.model"
                    val tokPart = File(modelsDir, "$tokName.part")
                    val tokTarget = File(modelsDir, tokName)
                    runCatching {
                        downloadOnce(
                            downloadId = downloadId,
                            url = companionUrl,
                            bearerToken = bearerToken,
                            partFile = tokPart,
                        )
                        if (tokTarget.exists()) tokTarget.delete()
                        if (!tokPart.renameTo(tokTarget)) {
                            tokPart.copyTo(tokTarget, overwrite = true)
                            tokPart.delete()
                        }
                    }
                }

                updateState(downloadId) {
                    it.copy(
                        bytesDownloaded = targetFile.length(),
                        totalBytes = targetFile.length(),
                        phase = DownloadPhase.INSPECTING,
                        errorMessage = null,
                    )
                }

                onModelReady(targetFile, sourceRepo)

                updateState(downloadId) {
                    it.copy(phase = DownloadPhase.COMPLETED, errorMessage = null)
                }
                return
            } catch (ce: CancellationException) {
                updateState(downloadId) { it.copy(phase = DownloadPhase.CANCELLED, errorMessage = null) }
                return
            } catch (io: IOException) {
                lastError = io
                if (!currentCoroutineContext().isActive) {
                    updateState(downloadId) { it.copy(phase = DownloadPhase.CANCELLED, errorMessage = null) }
                    return
                }
                httpClient.connectionPool.evictAll()
                if (attempt < maxAttempts) {
                    delay(1500L * attempt)
                }
            } catch (t: Throwable) {
                lastError = t
                break
            }
        }

        // Keep partFile intact on failure so user can resume without losing downloaded MBs!
        updateState(downloadId) {
            it.copy(
                phase = DownloadPhase.FAILED,
                errorMessage = lastError?.message ?: "Ошибка загрузки",
            )
        }
    }

    private suspend fun downloadOnce(
        downloadId: String,
        url: String,
        bearerToken: String,
        partFile: File,
    ) {
        val resumeOffset = if (partFile.exists()) partFile.length() else 0L
        val reqBuilder = Request.Builder().url(url).get()
        if (bearerToken.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer $bearerToken")
        }
        if (resumeOffset > 0L) {
            reqBuilder.header("Range", "bytes=$resumeOffset-")
        }

        val call = httpClient.newCall(reqBuilder.build())
        activeCalls[downloadId] = call

        call.execute().use { resp ->
            if (resp.code == 416 && resumeOffset > 0L) {
                // Local .part size exceeds or mismatches remote file — reset and restart cleanly.
                partFile.delete()
                throw IOException("Range mismatch (HTTP 416); restarting from 0 bytes")
            }

            if (!resp.isSuccessful) {
                val hint = if (resp.code == 401 || resp.code == 403) {
                    " (HTTP ${resp.code}: укажите Hugging Face Token в разделе «Сервер» для gated-моделей)"
                } else {
                    " (HTTP ${resp.code})"
                }
                error("Ошибка загрузки$hint")
            }

            val isPartial = resp.code == 206 && resumeOffset > 0L
            val body = resp.body ?: error("Пустой ответ сервера")
            val contentLength = body.contentLength()
            val totalBytes = if (isPartial && contentLength > 0L) {
                resumeOffset + contentLength
            } else {
                contentLength
            }
            var downloaded = if (isPartial) resumeOffset else 0L
            var lastEmit = 0L
            val buf = ByteArray(128 * 1024)

            updateState(downloadId) {
                it.copy(bytesDownloaded = downloaded, totalBytes = totalBytes, errorMessage = null)
            }

            body.byteStream().use { input ->
                FileOutputStream(partFile, isPartial).use { output ->
                    while (true) {
                        if (call.isCanceled() || !currentCoroutineContext().isActive) {
                            throw CancellationException("Cancelled by user")
                        }
                        val read = input.read(buf)
                        if (read < 0) break
                        if (read == 0) continue
                        output.write(buf, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 200L) {
                            lastEmit = now
                            updateState(downloadId) {
                                it.copy(bytesDownloaded = downloaded, totalBytes = totalBytes)
                            }
                        }
                    }
                    output.flush()
                }
            }

            if (totalBytes > 0L && downloaded < totalBytes) {
                throw IOException("Соединение оборвалось ($downloaded / $totalBytes байт)")
            }
        }
    }

    private fun sanitizeFileName(fileName: String): String =
        fileName.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")

    @Synchronized
    private fun upsert(state: ActiveDownloadState) {
        _downloads.value = listOf(state) + _downloads.value.filterNot { it.id == state.id }
    }

    @Synchronized
    private fun updateState(id: String, transform: (ActiveDownloadState) -> ActiveDownloadState) {
        _downloads.value = _downloads.value.map { if (it.id == id) transform(it) else it }
    }
}
