package com.edgebridge.ai.ui

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.edgebridge.ai.data.DownloadsExporter
import com.edgebridge.ai.data.KnowledgeRagStore
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Executes real local device tools and `fetch_webpage(url)` for the Playground's
 * multi-step OpenAI tool-calling loop.
 */
class PlaygroundToolExecutor(
    private val context: Context?,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build(),
    val titaniumMcpClient: TitaniumMcpClient = TitaniumMcpClient(),
    private val knowledgeStore: KnowledgeRagStore? = null,
    private val downloadsExporter: DownloadsExporter? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun buildOpenAiToolSchemas(
        enableDeviceTools: Boolean,
        enableWebTools: Boolean,
        enableTitaniumTools: Boolean = false,
        enableKnowledgeTools: Boolean = false,
    ): JsonArray = buildJsonArray {
        if (enableDeviceTools) {
            add(
                functionTool(
                    name = "get_device_status",
                    description = "Get real local Android device battery percentage, charging state, current date/time, timezone, and available RAM.",
                    properties = buildJsonObject {
                        put(
                            "detail",
                            buildJsonObject {
                                put("type", JsonPrimitive("string"))
                                put("description", JsonPrimitive("Optional: 'all', 'battery', 'time', or 'memory'"))
                            }
                        )
                    },
                    required = emptyList(),
                )
            )
        }
        if (enableWebTools) {
            add(
                functionTool(
                    name = "fetch_webpage",
                    description = "Fetch readable text, links, JSON, or RSS/XML from any http/https URL. " +
                        "Use this tool to search the internet via search engines and read result pages: " +
                        "1) General web search (DuckDuckGo Lite): https://lite.duckduckgo.com/lite/?q=<URL_ENCODED_QUERY> " +
                        "2) Recent news (Google News RSS): https://news.google.com/rss/search?q=<URL_ENCODED_QUERY>&hl=ru&gl=RU&ceid=RU:ru " +
                        "3) Any direct website URL found in search results or provided by the user.",
                    properties = buildJsonObject {
                        put(
                            "url",
                            buildJsonObject {
                                put("type", JsonPrimitive("string"))
                                put(
                                    "description",
                                    JsonPrimitive(
                                        "Full http:// or https:// URL. For search queries, URL-encode spaces as + or %20, e.g. https://lite.duckduckgo.com/lite/?q=погода+в+Москве"
                                    )
                                )
                            }
                        )
                    },
                    required = listOf("url"),
                )
            )
        }
        if (enableTitaniumTools) {
            for (schema in titaniumMcpClient.resolveToolSchemas()) {
                add(schema)
            }
        }
        if (enableKnowledgeTools) {
            add(
                functionTool(
                    name = "rag_search",
                    description = "Search indexed long documents, transcripts, and notes in local SQLite RAG using EmbeddingGemma vector similarity.",
                    properties = buildJsonObject {
                        put("query", buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("description", JsonPrimitive("Semantic search query"))
                        })
                        put("top_k", buildJsonObject {
                            put("type", JsonPrimitive("integer"))
                            put("description", JsonPrimitive("Number of top chunks (1..8, default 4)"))
                        })
                    },
                    required = listOf("query"),
                )
            )
            add(
                functionTool(
                    name = "rag_save_lesson",
                    description = "Save a concise reusable rule or learned experience from user feedback or successful workflow into SQLite memory.",
                    properties = buildJsonObject {
                        put("trigger", buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("description", JsonPrimitive("Situation keywords when to apply this rule"))
                        })
                        put("rule", buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("description", JsonPrimitive("Concise actionable rule (1-2 sentences)"))
                        })
                    },
                    required = listOf("trigger", "rule"),
                )
            )
            add(
                functionTool(
                    name = "skill_load",
                    description = "Load full step-by-step instructions for a named EdgeBridge skill on demand.",
                    properties = buildJsonObject {
                        put("name", buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("description", JsonPrimitive("Skill name from available skills list"))
                        })
                    },
                    required = listOf("name"),
                )
            )
            add(
                functionTool(
                    name = "save_to_downloads",
                    description = "Save markdown, text, or JSON notes/reports to Android shared Download/EdgeBridgeAI folder.",
                    properties = buildJsonObject {
                        put("file_name", buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("description", JsonPrimitive("Output filename like report.md or notes.txt"))
                        })
                        put("content", buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("description", JsonPrimitive("Full file text content"))
                        })
                    },
                    required = listOf("file_name", "content"),
                )
            )
        }
    }

    suspend fun execute(
        name: String,
        argumentsJson: String,
        titaniumBridgeUrl: String = "http://127.0.0.1:8775",
        titaniumBridgeToken: String = "",
    ): String = withContext(Dispatchers.IO) {
        val args = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
        runCatching {
            when {
                name == "get_device_status" -> executeDeviceStatus()
                name == "fetch_webpage" -> {
                    val url = args?.get("url")?.jsonPrimitive?.contentOrNull.orEmpty()
                    fetchWebpage(url)
                }
                name == "rag_search" -> executeRagSearch(args)
                name == "rag_save_lesson" -> executeSaveLesson(args)
                name == "skill_load" -> executeLoadSkill(args)
                name == "save_to_downloads" -> executeSaveDownloads(args)
                name.startsWith("titanium_") || name in titaniumMcpClient.knownToolNames() -> {
                    titaniumMcpClient.callTool(
                        baseUrl = titaniumBridgeUrl,
                        bearerToken = titaniumBridgeToken,
                        toolName = name,
                        arguments = args ?: buildJsonObject { },
                    )
                }
                else -> buildJsonObject {
                    put("error", JsonPrimitive("Unknown tool: $name"))
                }.toString()
            }
        }.getOrElse { err ->
            buildJsonObject {
                put("error", JsonPrimitive(err.message ?: "Tool execution failed"))
            }.toString()
        }
    }

    fun fetchWebpage(rawUrl: String): String {
        val url = rawUrl.trim()
        if (!url.startsWith("https://", ignoreCase = true) && !url.startsWith("http://", ignoreCase = true)) {
            return buildJsonObject {
                put("error", JsonPrimitive("Only http:// and https:// URLs are allowed."))
            }.toString()
        }

        val req = Request.Builder()
            .url(url)
            .header(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
            )
            .header("Accept-Language", "ru-RU,ru;q=0.9,en-US;q=0.8,en;q=0.7")
            .get()
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val finalUrl = resp.request.url.toString()
            val contentType = resp.header("Content-Type").orEmpty().lowercase()
            val rawBody = resp.body?.string().orEmpty()

            if (!resp.isSuccessful) {
                return buildJsonObject {
                    put("url", JsonPrimitive(finalUrl))
                    put("status", JsonPrimitive(resp.code))
                    put("error", JsonPrimitive("HTTP ${resp.code}: ${rawBody.take(240)}"))
                }.toString()
            }

            val extracted = extractReadableBody(rawBody, contentType, finalUrl)
            return buildJsonObject {
                put("url", JsonPrimitive(finalUrl))
                put("status", JsonPrimitive(resp.code))
                put("content", JsonPrimitive(extracted))
            }.toString()
        }
    }

    internal fun extractReadableBody(
        raw: String,
        contentType: String,
        url: String,
    ): String {
        val maxChars = 5500
        if (contentType.contains("application/json") || raw.trimStart().startsWith("{") || raw.trimStart().startsWith("[")) {
            return raw.trim().take(maxChars)
        }
        if (contentType.contains("xml") || contentType.contains("rss") || raw.trimStart().startsWith("<?xml")) {
            return extractRssItems(raw).take(maxChars)
        }
        if (url.contains("lite.duckduckgo.com", ignoreCase = true)) {
            val ddgExtracted = extractDuckDuckGoLite(raw)
            if (ddgExtracted.isNotBlank()) return ddgExtracted.take(maxChars)
        }
        return stripHtmlToText(raw).take(maxChars)
    }

    private fun extractDuckDuckGoLite(html: String): String {
        // DDG Lite puts result links in <a ... href="..." class='result-link'>...</a> (attribute order varies)
        // and snippets in <td class='result-snippet'>...</td>.
        val anchorRegex = Regex(
            """<a\b([^>]*)>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        val hrefRegex = Regex("""href\s*=\s*['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE)
        val snippetRegex = Regex(
            """<td[^>]*class=['"]?result-snippet['"]?[^>]*>(.*?)</td>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        val links = anchorRegex.findAll(html).mapNotNull { match ->
            val attrs = match.groupValues[1]
            if (!attrs.contains("result-link", ignoreCase = true)) return@mapNotNull null
            val rawHref = hrefRegex.find(attrs)?.groupValues?.get(1)?.trim() ?: return@mapNotNull null
            val cleanHref = unwrapDuckDuckGoHref(decodeHtmlEntities(rawHref))
            cleanHref to stripTagsOnly(match.groupValues[2])
        }.toList()
        val snippets = snippetRegex.findAll(html).toList()

        if (links.isEmpty()) {
            return stripHtmlToText(html)
        }

        val sb = StringBuilder()
        links.take(10).forEachIndexed { idx, (href, title) ->
            val snippet = snippets.getOrNull(idx)?.let { stripTagsOnly(it.groupValues[1]) }.orEmpty()
            sb.append("${idx + 1}. $title\nURL: $href\n")
            if (snippet.isNotBlank()) {
                sb.append("Snippet: $snippet\n")
            }
            sb.append('\n')
        }
        return sb.toString().trim()
    }

    private fun unwrapDuckDuckGoHref(href: String): String {
        val uddgMatch = Regex("""[?&]uddg=([^&]+)""").find(href)
        if (uddgMatch != null) {
            val decoded = runCatching {
                URLDecoder.decode(uddgMatch.groupValues[1], "UTF-8")
            }.getOrNull()
            if (!decoded.isNullOrBlank()) return decoded
        }
        return if (href.startsWith("//")) "https:$href" else href
    }

    private fun extractRssItems(xml: String): String {
        val itemRegex = Regex("""<item\b[^>]*>(.*?)</item>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val titleRegex = Regex("""<title\b[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val linkRegex = Regex("""<link\b[^>]*>(.*?)</link>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val pubRegex = Regex("""<pubDate\b[^>]*>(.*?)</pubDate>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

        val items = itemRegex.findAll(xml).take(12).toList()
        if (items.isEmpty()) return stripHtmlToText(xml)

        return buildString {
            items.forEachIndexed { idx, match ->
                val block = match.groupValues[1]
                val title = titleRegex.find(block)?.groupValues?.get(1)?.let(::stripTagsOnly).orEmpty()
                val link = linkRegex.find(block)?.groupValues?.get(1)?.let(::stripTagsOnly).orEmpty()
                val pub = pubRegex.find(block)?.groupValues?.get(1)?.let(::stripTagsOnly).orEmpty()
                append("${idx + 1}. $title")
                if (pub.isNotBlank()) append(" ($pub)")
                append('\n')
                if (link.isNotBlank()) append("URL: $link\n")
            }
        }.trim()
    }

    private fun stripHtmlToText(html: String): String {
        val noBlocks = html
            .replace(Regex("<(script|style|noscript|svg|head)[^>]*>.*?</\\1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
        return stripTagsOnly(noBlocks)
    }

    private fun stripTagsOnly(raw: String): String {
        val noTags = raw
            .replace(Regex("<!\\[CDATA\\[(.*?)\\]\\]>", RegexOption.DOT_MATCHES_ALL), "$1")
            .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("</(p|div|li|tr|h[1-6])>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<[^>]+>"), " ")
        return decodeHtmlEntities(noTags)
            .replace(Regex("[ \\t\\xA0]+"), " ")
            .replace(Regex(" *\\n+ *"), "\n")
            .trim()
    }

    private fun decodeHtmlEntities(text: String): String {
        return text
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ")
    }

    private fun executeDeviceStatus(): String {
        val ctx = context ?: return """{"error":"Android context unavailable"}"""
        val batteryIntent = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val mb = 1024L * 1024L

        val now = Date()
        val timeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.getDefault())

        return buildJsonObject {
            put("local_time", JsonPrimitive(timeFmt.format(now)))
            put("timezone", JsonPrimitive(TimeZone.getDefault().id))
            put("battery_percent", JsonPrimitive(pct))
            put("is_charging", JsonPrimitive(isCharging))
            put("available_ram_mb", JsonPrimitive(memInfo.availMem / mb))
            put("total_ram_mb", JsonPrimitive(memInfo.totalMem / mb))
        }.toString()
    }

    private suspend fun executeRagSearch(args: JsonObject?): String {
        val ks = knowledgeStore
            ?: return buildJsonObject { put("error", JsonPrimitive("KnowledgeStore unavailable")) }.toString()
        val query = args?.get("query")?.jsonPrimitive?.contentOrNull.orEmpty()
        val topK = args?.get("top_k")?.jsonPrimitive?.intOrNull ?: 4
        val res = ks.searchChunks(query = query, topK = topK)
        return buildJsonObject {
            put("query", JsonPrimitive(res.query))
            put("search_mode", JsonPrimitive(res.searchMode))
            res.embeddingModelId?.let { put("embedding_model", JsonPrimitive(it)) }
            put("hits_count", JsonPrimitive(res.hits.size))
            put(
                "hits",
                buildJsonArray {
                    for (hit in res.hits) {
                        add(
                            buildJsonObject {
                                put("doc_title", JsonPrimitive(hit.docTitle))
                                if (hit.sourceUrl.isNotBlank()) put("source_url", JsonPrimitive(hit.sourceUrl))
                                put("score", JsonPrimitive((kotlin.math.round(hit.score * 1000.0) / 1000.0)))
                                put("content", JsonPrimitive(hit.content))
                            }
                        )
                    }
                }
            )
        }.toString()
    }

    private suspend fun executeSaveLesson(args: JsonObject?): String {
        val ks = knowledgeStore
            ?: return buildJsonObject { put("error", JsonPrimitive("KnowledgeStore unavailable")) }.toString()
        val trigger = args?.get("trigger")?.jsonPrimitive?.contentOrNull.orEmpty()
        val rule = args?.get("rule")?.jsonPrimitive?.contentOrNull.orEmpty()
        val saved = ks.saveLesson(triggerText = trigger, ruleText = rule, source = "assistant")
        return buildJsonObject {
            put("ok", JsonPrimitive(true))
            put("id", JsonPrimitive(saved.id))
            put("trigger", JsonPrimitive(saved.triggerText))
            put("rule", JsonPrimitive(saved.ruleText))
            put("vectorized", JsonPrimitive(saved.hasEmbedding))
        }.toString()
    }

    private fun executeLoadSkill(args: JsonObject?): String {
        val ks = knowledgeStore
            ?: return buildJsonObject { put("error", JsonPrimitive("KnowledgeStore unavailable")) }.toString()
        val name = args?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()
        val skill = ks.getSkill(name)
            ?: return buildJsonObject {
                put("error", JsonPrimitive("Skill '$name' not found"))
                put("available_skills", JsonPrimitive(ks.skills.value.joinToString { it.name }))
            }.toString()
        return buildJsonObject {
            put("name", JsonPrimitive(skill.name))
            put("summary", JsonPrimitive(skill.summary))
            put("instructions", JsonPrimitive(skill.instructions))
        }.toString()
    }

    private suspend fun executeSaveDownloads(args: JsonObject?): String {
        val exporter = downloadsExporter
            ?: return buildJsonObject { put("error", JsonPrimitive("DownloadsExporter unavailable")) }.toString()
        val fileName = args?.get("file_name")?.jsonPrimitive?.contentOrNull.orEmpty()
        val content = args?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty()
        val res = exporter.saveTextToDownloads(fileName, content)
        return buildJsonObject {
            put("ok", JsonPrimitive(res.ok))
            put("file_name", JsonPrimitive(res.fileName))
            put("relative_path", JsonPrimitive(res.relativePath))
            put("bytes_written", JsonPrimitive(res.bytesWritten))
            res.error?.let { put("error", JsonPrimitive(it)) }
        }.toString()
    }

    private fun functionTool(
        name: String,
        description: String,
        properties: JsonObject,
        required: List<String>,
    ): JsonObject = buildJsonObject {
        put("type", JsonPrimitive("function"))
        put(
            "function",
            buildJsonObject {
                put("name", JsonPrimitive(name))
                put("description", JsonPrimitive(description))
                put(
                    "parameters",
                    buildJsonObject {
                        put("type", JsonPrimitive("object"))
                        put("properties", properties)
                        if (required.isNotEmpty()) {
                            put("required", JsonArray(required.map(::JsonPrimitive)))
                        }
                    }
                )
            }
        )
    }
}
