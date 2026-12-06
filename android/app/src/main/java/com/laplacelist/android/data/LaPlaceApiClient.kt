package com.laplacelist.android.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class LaPlaceApiException(message: String) : IOException(message)

/**
 * Full-featured HTTP + WebSocket + MCP JSON-RPC 2.0 client matching macOS LaPlaceAPIClient 1:1.
 */
class LaPlaceApiClient(
    rawServerUrl: String,
    rawApiKey: String
) {
    val serverUrl: String = rawServerUrl.trim().trimEnd('/')
    val apiKey: String = rawApiKey.trim()

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        private val sharedHttpClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        suspend fun testConnection(serverUrl: String, apiKey: String): Pair<Int, VerifyResponse> {
            val client = LaPlaceApiClient(serverUrl, apiKey)
            val t0 = System.currentTimeMillis()
            client.getHealth()
            val verify = client.verifyAuth()
            val ms = maxOf(1, (System.currentTimeMillis() - t0).toInt())
            return ms to verify
        }
    }

    private fun buildReq(
        path: String,
        method: String = "GET",
        jsonBody: String? = null,
        includeAuth: Boolean = true
    ): Request {
        val builder = Request.Builder()
            .url("$serverUrl$path")
            .header("Accept", "application/json")
        if (includeAuth) {
            builder.header("X-API-Key", apiKey)
            builder.header("Authorization", "Bearer $apiKey")
        }
        val body = jsonBody?.toRequestBody(JSON_MEDIA)
        when (method.uppercase()) {
            "GET" -> builder.get()
            "DELETE" -> if (body != null) builder.delete(body) else builder.delete()
            "POST" -> builder.post(body ?: "{}".toRequestBody(JSON_MEDIA))
            "PUT" -> builder.put(body ?: "{}".toRequestBody(JSON_MEDIA))
            "PATCH" -> builder.patch(body ?: "{}".toRequestBody(JSON_MEDIA))
            else -> builder.method(method.uppercase(), body)
        }
        return builder.build()
    }

    private suspend fun executeRaw(
        path: String,
        method: String = "GET",
        jsonBody: String? = null,
        includeAuth: Boolean = true,
        timeoutSec: Long = 30
    ): String = withContext(Dispatchers.IO) {
        val client = if (timeoutSec == 30L) sharedHttpClient else sharedHttpClient.newBuilder()
            .readTimeout(timeoutSec, TimeUnit.SECONDS)
            .writeTimeout(timeoutSec, TimeUnit.SECONDS)
            .build()

        val req = buildReq(path, method, jsonBody, includeAuth)
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.code == 401) {
                throw LaPlaceApiException("API Key 鉴权失败，请检查密钥是否正确")
            }
            if (resp.code >= 400) {
                val parsedMsg = runCatching {
                    val obj = AppJson.parseToJsonElement(raw).jsonObject
                    (obj["message"] as? JsonPrimitive)?.contentOrNull
                        ?: (obj["error"] as? JsonPrimitive)?.contentOrNull
                }.getOrNull()
                throw LaPlaceApiException(parsedMsg ?: "HTTP ${resp.code}")
            }
            raw
        }
    }

    suspend fun getHealth(): HealthResponse {
        val raw = executeRaw("/api/v1/health", includeAuth = false)
        return AppJson.decodeFromString(raw)
    }

    suspend fun verifyAuth(): VerifyResponse {
        val raw = executeRaw("/api/v1/auth/verify")
        return AppJson.decodeFromString(raw)
    }

    suspend fun bootstrap(): BootstrapResponse {
        val raw = executeRaw("/api/v1/bootstrap")
        return AppJson.decodeFromString(raw)
    }

    suspend fun sendAck(path: String, method: String = "POST", body: JsonObject? = null): MutationAckResponse {
        val raw = executeRaw(path, method, body?.toString())
        if (raw.isBlank()) return MutationAckResponse()
        return runCatching { AppJson.decodeFromString<MutationAckResponse>(raw) }.getOrDefault(MutationAckResponse())
    }

    suspend fun statsOverview(): StatsOverview {
        val raw = executeRaw("/api/v1/stats/overview")
        return AppJson.decodeFromString(raw)
    }

    suspend fun activities(): List<ActivityItem> {
        val raw = executeRaw("/api/v1/activities")
        return AppJson.decodeFromString<ActivitiesResponse>(raw).activities
    }

    suspend fun generateSummary(rangeDays: Int): String {
        val body = buildJsonObject { put("rangeDays", rangeDays) }
        val raw = executeRaw("/api/v1/summary/generate", "POST", body.toString())
        return AppJson.decodeFromString<SummaryGenerateResponse>(raw).markdown
    }

    suspend fun exportBackupJson(): String {
        return executeRaw("/api/v1/backup/export", "GET", timeoutSec = 60)
    }

    suspend fun importBackupJson(rawJson: String, mode: String): BackupImportResponse {
        val enc = URLEncoder.encode(mode, "UTF-8")
        val raw = executeRaw("/api/v1/backup/import?mode=$enc", "POST", rawJson, timeoutSec = 90)
        return AppJson.decodeFromString(raw)
    }

    fun caldavUrl(): String = "$serverUrl/caldav/"

    fun icsFeedUrl(): String {
        val q = URLEncoder.encode(apiKey, "UTF-8")
        return "$serverUrl/api/v1/calendar/feed.ics?api_key=$q"
    }

    fun mcpEndpointUrl(): String = "$serverUrl/mcp"

    fun openWebSocket(listener: WebSocketListener): WebSocket {
        val wsBase = when {
            serverUrl.startsWith("https://") -> "wss://" + serverUrl.removePrefix("https://")
            serverUrl.startsWith("http://") -> "ws://" + serverUrl.removePrefix("http://")
            else -> "ws://$serverUrl"
        }
        val q = URLEncoder.encode(apiKey, "UTF-8")
        val req = Request.Builder()
            .url("$wsBase/ws?api_key=$q")
            .header("X-API-Key", apiKey)
            .header("Authorization", "Bearer $apiKey")
            .build()
        return sharedHttpClient.newWebSocket(req, listener)
    }

    // MARK: - MCP JSON-RPC 2.0 Client

    private suspend fun sendMcpRpc(method: String, params: JsonObject? = null, id: Int? = 1): JsonObject {
        val rpc = buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", method)
            if (id != null) put("id", id)
            if (params != null) put("params", params)
        }
        val raw = executeRaw("/mcp", "POST", rpc.toString(), timeoutSec = 60)
        val obj = AppJson.parseToJsonElement(raw).jsonObject
        val err = obj["error"] as? JsonObject
        if (err != null) {
            val msg = (err["message"] as? JsonPrimitive)?.contentOrNull ?: "MCP 调用错误"
            throw LaPlaceApiException("MCP 错误：$msg")
        }
        return (obj["result"] as? JsonObject) ?: JsonObject(emptyMap())
    }

    suspend fun mcpHandshakeAndListTools(): Pair<String, List<McpToolSpec>> {
        val initParams = buildJsonObject {
            put("protocolVersion", "2024-11-05")
            put("capabilities", JsonObject(emptyMap()))
            put("clientInfo", buildJsonObject {
                put("name", "LaPlaceList-Android")
                put("version", "2.0.0")
            })
        }
        val initRes = sendMcpRpc("initialize", initParams, id = 1)
        val srvName = ((initRes["serverInfo"] as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull
            ?: "laplace-list-mcp"

        runCatching { sendMcpRpc("notifications/initialized", null, id = null) }

        val listRes = sendMcpRpc("tools/list", JsonObject(emptyMap()), id = 2)
        val rawTools = listRes["tools"] as? JsonArray ?: JsonArray(emptyList())
        val specs = rawTools.mapNotNull { el ->
            val t = el as? JsonObject ?: return@mapNotNull null
            val name = (t["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val desc = (t["description"] as? JsonPrimitive)?.contentOrNull ?: ""
            val schema = (t["inputSchema"] as? JsonObject) ?: buildJsonObject { put("type", "object") }
            McpToolSpec(name, desc, schema)
        }
        return srvName to specs
    }

    data class McpCallResult(
        val rawText: String,
        val summary: String?,
        val syncSeq: Long?,
        val isError: Boolean
    )

    suspend fun mcpCallTool(name: String, arguments: JsonObject): McpCallResult {
        val params = buildJsonObject {
            put("name", name)
            put("arguments", arguments)
        }
        val res = sendMcpRpc("tools/call", params, id = Random.nextInt(10, 999_999))
        val isError = (res["isError"] as? JsonPrimitive)?.booleanOrNull ?: false
        val contents = res["content"] as? JsonArray ?: JsonArray(emptyList())
        val text = contents.mapNotNull { item ->
            ((item as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNull
        }.joinToString("\n")

        var summary: String? = null
        var syncSeq: Long? = null
        runCatching {
            val parsed = AppJson.parseToJsonElement(text).jsonObject
            summary = (parsed["summary"] as? JsonPrimitive)?.contentOrNull
            syncSeq = (parsed["syncSeq"] as? JsonPrimitive)?.longOrNull
        }
        return McpCallResult(text.ifEmpty { "{}" }, summary, syncSeq, isError)
    }
}

fun mapToJsonObject(map: Map<String, Any?>): JsonObject = buildJsonObject {
    for ((k, v) in map) {
        put(k, anyToJsonElement(v))
    }
}

fun anyToJsonElement(v: Any?): JsonElement = when (v) {
    null -> JsonNull
    is JsonElement -> v
    is Boolean -> JsonPrimitive(v)
    is Int -> JsonPrimitive(v)
    is Long -> JsonPrimitive(v)
    is Double -> JsonPrimitive(v)
    is Float -> JsonPrimitive(v)
    is String -> JsonPrimitive(v)
    is List<*> -> JsonArray(v.map { anyToJsonElement(it) })
    is Map<*, *> -> buildJsonObject {
        for ((mk, mv) in v) {
            if (mk is String) put(mk, anyToJsonElement(mv))
        }
    }
    else -> JsonPrimitive(v.toString())
}
