package com.edgebridge.ai.ui

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import java.net.ServerSocket
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaygroundToolExecutorTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `exposes only fetch_webpage for web tools with search engine instructions`() {
        val executor = PlaygroundToolExecutor(context = null)
        val webOnly = executor.buildOpenAiToolSchemas(enableDeviceTools = false, enableWebTools = true)
        assertEquals(1, webOnly.size)
        val fn = webOnly[0].jsonObject["function"]!!.jsonObject
        assertEquals("fetch_webpage", fn["name"]!!.jsonPrimitive.content)
        val desc = fn["description"]!!.jsonPrimitive.content
        assertTrue(desc.contains("lite.duckduckgo.com/lite"))
        assertTrue(desc.contains("news.google.com/rss/search"))
    }

    @Test
    fun `extracts DuckDuckGo Lite links and snippets cleanly`() {
        val executor = PlaygroundToolExecutor(context = null)
        val html = """
            <html><body>
            <select><option>Russia</option></select>
            <table>
              <tr><td><a rel="nofollow" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fcbr.ru%2Fcurrency_base%2Fdaily%2F&rut=abc" class='result-link'>Официальные курсы валют</a></td></tr>
              <tr><td class='result-snippet'>ЦБ РФ установил курс доллара <b>95.12</b> руб.</td></tr>
            </table>
            </body></html>
        """.trimIndent()

        val extracted = executor.extractReadableBody(html, "text/html", "https://lite.duckduckgo.com/lite/?q=usd")
        assertTrue(extracted.contains("Официальные курсы валют"))
        assertTrue(extracted.contains("URL: https://cbr.ru/currency_base/daily/"))
        assertTrue(extracted.contains("Snippet: ЦБ РФ установил курс доллара 95.12 руб."))
        assertFalse(extracted.contains("Russia"))
    }

    @Test
    fun `extracts RSS items and strips script tags from HTML`() {
        val executor = PlaygroundToolExecutor(context = null)
        val rss = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss><channel>
              <item><title>Новость дня</title><link>https://example.com/news/1</link><pubDate>Sat, 05 Dec 2026</pubDate></item>
            </channel></rss>
        """.trimIndent()

        val rssText = executor.extractReadableBody(rss, "application/rss+xml", "https://news.google.com/rss/search?q=test")
        assertTrue(rssText.contains("1. Новость дня (Sat, 05 Dec 2026)"))
        assertTrue(rssText.contains("URL: https://example.com/news/1"))

        val html = "<html><head><style>body{color:red}</style></head><body><script>alert(1)</script><p>Hello &amp; world</p></body></html>"
        val cleanHtml = executor.extractReadableBody(html, "text/html", "https://example.com")
        assertEquals("Hello & world", cleanHtml)
    }

    @Test
    fun `fetchWebpage rejects non-http schemes and fetches local HTTP page`() = runBlocking {
        val executor = PlaygroundToolExecutor(context = null)
        val blocked = json.parseToJsonElement(executor.execute("fetch_webpage", """{"url":"file:///etc/passwd"}""")).jsonObject
        assertTrue(blocked["error"]!!.jsonPrimitive.content.contains("http://"))

        val port = ServerSocket(0).use { it.localPort }
        val server = embeddedServer(CIO, port = port, host = "127.0.0.1") {
            routing {
                get("/page") {
                    call.respondText("<html><body><h1>EdgeBridge</h1><p>Live content ok</p></body></html>", ContentType.Text.Html, HttpStatusCode.OK)
                }
            }
        }.start(wait = false)

        try {
            val resultRaw = executor.execute("fetch_webpage", """{"url":"http://127.0.0.1:$port/page"}""")
            val obj = json.parseToJsonElement(resultRaw).jsonObject
            assertEquals(200, obj["status"]!!.jsonPrimitive.content.toInt())
            assertTrue(obj["content"]!!.jsonPrimitive.content.contains("Live content ok"))
        } finally {
            server.stop(100, 500)
        }
    }
}
