package com.edgebridge.ai.ui

import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class TitaniumBridgeHealth(
    val reachable: Boolean,
    val status: String = "offline",
    val pollCount: Int = 0,
    val extensionVersion: String? = null,
    val lastPageUrl: String? = null,
    val lastPageTitle: String? = null,
    val errorMessage: String? = null,
)

data class McpToolDescriptor(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
)

/**
 * Lightweight Streamable HTTP MCP client (`POST /mcp`, JSON-RPC 2.0 + `GET /` health)
 * targeting the local Titanium Browser Bridge (`http://127.0.0.1:8775`) or any compatible local MCP server.
 */
class TitaniumMcpClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build(),
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val rpcCounter = AtomicInteger(1)

    @Volatile
    private var cachedTools: List<McpToolDescriptor>? = null

    suspend fun checkHealth(baseUrl: String): TitaniumBridgeHealth = withContext(Dispatchers.IO) {
        val cleanBase = normalizeBaseUrl(baseUrl)
        runCatching {
            val req = Request.Builder().url("$cleanBase/").get().build()
            httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext TitaniumBridgeHealth(
                        reachable = false,
                        errorMessage = "HTTP ${resp.code}: ${raw.take(120)}",
                    )
                }
                val obj = json.parseToJsonElement(raw).jsonObject
                val stats = obj["stats"] as? JsonObject
                val lastPage = stats?.get("last_page") as? JsonObject
                TitaniumBridgeHealth(
                    reachable = true,
                    status = obj["status"]?.jsonPrimitive?.contentOrNull ?: "ready",
                    pollCount = stats?.get("poll_count")?.jsonPrimitive?.intOrNull ?: 0,
                    extensionVersion = stats?.get("extension_version")?.jsonPrimitive?.contentOrNull,
                    lastPageUrl = lastPage?.get("url")?.jsonPrimitive?.contentOrNull,
                    lastPageTitle = lastPage?.get("title")?.jsonPrimitive?.contentOrNull,
                )
            }
        }.getOrElse { err ->
            TitaniumBridgeHealth(
                reachable = false,
                errorMessage = err.message ?: "Не удалось подключиться к $cleanBase",
            )
        }
    }

    suspend fun listTools(
        baseUrl: String,
        bearerToken: String,
        forceRefresh: Boolean = false,
    ): List<McpToolDescriptor> = withContext(Dispatchers.IO) {
        if (!forceRefresh) {
            cachedTools?.let { return@withContext it }
        }
        val token = resolveEffectiveToken(bearerToken)
        val rpcResult = executeRpc(baseUrl, token, "tools/list", buildJsonObject { })
        val toolsArr = rpcResult["tools"]?.jsonArray ?: JsonArray(emptyList())
        val parsed = toolsArr.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val desc = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val schema = obj["inputSchema"] as? JsonObject ?: buildJsonObject {
                put("type", JsonPrimitive("object"))
            }
            McpToolDescriptor(name = name, description = desc, inputSchema = schema)
        }
        if (parsed.isNotEmpty()) {
            cachedTools = parsed
        }
        parsed
    }

    suspend fun callTool(
        baseUrl: String,
        bearerToken: String,
        toolName: String,
        arguments: JsonObject,
        maxOutputChars: Int = 4600,
    ): String = withContext(Dispatchers.IO) {
        val token = resolveEffectiveToken(bearerToken)
        val safeArgs = capLargePageArgs(toolName, arguments, maxOutputChars)
        val params = buildJsonObject {
            put("name", JsonPrimitive(toolName))
            put("arguments", safeArgs)
        }
        val resObj = executeRpc(baseUrl, token, "tools/call", params)
        val isError = resObj["isError"]?.jsonPrimitive?.booleanOrNull == true
        val contentArr = resObj["content"] as? JsonArray
        val joined = contentArr.orEmpty().mapNotNull { item ->
            (item as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
        }.joinToString("\n").trim()

        val compacted = compactBridgePayload(toolName, joined, maxOutputChars)
        val truncated = if (compacted.length > maxOutputChars) {
            compacted.take(maxOutputChars) + "\n…[truncated ${compacted.length - maxOutputChars} chars for context budget]"
        } else {
            compacted
        }

        if (isError && !truncated.startsWith("{")) {
            buildJsonObject {
                put("isError", JsonPrimitive(true))
                put("error", JsonPrimitive(truncated.ifBlank { "MCP tool error" }))
            }.toString()
        } else {
            truncated.ifBlank { """{"status":"ok"}""" }
        }
    }

    fun resolveToolSchemas(
        dynamicTools: List<McpToolDescriptor>? = cachedTools,
    ): JsonArray {
        val rawList = if (!dynamicTools.isNullOrEmpty()) dynamicTools else defaultTitaniumDescriptors()
        // Focus schema tokens on the 7 high-signal browser tools unless server exposes custom non-Titanium tools.
        val focused = rawList.filter { tool ->
            !tool.name.startsWith("titanium_") || tool.name in FOCUSED_TITANIUM_TOOLS
        }.ifEmpty { rawList }

        return buildJsonArray {
            for (tool in focused) {
                add(
                    buildJsonObject {
                        put("type", JsonPrimitive("function"))
                        put(
                            "function",
                            buildJsonObject {
                                put("name", JsonPrimitive(tool.name))
                                put("description", JsonPrimitive(tool.description.take(180)))
                                put("parameters", tool.inputSchema)
                            }
                        )
                    }
                )
            }
        }
    }

    fun knownToolNames(): Set<String> {
        val dynamicNames = cachedTools?.map { it.name }.orEmpty()
        val fallbackNames = defaultTitaniumDescriptors().map { it.name }
        return (dynamicNames + fallbackNames).toSet()
    }

    private fun executeRpc(
        baseUrl: String,
        token: String,
        method: String,
        params: JsonObject,
    ): JsonObject {
        val mcpUrl = "${normalizeBaseUrl(baseUrl)}/mcp"
        val bodyObj = buildJsonObject {
            put("jsonrpc", JsonPrimitive("2.0"))
            put("id", JsonPrimitive(rpcCounter.getAndIncrement()))
            put("method", JsonPrimitive(method))
            put("params", params)
        }
        val reqBuilder = Request.Builder()
            .url(mcpUrl)
            .post(bodyObj.toString().toRequestBody("application/json".toMediaType()))
            .header("Accept", "application/json")
        if (token.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer $token")
        }

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.code == 401) {
                error("Titanium MCP Unauthorized (HTTP 401): укажите Bearer-токен из .bridge_token в настройках.")
            }
            if (!resp.isSuccessful) {
                error("Titanium MCP HTTP ${resp.code}: ${raw.take(200)}")
            }
            val parsed = json.parseToJsonElement(raw).jsonObject
            val errObj = parsed["error"] as? JsonObject
            if (errObj != null) {
                val msg = errObj["message"]?.jsonPrimitive?.contentOrNull ?: errObj.toString()
                error("MCP JSON-RPC error: $msg")
            }
            return parsed["result"] as? JsonObject ?: buildJsonObject { }
        }
    }

    private fun compactBridgePayload(toolName: String, raw: String, maxChars: Int): String {
        if (!toolName.startsWith("titanium_")) return raw
        val obj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return raw
        val resultObj = obj["result"] as? JsonObject

        // Navigate / snapshot / scroll / click / type / extract all wrap page text in data or result.data.
        val dataObj = (obj["data"] as? JsonObject) ?: (resultObj?.get("data") as? JsonObject)
        if (dataObj != null) {
            val actionErr = dataObj["actionError"]?.jsonPrimitive?.contentOrNull
            if (!actionErr.isNullOrBlank()) {
                return buildJsonObject { put("error", JsonPrimitive(actionErr)) }.toString()
            }
            val pageText = dataObj["page_text"]?.jsonPrimitive?.contentOrNull
            if (pageText != null) {
                val pageObj = (obj["page"] as? JsonObject) ?: (resultObj?.get("page") as? JsonObject)
                val url = dataObj["url"]?.jsonPrimitive?.contentOrNull
                    ?: pageObj?.get("url")?.jsonPrimitive?.contentOrNull.orEmpty()
                val title = dataObj["title"]?.jsonPrimitive?.contentOrNull
                    ?: pageObj?.get("title")?.jsonPrimitive?.contentOrNull.orEmpty()
                return buildJsonObject {
                    put("url", JsonPrimitive(url))
                    put("title", JsonPrimitive(title))
                    put("text", JsonPrimitive(pageText.take((maxChars - 300).coerceAtLeast(800))))
                }.toString()
            }
        }

        // Slim down inspect_ui elements (strip className/coordinates to save prompt tokens)
        val elementsArr = (resultObj?.get("elements") as? JsonArray) ?: (obj["elements"] as? JsonArray)
        if (elementsArr != null) {
            val url = resultObj?.get("url")?.jsonPrimitive?.contentOrNull
                ?: obj["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val slim = buildJsonArray {
                elementsArr.take(45).forEach { elem ->
                    val el = elem as? JsonObject ?: return@forEach
                    add(
                        buildJsonObject {
                            listOf("tag", "ebId", "selector", "name", "type", "placeholder", "ariaLabel").forEach { key ->
                                el[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let {
                                    put(key, JsonPrimitive(it.take(90)))
                                }
                            }
                            el["text"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let {
                                put("text", JsonPrimitive(it.take(80)))
                            }
                        }
                    )
                }
            }
            return buildJsonObject {
                put("url", JsonPrimitive(url))
                put("elements", slim)
            }.toString()
        }

        // Slim down get_links results to top 35 visible links
        val linksArr = (resultObj?.get("links") as? JsonArray) ?: (obj["links"] as? JsonArray)
        if (linksArr != null) {
            val url = resultObj?.get("url")?.jsonPrimitive?.contentOrNull
                ?: obj["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val slimLinks = buildJsonArray {
                linksArr.take(35).forEach { add(it) }
            }
            return buildJsonObject {
                put("url", JsonPrimitive(url))
                put("links", slimLinks)
            }.toString()
        }

        return raw
    }

    private fun capLargePageArgs(toolName: String, args: JsonObject, maxChars: Int): JsonObject {
        if (toolName !in setOf("titanium_snapshot", "titanium_extract", "titanium_list_frames", "titanium_navigate")) {
            return args
        }
        val existingMax = args["maxChars"]?.jsonPrimitive?.intOrNull
        if (existingMax != null && existingMax <= maxChars) return args
        return buildJsonObject {
            for ((k, v) in args) put(k, v)
            put("maxChars", JsonPrimitive(maxChars))
        }
    }

    companion object {
        private val FOCUSED_TITANIUM_TOOLS = setOf(
            "titanium_snapshot",
            "titanium_navigate",
            "titanium_inspect_ui",
            "titanium_click_text",
            "titanium_type",
            "titanium_scroll",
            "titanium_get_links",
        )

        fun normalizeBaseUrl(raw: String): String {
            return raw.trim().removeSuffix("/mcp").trimEnd('/').ifBlank { "http://127.0.0.1:8775" }
        }

        fun resolveEffectiveToken(configuredToken: String): String {
            val trimmed = configuredToken.trim()
            if (trimmed.isNotBlank()) return trimmed
            // Opportunistically read local workspace token if app has filesystem permission.
            val candidate = File("/storage/emulated/0/AntigravityWorkspace/avito/.bridge_token")
            val fileTok = runCatching {
                if (candidate.exists() && candidate.canRead()) candidate.readText().trim() else ""
            }.getOrDefault("")
            return fileTok
        }

        fun defaultTitaniumDescriptors(): List<McpToolDescriptor> = listOf(
            desc("titanium_bridge_status", "Check Titanium browser bridge connection & current tab URL/title.", obj()),
            desc("titanium_snapshot", "Read current Titanium page text, items, and frames.", obj("refresh" to boolProp("Refresh extract first"), "maxChars" to intProp("Max chars (<=5000)"))),
            desc("titanium_extract", "Trigger fresh text extraction from the active Titanium tab.", obj("maxChars" to intProp("Max chars (<=5000)"))),
            desc("titanium_navigate", "Open an http/https URL in the active Titanium tab.", obj("url" to strProp("Target URL")), required = listOf("url")),
            desc("titanium_scroll", "Scroll the active Titanium page or container.", obj("distance" to intProp("Pixels (+ down, - up)"))),
            desc("titanium_click", "Click an element matching CSS selector in Titanium.", obj("selector" to strProp("CSS selector")), required = listOf("selector")),
            desc("titanium_click_text", "Click a visible button or link containing given text.", obj("text" to strProp("Visible substring")), required = listOf("text")),
            desc("titanium_type", "Type text into input matching exact 'selector' from titanium_inspect_ui (e.g. input[name='q']) or '#eb_N'.", obj("selector" to strProp("CSS selector or #eb_N"), "text" to strProp("Text to type"), "submit" to boolProp("Submit form")), required = listOf("selector", "text")),
            desc("titanium_press_enter", "Press Enter on a CSS selector or active element in Titanium.", obj("selector" to strProp("Optional CSS selector"))),
            desc("titanium_inspect_ui", "List interactive UI controls (buttons, inputs, links) in Titanium.", obj()),
            desc("titanium_get_links", "Collect visible links (text + href) from active Titanium tab.", obj()),
            desc("titanium_list_frames", "List captured iframes/Shadow DOM frames in Titanium.", obj("maxChars" to intProp("Max chars per frame"))),
            desc("titanium_eval_js", "Execute JS snippet in active Titanium tab (when CSP allows).", obj("code" to strProp("JS expression")), required = listOf("code")),
        )

        private fun desc(name: String, d: String, schema: JsonObject, required: List<String> = emptyList()): McpToolDescriptor {
            val fullSchema = if (required.isEmpty()) schema else buildJsonObject {
                for ((k, v) in schema) put(k, v)
                put("required", JsonArray(required.map { JsonPrimitive(it) }))
            }
            return McpToolDescriptor(name = name, description = d, inputSchema = fullSchema)
        }

        private fun obj(vararg props: Pair<String, JsonElement>): JsonObject = buildJsonObject {
            put("type", JsonPrimitive("object"))
            if (props.isNotEmpty()) {
                put("properties", buildJsonObject {
                    for ((k, v) in props) put(k, v)
                })
            }
        }

        private fun strProp(d: String) = buildJsonObject {
            put("type", JsonPrimitive("string"))
            put("description", JsonPrimitive(d))
        }

        private fun intProp(d: String) = buildJsonObject {
            put("type", JsonPrimitive("integer"))
            put("description", JsonPrimitive(d))
        }

        private fun boolProp(d: String) = buildJsonObject {
            put("type", JsonPrimitive("boolean"))
            put("description", JsonPrimitive(d))
        }
    }
}
