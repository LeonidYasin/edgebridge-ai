package com.edgebridge.ai.data

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
data class SavedDownloadResult(
    val ok: Boolean,
    val fileName: String,
    val relativePath: String,
    val bytesWritten: Int,
    val uri: String? = null,
    val error: String? = null,
)

/**
 * Exports clean `.txt`, `.md`, `.json`, or `.csv` artifacts to Android's shared `Download/EdgeBridgeAI/` folder.
 * Uses MediaStore Downloads on Android 10+ (requires zero storage permissions).
 */
class DownloadsExporter(
    private val context: Context?,
) {
    suspend fun saveTextToDownloads(rawFileName: String, content: String): SavedDownloadResult =
        withContext(Dispatchers.IO) {
            val safeName = sanitizeFileName(rawFileName)
            val bytes = content.toByteArray(StandardCharsets.UTF_8)
            val ctx = context
                ?: return@withContext SavedDownloadResult(
                    ok = false,
                    fileName = safeName,
                    relativePath = "Download/EdgeBridgeAI/$safeName",
                    bytesWritten = 0,
                    error = "Android context unavailable",
                )

            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val mime = mimeTypeFor(safeName)
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                        put(MediaStore.Downloads.MIME_TYPE, mime)
                        put(
                            MediaStore.Downloads.RELATIVE_PATH,
                            "${Environment.DIRECTORY_DOWNLOADS}/EdgeBridgeAI",
                        )
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val resolver = ctx.contentResolver
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: error("MediaStore insert returned null")
                    resolver.openOutputStream(uri)?.use { out ->
                        out.write(bytes)
                        out.flush()
                    } ?: error("Cannot open output stream for $uri")
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)

                    SavedDownloadResult(
                        ok = true,
                        fileName = safeName,
                        relativePath = "Download/EdgeBridgeAI/$safeName",
                        bytesWritten = bytes.size,
                        uri = uri.toString(),
                    )
                } else {
                    @Suppress("DEPRECATION")
                    val dir = File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                        "EdgeBridgeAI",
                    )
                    dir.mkdirs()
                    val outFile = File(dir, safeName)
                    outFile.writeBytes(bytes)
                    SavedDownloadResult(
                        ok = true,
                        fileName = safeName,
                        relativePath = outFile.absolutePath,
                        bytesWritten = bytes.size,
                        uri = outFile.toURI().toString(),
                    )
                }
            }.getOrElse { err ->
                SavedDownloadResult(
                    ok = false,
                    fileName = safeName,
                    relativePath = "Download/EdgeBridgeAI/$safeName",
                    bytesWritten = 0,
                    error = err.message ?: "Failed to save file",
                )
            }
        }

    companion object {
        private val ALLOWED_EXTENSIONS = setOf("txt", "md", "json", "csv")

        fun sanitizeFileName(raw: String): String {
            val base = raw.trim()
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .replace(Regex("[^a-zA-Zа-яА-ЯёЁ0-9._ -]+"), "_")
                .trim(' ', '.', '_')
                .ifBlank { "edgebridge-note-${System.currentTimeMillis()}.md" }
            val ext = base.substringAfterLast('.', "").lowercase()
            return if (ext in ALLOWED_EXTENSIONS) {
                base.take(110)
            } else {
                "${base.take(100)}.md"
            }
        }

        fun mimeTypeFor(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
            "md" -> "text/markdown"
            "json" -> "application/json"
            "csv" -> "text/csv"
            else -> "text/plain"
        }
    }
}
