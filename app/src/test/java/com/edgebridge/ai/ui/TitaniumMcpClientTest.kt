package com.edgebridge.ai.ui

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import java.net.ServerSocket
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TitaniumMcpClientTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `reads health checks auth and executes MCP tools with context cap`() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        var capturedMaxChars = -1
        val server = embeddedServer(CIO, port = port, host = "127.0.0.1") {
            routing {
                get("/") {
                    call.respondText(
                        """{"status":"bridge_ready","stats":{"poll_count":4,"extension_version":"3.5","last_page":{"url":"https://example.com","title":"Example"}}}""",
                        ContentType.Application.Json,
                    )
                }
                post("/mcp") {
                    val auth = call.request.headers[HttpHeaders.Authorization]
                    if (auth != "Bearer test-secret-token") {
                        call.respondText("""{"error":"unauthorized"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized)
                        return@post
                    }
                    val rpc = json.parseToJsonElement(call.receiveText()).jsonObject
                    val id = rpc["id"]?.jsonPrimitive?.int ?: 1
                    val method = rpc["method"]?.jsonPrimitive?.content.orEmpty()
                    val responseJson = when (method) {
                        "tools/list" -> """{"jsonrpc":"2.0","id":$id,"result":{"tools":[{"name":"titanium_snapshot","description":"Read page","inputSchema":{"type":"object","properties":{}}}]}}"""
                        "tools/call" -> {
                            val params = rpc["params"]!!.jsonObject
                            val toolName = params["name"]?.jsonPrimitive?.content.orEmpty()
                            val args = params["arguments"]!!.jsonObject
                            capturedMaxChars = args["maxChars"]?.jsonPrimitive?.int ?: -1
                            if (toolName == "titanium_navigate") {
                                """{"jsonrpc":"2.0","id":$id,"result":{"content":[{"type":"text","text":"{\"commandId\":\"c1\",\"result\":{\"page\":{\"url\":\"https://example.org\",\"title\":\"Example Org\"},\"data\":{\"url\":\"https://example.org\",\"title\":\"Example Org\",\"page_text\":\"Clean body text\"}}}"}],"isError":false}}"""
                            } else {
                                val huge = "X".repeat(8000)
                                """{"jsonrpc":"2.0","id":$id,"result":{"content":[{"type":"text","text":"$huge"}],"isError":false}}"""
                            }
                        }
                        else -> """{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"Not found"}}"""
                    }
                    call.respondText(responseJson, ContentType.Application.Json)
                }
            }
        }.start(wait = false)

        try {
            val client = TitaniumMcpClient()
            val health = client.checkHealth("http://127.0.0.1:$port")
            assertTrue(health.reachable)
            assertEquals(4, health.pollCount)
            assertEquals("3.5", health.extensionVersion)
            assertEquals("https://example.com", health.lastPageUrl)

            val tools = client.listTools("http://127.0.0.1:$port", "test-secret-token")
            assertEquals(1, tools.size)
            assertEquals("titanium_snapshot", tools[0].name)

            val output = client.callTool(
                baseUrl = "http://127.0.0.1:$port",
                bearerToken = "test-secret-token",
                toolName = "titanium_snapshot",
                arguments = buildJsonObject { put("maxChars", JsonPrimitive(40000)) },
                maxOutputChars = 4800,
            )
            assertEquals(4800, capturedMaxChars)
            assertTrue(output.contains("truncated"))
            assertTrue(output.length < 5000)

            // Verify result.data unwrapping for titanium_navigate
            val navOut = client.callTool(
                baseUrl = "http://127.0.0.1:$port",
                bearerToken = "test-secret-token",
                toolName = "titanium_navigate",
                arguments = buildJsonObject { put("url", JsonPrimitive("https://example.org")) },
                maxOutputChars = 4200,
            )
            val navJson = json.parseToJsonElement(navOut).jsonObject
            assertEquals("https://example.org", navJson["url"]?.jsonPrimitive?.content)
            assertEquals("Example Org", navJson["title"]?.jsonPrimitive?.content)
            assertEquals("Clean body text", navJson["text"]?.jsonPrimitive?.content)
        } finally {
            server.stop(100, 500)
        }
    }
}
