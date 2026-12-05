package com.edgebridge.ai.data

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.header
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.utils.io.writeFully
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelDownloadManagerTest {

    private fun createWritableTempDir(prefix: String): File {
        val sysTmp = File(System.getProperty("java.io.tmpdir") ?: "/tmp")
        val root = if (sysTmp.exists() && sysTmp.canWrite()) {
            sysTmp
        } else {
            File("build/test-tmp").apply { mkdirs() }
        }
        return Files.createTempDirectory(root.toPath(), prefix).toFile()
    }

    @Test
    fun `resumes interrupted download via HTTP Range after connection drop`() = runBlocking {
        val tempDir = createWritableTempDir("edgebridge-dl-test")
        try {
            val payload = ByteArray(256 * 1024) { idx -> (idx % 251).toByte() }
            val requestCounter = AtomicInteger(0)
            val port = ServerSocket(0).use { it.localPort }

            val server = embeddedServer(CIO, port = port, host = "127.0.0.1") {
                routing {
                    get("/model.litertlm") {
                        val attempt = requestCounter.incrementAndGet()
                        val rangeHeader = call.request.headers[HttpHeaders.Range]
                        if (attempt == 1) {
                            // First attempt: claim full length, send only 64 KiB, then drop socket abruptly.
                            call.response.header(HttpHeaders.ContentLength, payload.size.toString())
                            call.respondBytesWriter(status = HttpStatusCode.OK) {
                                writeFully(payload, 0, 64 * 1024)
                                flush()
                                throw RuntimeException("Simulated Wi-Fi switch drop")
                            }
                        } else {
                            val offset = rangeHeader
                                ?.removePrefix("bytes=")
                                ?.substringBefore('-')
                                ?.toIntOrNull()
                                ?: 0
                            val remaining = payload.size - offset
                            call.response.header(HttpHeaders.ContentLength, remaining.toString())
                            call.response.header(
                                HttpHeaders.ContentRange,
                                "bytes $offset-${payload.size - 1}/${payload.size}",
                            )
                            call.respondBytesWriter(status = HttpStatusCode.PartialContent) {
                                writeFully(payload, offset, payload.size)
                                flush()
                            }
                        }
                    }
                }
            }.start(wait = false)

            try {
                var registeredFile: File? = null
                val manager = ModelDownloadManager(
                    modelsDir = tempDir,
                    onModelReady = { file, _ -> registeredFile = file },
                )

                val dlId = manager.startDownload(
                    url = "http://127.0.0.1:$port/model.litertlm",
                    fileName = "model.litertlm",
                    sourceRepo = "test/repo",
                )

                val deadline = System.currentTimeMillis() + 15_000L
                while (System.currentTimeMillis() < deadline) {
                    val state = manager.downloads.value.firstOrNull { it.id == dlId }
                    if (state?.phase == DownloadPhase.COMPLETED || state?.phase == DownloadPhase.FAILED) {
                        break
                    }
                    delay(100L)
                }

                val finalState = manager.downloads.value.first { it.id == dlId }
                assertEquals(DownloadPhase.COMPLETED, finalState.phase)
                assertTrue(requestCounter.get() >= 2)
                assertArrayEquals(payload, registeredFile!!.readBytes())
            } finally {
                server.stop(100, 500)
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `restarting download replaces previous entry cleanly without duplicating`() = runBlocking {
        val tempDir = createWritableTempDir("edgebridge-dl-restart")
        try {
            val payload = ByteArray(64 * 1024) { 7 }
            val port = ServerSocket(0).use { it.localPort }

            val server = embeddedServer(CIO, port = port, host = "127.0.0.1") {
                routing {
                    get("/gemma4.litertlm") {
                        call.response.header(HttpHeaders.ContentLength, payload.size.toString())
                        call.respondBytesWriter(status = HttpStatusCode.OK) {
                            writeFully(payload)
                            flush()
                        }
                    }
                }
            }.start(wait = false)

            try {
                val manager = ModelDownloadManager(
                    modelsDir = tempDir,
                    onModelReady = { _, _ -> },
                )
                val id1 = manager.startDownload("http://127.0.0.1:$port/gemma4.litertlm", "gemma4.litertlm", null)
                manager.cancel(id1)
                manager.retry(id1)

                val deadline = System.currentTimeMillis() + 10_000L
                while (System.currentTimeMillis() < deadline) {
                    val state = manager.downloads.value.firstOrNull { it.id == id1 }
                    if (state?.phase == DownloadPhase.COMPLETED || state?.phase == DownloadPhase.FAILED) break
                    delay(100L)
                }

                assertEquals(1, manager.downloads.value.count { it.fileName == "gemma4.litertlm" })
                assertEquals(DownloadPhase.COMPLETED, manager.downloads.value.first { it.id == id1 }.phase)
            } finally {
                server.stop(100, 500)
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
