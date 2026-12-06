package com.laplacelist.android.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

data class AiTurnResult(
    val reply: String,
    val reasoning: String?,
    val executedActions: List<String>,
    val didMutateServer: Boolean,
    val latestSyncSeq: Long?,
    val missingAttributes: AiMissingAttributesPrompt? = null,
    val missingCalendarAttributes: AiMissingCalendarAttributesPrompt? = null,
    val updatedWireMessages: List<JsonObject> = emptyList(),
    val contextUsage: AiContextUsage = AiContextUsage()
)

private data class RawChatCompletion(
    val message: JsonObject,
    val promptTokens: Int?,
    val completionTokens: Int?,
    val totalTokens: Int?
)

/**
 * 100% Client-Local OpenAI-compatible AI Service + Auto-Mounted Server MCP Agent Loop,
 * matching macOS LocalAiService.swift feature-for-feature.
 */
object LocalAiService {
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    fun normalizeBaseUrl(raw: String): String {
        var s = raw.trim().trimEnd('/')
        for (suffix in listOf("/chat/completions", "/models")) {
            if (s.lowercase().endsWith(suffix)) {
                s = s.dropLast(suffix.length).trimEnd('/')
            }
        }
        return s
    }

    fun isLocalUrl(base: String): Boolean {
        val low = base.lowercase()
        return low.contains("127.0.0.1") || low.contains("localhost") || low.contains("0.0.0.0")
    }

    suspend fun fetchModels(baseUrl: String, apiKey: String): Pair<String, List<String>> = withContext(Dispatchers.IO) {
        val base = normalizeBaseUrl(baseUrl)
        if (base.isEmpty()) throw IOException("请先填写 API 地址")
        val key = apiKey.trim()
        if (key.isEmpty() && !isLocalUrl(base)) throw IOException("请先填写 API Key")

        try {
            val list = requestModelsOnce(base, key)
            if (list.isNotEmpty()) return@withContext base to list
            throw IOException("该接口返回的模型列表为空")
        } catch (firstErr: Exception) {
            val low = base.lowercase()
            if (!low.endsWith("/v1") && !low.contains("/v1/") && !low.endsWith("/v4")) {
                val v1Base = "$base/v1"
                val retry = runCatching { requestModelsOnce(v1Base, key) }.getOrNull()
                if (!retry.isNullOrEmpty()) return@withContext v1Base to retry
            }
            throw firstErr
        }
    }

    private fun requestModelsOnce(base: String, apiKey: String): List<String> {
        val reqBuilder = Request.Builder()
            .url("$base/models")
            .get()
            .header("Accept", "application/json")
            .header("User-Agent", "LaPlaceList-Android/2.0")
        if (apiKey.isNotEmpty()) reqBuilder.header("Authorization", "Bearer $apiKey")

        client.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.code >= 400) {
                throw IOException("拉取模型失败 (HTTP ${resp.code})：${extractErrorText(raw)}")
            }
            val parsed = AppJson.parseToJsonElement(raw)
            val arr: JsonArray = when (parsed) {
                is JsonObject -> (parsed["data"] as? JsonArray) ?: (parsed["models"] as? JsonArray) ?: JsonArray(emptyList())
                is JsonArray -> parsed
                else -> JsonArray(emptyList())
            }
            val seen = LinkedHashSet<String>()
            for (item in arr) {
                val id = when (item) {
                    is JsonObject -> ((item["id"] ?: item["name"]) as? JsonPrimitive)?.contentOrNull
                    is JsonPrimitive -> item.contentOrNull
                    else -> null
                }?.trim()
                if (!id.isNullOrEmpty()) seen.add(id)
            }
            return seen.sortedWith(String.CASE_INSENSITIVE_ORDER)
        }
    }

    suspend fun testConnection(baseUrl: String, apiKey: String, model: String, effort: ReasoningEffort): Pair<Int, String> =
        withContext(Dispatchers.IO) {
            val base = normalizeBaseUrl(baseUrl)
            val mdl = model.trim()
            val key = apiKey.trim()
            if (base.isEmpty()) throw IOException("请填写 API 地址")
            if (mdl.isEmpty()) throw IOException("请选择模型")
            if (key.isEmpty() && !isLocalUrl(base)) throw IOException("请填写 API Key")

            val t0 = System.currentTimeMillis()
            val completion = sendChatCompletions(
                base = base,
                apiKey = key,
                model = mdl,
                effort = effort,
                messages = listOf(buildJsonObject {
                    put("role", "user")
                    put("content", "Reply with OK only.")
                }),
                tools = null
            )
            val ms = maxOf(1, (System.currentTimeMillis() - t0).toInt())
            val content = (completion.message["content"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().ifEmpty { "OK" }
            ms to content
        }

    suspend fun runAgentTurn(
        sessionWireMessages: List<JsonObject>,
        userMessage: String,
        aiConfig: LocalAiConfig,
        api: LaPlaceApiClient,
        snapshot: BootstrapResponse?,
        mcpTools: List<McpToolSpec>
    ): AiTurnResult = withContext(Dispatchers.IO) {
        val base = normalizeBaseUrl(aiConfig.baseUrl)
        val mdl = aiConfig.model.trim()
        val key = aiConfig.apiKey.trim()
        val effort = aiConfig.effortEnum
        if (base.isEmpty() || mdl.isEmpty()) throw IOException("请先配置本机 AI 接口地址与模型")
        if (key.isEmpty() && !isLocalUrl(base)) throw IOException("请先配置本机 AI API Key")

        val openAiTools = buildOpenAiTools(mcpTools)
        val sysPrompt = buildSystemPrompt(
            mcpEndpoint = api.mcpEndpointUrl(),
            snapshot = snapshot,
            tools = mcpTools,
            aiAutoCategorize = aiConfig.aiAutoCategorizeTasks
        )

        // Preserve COMPLETE prior session wire context (ZERO truncation!) and append the new user turn
        val nextSessionMessages = sessionWireMessages.toMutableList()
        nextSessionMessages.add(buildJsonObject {
            put("role", "user")
            put("content", userMessage)
        })

        val wireMessages = mutableListOf<JsonObject>()
        wireMessages.add(buildJsonObject {
            put("role", "system")
            put("content", sysPrompt)
        })
        wireMessages.addAll(nextSessionMessages)

        var useTools = openAiTools.isNotEmpty()
        val executedActions = mutableListOf<String>()
        val collectedReasoning = mutableListOf<String>()
        var didCallMcp = false
        var latestMcpSeq: Long? = null
        var lastPromptTokens: Int? = null
        var lastCompletionTokens: Int? = null
        var lastTotalTokens: Int? = null

        for (step in 0 until 12) {
            val completion = try {
                sendChatCompletions(base, key, mdl, effort, wireMessages, if (useTools) openAiTools else null)
            } catch (e: Exception) {
                val low = (e.message ?: "").lowercase()
                if (useTools && (low.contains("tool") || low.contains("function"))) {
                    useTools = false
                    sendChatCompletions(base, key, mdl, effort, wireMessages, null)
                } else {
                    throw e
                }
            }

            completion.promptTokens?.let { lastPromptTokens = it }
            completion.completionTokens?.let { lastCompletionTokens = it }
            completion.totalTokens?.let { lastTotalTokens = it }

            val assistantMsg = completion.message
            extractReasoning(assistantMsg)?.takeIf { it.isNotBlank() }?.let { collectedReasoning.add(it) }

            val toolCalls = (assistantMsg["tool_calls"] as? JsonArray)?.takeIf { it.isNotEmpty() }
            if (useTools && toolCalls != null) {
                val assistantToolTurn = buildJsonObject {
                    put("role", "assistant")
                    put("content", assistantMsg["content"] ?: JsonNull)
                    put("tool_calls", toolCalls)
                }
                wireMessages.add(assistantToolTurn)
                nextSessionMessages.add(assistantToolTurn)

                for (callEl in toolCalls) {
                    val call = callEl.jsonObject
                    val callId = (call["id"] as? JsonPrimitive)?.contentOrNull ?: "call_${UUID.randomUUID().toString().take(8)}"
                    val fn = call["function"] as? JsonObject
                    val fnName = (fn?.get("name") as? JsonPrimitive)?.contentOrNull ?: ""
                    val rawArgs = (fn?.get("arguments") as? JsonPrimitive)?.contentOrNull ?: "{}"
                    val argsObj = runCatching { AppJson.parseToJsonElement(rawArgs).jsonObject }
                        .getOrDefault(JsonObject(emptyMap()))

                    try {
                        val res = api.mcpCallTool(fnName, argsObj)
                        didCallMcp = true
                        if (res.syncSeq != null) {
                            latestMcpSeq = maxOf(latestMcpSeq ?: 0L, res.syncSeq)
                        }
                        executedActions.add(if (res.isError) "⚠️ $fnName: ${res.rawText}" else (res.summary ?: "MCP:$fnName"))
                        val toolResultMsg = buildJsonObject {
                            put("role", "tool")
                            put("tool_call_id", callId)
                            put("name", fnName)
                            put("content", res.rawText)
                        }
                        wireMessages.add(toolResultMsg)
                        nextSessionMessages.add(toolResultMsg)
                    } catch (err: Exception) {
                        val msg = "MCP 调用异常：${err.message}"
                        executedActions.add("⚠️ $fnName: $msg")
                        val toolErrMsg = buildJsonObject {
                            put("role", "tool")
                            put("tool_call_id", callId)
                            put("name", fnName)
                            put("content", buildJsonObject {
                                put("ok", false)
                                put("error", msg)
                            }.toString())
                        }
                        wireMessages.add(toolErrMsg)
                        nextSessionMessages.add(toolErrMsg)
                    }
                }
                continue
            }

            val rawReply = (assistantMsg["content"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val (thinkInside, cleanedReply) = splitThinkTags(rawReply)
            if (!thinkInside.isNullOrBlank()) collectedReasoning.add(thinkInside)

            val savedAssistantContent = cleanedReply.ifEmpty {
                if (executedActions.isNotEmpty()) "已通过服务端 MCP 完成操作：\n" + executedActions.joinToString("\n") { "- $it" }
                else "已完成处理。"
            }
            val finalAssistantMsg = buildJsonObject {
                put("role", "assistant")
                put("content", savedAssistantContent)
            }
            nextSessionMessages.add(finalAssistantMsg)

            val usage = computeContextUsage(
                fullWireMessages = wireMessages + finalAssistantMsg,
                sessionMessages = nextSessionMessages,
                tools = if (useTools) openAiTools else null,
                promptTokens = lastPromptTokens,
                completionTokens = lastCompletionTokens,
                totalTokens = lastTotalTokens
            )

            val missing = parseMissingAttributesPrompt(cleanedReply)
            val missingCalendar = if (missing == null) parseMissingCalendarAttributesPrompt(cleanedReply) else null
            val displayReply = missing?.message ?: missingCalendar?.message ?: savedAssistantContent
            return@withContext AiTurnResult(
                reply = displayReply,
                reasoning = collectedReasoning.takeIf { it.isNotEmpty() }?.joinToString("\n\n"),
                executedActions = executedActions,
                didMutateServer = didCallMcp,
                latestSyncSeq = latestMcpSeq,
                missingAttributes = missing,
                missingCalendarAttributes = missingCalendar,
                updatedWireMessages = nextSessionMessages,
                contextUsage = usage
            )
        }

        val fallbackReply = if (executedActions.isNotEmpty()) "已完成多步操作：\n" + executedActions.joinToString("\n") { "- $it" } else "工具调用轮次达到上限。"
        val fallbackMsg = buildJsonObject {
            put("role", "assistant")
            put("content", fallbackReply)
        }
        nextSessionMessages.add(fallbackMsg)
        val usage = computeContextUsage(
            fullWireMessages = wireMessages + fallbackMsg,
            sessionMessages = nextSessionMessages,
            tools = if (useTools) openAiTools else null,
            promptTokens = lastPromptTokens,
            completionTokens = lastCompletionTokens,
            totalTokens = lastTotalTokens
        )
        AiTurnResult(
            reply = fallbackReply,
            reasoning = collectedReasoning.takeIf { it.isNotEmpty() }?.joinToString("\n\n"),
            executedActions = executedActions,
            didMutateServer = didCallMcp,
            latestSyncSeq = latestMcpSeq,
            missingAttributes = null,
            missingCalendarAttributes = null,
            updatedWireMessages = nextSessionMessages,
            contextUsage = usage
        )
    }

    private fun buildOpenAiTools(specs: List<McpToolSpec>): List<JsonObject> = specs.map { spec ->
        buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", spec.name)
                put("description", spec.description)
                put("parameters", spec.inputSchema)
            })
        }
    }

    private fun parseChatCompletionResponse(raw: String): RawChatCompletion {
        val parsed = AppJson.parseToJsonElement(raw).jsonObject
        val msg = parsed["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject
            ?: throw IOException("AI 返回内容为空")
        val usage = parsed["usage"] as? JsonObject
        val promptTok = (usage?.get("prompt_tokens") as? JsonPrimitive)?.intOrNull
        val compTok = (usage?.get("completion_tokens") as? JsonPrimitive)?.intOrNull
        val totalTok = (usage?.get("total_tokens") as? JsonPrimitive)?.intOrNull
            ?: if (promptTok != null && compTok != null) promptTok + compTok else null
        return RawChatCompletion(msg, promptTok, compTok, totalTok)
    }

    private fun sendChatCompletions(
        base: String,
        apiKey: String,
        model: String,
        effort: ReasoningEffort,
        messages: List<JsonObject>,
        tools: List<JsonObject>?
    ): RawChatCompletion {
        val bodyObj = buildJsonObject {
            put("model", model)
            put("messages", JsonArray(messages))
            if (!tools.isNullOrEmpty()) {
                put("tools", JsonArray(tools))
                put("tool_choice", "auto")
            }
            if (effort != ReasoningEffort.NONE) {
                put("reasoning_effort", effort.rawValue)
            }
        }
        val reqBuilder = Request.Builder()
            .url("$base/chat/completions")
            .post(bodyObj.toString().toRequestBody(JSON_MEDIA))
            .header("Accept", "application/json")
            .header("User-Agent", "LaPlaceList-Android/2.0")
        if (apiKey.isNotEmpty()) reqBuilder.header("Authorization", "Bearer $apiKey")

        client.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.code >= 400) {
                val errTxt = extractErrorText(raw)
                // Retry once without reasoning_effort if upstream model rejects reasoning_effort param
                if (effort != ReasoningEffort.NONE && (errTxt.lowercase().contains("reasoning") || resp.code == 400)) {
                    val fallbackBody = buildJsonObject {
                        put("model", model)
                        put("messages", JsonArray(messages))
                        if (!tools.isNullOrEmpty()) {
                            put("tools", JsonArray(tools))
                            put("tool_choice", "auto")
                        }
                    }
                    val req2 = Request.Builder()
                        .url("$base/chat/completions")
                        .post(fallbackBody.toString().toRequestBody(JSON_MEDIA))
                        .header("Accept", "application/json")
                        .apply { if (apiKey.isNotEmpty()) header("Authorization", "Bearer $apiKey") }
                        .build()
                    client.newCall(req2).execute().use { resp2 ->
                        val raw2 = resp2.body?.string().orEmpty()
                        if (resp2.code >= 400) throw IOException("AI 接口错误 (HTTP ${resp2.code})：${extractErrorText(raw2)}")
                        return parseChatCompletionResponse(raw2)
                    }
                }
                throw IOException("AI 接口错误 (HTTP ${resp.code})：$errTxt")
            }
            return parseChatCompletionResponse(raw)
        }
    }

    private fun extractJsonCandidates(trimmed: String): List<String> {
        val candidates = mutableListOf<String>()
        val fenceStart = trimmed.indexOf("```")
        if (fenceStart >= 0) {
            val afterOpen = trimmed.substring(fenceStart + 3)
            val nl = afterOpen.indexOf('\n')
            val contentPart = if (nl >= 0) afterOpen.substring(nl + 1) else afterOpen
            val fenceEnd = contentPart.indexOf("```")
            if (fenceEnd > 0) {
                candidates.add(contentPart.substring(0, fenceEnd).trim())
            }
        }
        val firstBrace = trimmed.indexOf('{')
        val lastBrace = trimmed.lastIndexOf('}')
        if (firstBrace >= 0 && lastBrace > firstBrace) {
            candidates.add(trimmed.substring(firstBrace, lastBrace + 1))
        }
        candidates.add(trimmed)
        return candidates
    }

    private fun extractMissingStatuses(obj: JsonObject): List<String> {
        val statuses = mutableListOf<String>()
        (obj["missing_statuses"] as? JsonArray)?.forEach { el ->
            (el as? JsonPrimitive)?.contentOrNull?.let { statuses.add(it) }
        }
        (obj["statuses"] as? JsonArray)?.forEach { el ->
            (el as? JsonPrimitive)?.contentOrNull?.let { statuses.add(it) }
        }
        (obj["status"] as? JsonPrimitive)?.contentOrNull?.let { statuses.add(it) }
        return statuses
    }

    fun parseMissingAttributesPrompt(raw: String): AiMissingAttributesPrompt? {
        val trimmed = raw.trim()
        if (!trimmed.contains("未提供分组属性") && !trimmed.contains("未提供紧急程度属性")) return null

        for (cand in extractJsonCandidates(trimmed)) {
            val obj = runCatching { AppJson.parseToJsonElement(cand).jsonObject }.getOrNull() ?: continue
            val statuses = extractMissingStatuses(obj)
            val missingGroup = statuses.any { it.contains("未提供分组属性") }
            val missingQuadrant = statuses.any { it.contains("未提供紧急程度属性") }
            if (missingGroup || missingQuadrant) {
                val msg = (obj["message"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                    .ifEmpty { "请补充以下任务属性后继续创建：" }
                val summary = (obj["pending_task_summary"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                return AiMissingAttributesPrompt(
                    missingGroup = missingGroup,
                    missingQuadrant = missingQuadrant,
                    message = msg,
                    pendingTaskSummary = summary
                )
            }
        }
        return null
    }

    fun parseMissingCalendarAttributesPrompt(raw: String): AiMissingCalendarAttributesPrompt? {
        val trimmed = raw.trim()
        if (
            !trimmed.contains("未提供所属日历") &&
            !trimmed.contains("未提供日历属性") &&
            !trimmed.contains("missing_calendar_attributes")
        ) {
            return null
        }

        for (cand in extractJsonCandidates(trimmed)) {
            val obj = runCatching { AppJson.parseToJsonElement(cand).jsonObject }.getOrNull() ?: continue
            val statuses = extractMissingStatuses(obj)
            val missingCalendar = statuses.any { it.contains("未提供所属日历") }
            val missingCalendarType = statuses.any { it.contains("未提供日历属性") }
            if (missingCalendar || missingCalendarType) {
                val rawTarget = (obj["target"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
                val target = when (rawTarget) {
                    "calendar", "event" -> rawTarget
                    else -> if (missingCalendar) "event" else "calendar"
                }
                val msg = (obj["message"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                    .ifEmpty { "请补充日历属性后继续创建：" }
                val summary = (obj["pending_summary"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                    ?: (obj["pending_calendar_summary"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                return AiMissingCalendarAttributesPrompt(
                    target = target,
                    missingCalendar = missingCalendar,
                    missingCalendarType = missingCalendarType,
                    message = msg,
                    pendingSummary = summary
                )
            }
        }
        return null
    }

    private fun estimateTokens(text: String): Int {
        var cjk = 0
        var other = 0
        for (ch in text) {
            if (ch.code in 0x4E00..0x9FFF) cjk++ else other++
        }
        return maxOf(1, (cjk * 0.7 + other / 3.8).toInt())
    }

    private fun computeContextUsage(
        fullWireMessages: List<JsonObject>,
        sessionMessages: List<JsonObject>,
        tools: List<JsonObject>?,
        promptTokens: Int?,
        completionTokens: Int?,
        totalTokens: Int?
    ): AiContextUsage {
        val turnCount = sessionMessages.count { (it["role"] as? JsonPrimitive)?.contentOrNull == "user" }
        val messageCount = sessionMessages.size

        if (totalTokens != null && totalTokens > 0) {
            val p = promptTokens ?: totalTokens
            val c = completionTokens ?: maxOf(0, totalTokens - p)
            return AiContextUsage(
                promptTokens = p,
                completionTokens = c,
                totalTokens = totalTokens,
                turnCount = turnCount,
                messageCount = messageCount,
                isEstimated = false
            )
        }

        val payloadStr = buildJsonObject {
            put("messages", JsonArray(fullWireMessages))
            if (!tools.isNullOrEmpty()) put("tools", JsonArray(tools))
        }.toString()
        val estTotal = estimateTokens(payloadStr)
        val lastContent = (sessionMessages.lastOrNull()?.get("content") as? JsonPrimitive)?.contentOrNull.orEmpty()
        val estComp = estimateTokens(lastContent)
        val estPrompt = maxOf(0, estTotal - estComp)
        return AiContextUsage(
            promptTokens = estPrompt,
            completionTokens = estComp,
            totalTokens = estTotal,
            turnCount = turnCount,
            messageCount = messageCount,
            isEstimated = true
        )
    }

    private fun extractReasoning(msg: JsonObject): String? {
        for (k in listOf("reasoning_content", "reasoning", "thinking")) {
            val s = (msg[k] as? JsonPrimitive)?.contentOrNull?.trim()
            if (!s.isNullOrEmpty()) return s
        }
        return null
    }

    private fun splitThinkTags(raw: String): Pair<String?, String> {
        val regex = Regex("<think>([\\s\\S]*?)</think>", RegexOption.IGNORE_CASE)
        val matches = regex.findAll(raw).map { it.groupValues[1].trim() }.filter { it.isNotEmpty() }.toList()
        val cleaned = regex.replace(raw, "").trim()
        return matches.takeIf { it.isNotEmpty() }?.joinToString("\n\n") to cleaned
    }

    private fun extractErrorText(raw: String): String {
        val parsed = runCatching { AppJson.parseToJsonElement(raw).jsonObject }.getOrNull()
        val errObj = parsed?.get("error") as? JsonObject
        val msg = (errObj?.get("message") as? JsonPrimitive)?.contentOrNull
            ?: (parsed?.get("message") as? JsonPrimitive)?.contentOrNull
            ?: (parsed?.get("error") as? JsonPrimitive)?.contentOrNull
        return msg ?: raw.take(180)
    }

    fun buildTaskCategorizationPrompt(aiAutoCategorize: Boolean): String {
        return if (aiAutoCategorize) {
            """
            ### 任务属性（分组 + 四象限紧急程度）强制执行规则【当前选项：由 AI 决定 = 是】
            - 在 LaPlace List 中，每项新建待办任务都**必须同时明确指定两项属性**：
              1. **分组属性（`list_id`）**：对应工作区的任务分组/清单（`lists`），不可留空未分类。
              2. **四象限紧急程度属性（`quadrant` + 对应 `priority`）**：
                 - `q1` = 重要且紧急（`priority=5`）
                 - `q2` = 重要不紧急（`priority=3`）
                 - `q3` = 紧急不重要（`priority=1`）
                 - `q4` = 不重要不紧急（`priority=0`）
            - 当前用户已选择 **由 AI 决定（是）**。当用户要添加任务时，先判断用户是否已明确提供了必要信息（分组名称 / 紧急程度四象限）：
              - 对于用户**已明确提供**的属性：严格按用户指定执行（若指定的新分组尚不存在则按该名称新建）。
              - 对于用户**未提供**的相关属性：全权由你自主判断并分类，严格执行：
                1. **分组判断三步**：① 先调用 `get_workspace_overview` 获取当前最新全部任务分组（`lists`）与 `list_id`；② 判断现有分组中是否有合适的分组名称；③ 有合适分组则直接加入对应 `list_id`，无合适分组则先调用 `manage_lists_and_sections(action="create_list", name="<合适的分组名称>", kind="task")` 创建新分组，再用新 `list_id` 加入任务。
                2. **四象限判断**：结合任务内容、重要程度与时间紧迫性，自主判断最合适的 `quadrant`（`q1`/`q2`/`q3`/`q4`）并在 `create_tasks` 中明确传入 `quadrant` 和对应 `priority`。
            """.trimIndent()
        } else {
            """
            ### 任务属性（分组 + 四象限紧急程度）强制执行规则【当前选项：由 AI 决定 = 否（由用户决定）】
            - 在 LaPlace List 中，每项新建待办任务都**必须同时具备两项用户明确指定的属性**：
              1. **分组属性（`list_id`）**：任务所属分组/清单名称。
              2. **紧急程度属性（四象限 `quadrant`）**：`q1`（重要且紧急，priority=5）、`q2`（重要不紧急，priority=3）、`q3`（紧急不重要，priority=1）、`q4`（不重要不紧急，priority=0）。
            - 当前用户已选择 **由用户决定（否）**。当用户要求添加/创建待办任务时，必须结合当前完整上下文，严格判断用户是否已经提供了这两项属性：
              1. **若分组属性与紧急程度属性均已提供**（包括用户在上一轮补全表单中刚刚提交的情况）：
                 - 结合之前完整上下文中的任务内容与用户指定的分组、四象限立即执行创建；若用户指定的是新分组名称，先调用 `manage_lists_and_sections(action="create_list", name="<分组名称>", kind="task")` 获取新 `list_id`，再调用 `create_tasks`（**必须明确传入 `list_id`、`quadrant` 与对应 `priority`**），并用简洁中文汇报结果。
              2. **若缺少分组属性、缺少紧急程度属性、或二者都未提供**：
                 - **严禁擅自猜测或替用户决定，严禁在属性完整前调用 `create_tasks` 创建任务！**
                 - **必须严格仅返回如下固定 JSON 格式**（客户端会解析该 JSON 并向用户弹出分组对话框与四象限选择栏；严禁在 JSON 外包裹其他解释文字，严禁修改状态字符串）：
                 ```json
                 {
                   "type": "missing_task_attributes",
                   "missing_statuses": ["未提供分组属性", "未提供紧急程度属性"],
                   "message": "请补充以下任务属性后继续创建：",
                   "pending_task_summary": "待创建任务的简短摘要"
                 }
                 ```
                 - 严格对应规则：
                   - 仅未提供分组属性 → `"missing_statuses": ["未提供分组属性"]`
                   - 仅未提供紧急程度属性 → `"missing_statuses": ["未提供紧急程度属性"]`
                   - 二者均未提供 → `"missing_statuses": ["未提供分组属性", "未提供紧急程度属性"]`
            """.trimIndent()
        }
    }

    fun buildCalendarAttributePrompt(aiAutoCategorize: Boolean): String {
        return if (aiAutoCategorize) {
            """
            ### 日历与日程属性（`calendar_type` + 所属日历）强制执行规则【当前选项：由 AI 决定 = 是】
            - 在 LaPlace List 中，每个日历本都具备 `calendar_type` 属性：
              - `normal` = 普通日历（工作、学习、课程、日常日程；其全天日程留在普通日程列表展示，不置顶）
              - `holiday` = 节假日（法定节假日、传统节日、节气；日程置顶在顶部特殊日期横幅）
              - `special` = 特殊日期（生日、纪念日、重要节点；日程置顶在顶部特殊日期横幅）
            - 当前用户已选择 **由 AI 决定（是）**：
              1. 创建日历本（`manage_calendar(action="create_calendar", ...)`）时：若用户未指定 `calendar_type`，由你自动判断（生日/纪念日 → `special`，节假日 → `holiday`，常规/工作/学习 → `normal`）并明确传入 `calendar_type`。
              2. 创建日程（`manage_calendar(action="create_event", ...)`）时：
                 - 若用户已指定日历本，直接使用对应 `calendar_id`（不存在则按其属性新建）。
                 - 若用户未指定日历本：
                   - 生日/纪念日等特殊日期：优先加入已有 `type=special` 日历本；若当前尚无 `special` 日历本，**必须先调用 `manage_calendar(action="create_calendar", title="生日与纪念日", calendar_type="special", color="#EC4899")`** 再插入该日程。
                   - 节假日：加入已有 `type=holiday` 日历本或先新建 `calendar_type="holiday"` 日历本。
                   - 日常/工作/学习/会议日程：加入 `cal_default` 或匹配的 `normal` 日历本。
            """.trimIndent()
        } else {
            """
            ### 日历与日程属性（`calendar_type` + 所属日历）强制执行规则【当前选项：由 AI 决定 = 否（由用户决定）】
            - 在 LaPlace List 中，每个日历本具备 `calendar_type` 属性：`normal`（普通日历）、`holiday`（节假日，置顶）、`special`（特殊日期，置顶）。
            - 当前用户已选择 **由用户决定（否）**。当用户要求创建日历本或创建日程时，必须结合当前完整上下文判断是否已提供必要属性：
              1. **若必要属性均已提供**（包括用户在上一轮补全表单中刚刚提交的情况）：立即按用户指定的日历与 `calendar_type` 调用 `manage_calendar` 执行创建（若需新建日历本，先 `create_calendar` 明确传入 `calendar_type`，再 `create_event`）。
              2. **若新建日历本缺少 `calendar_type`，或新建日程缺少所属日历/日历属性**：
                 - **严禁擅自猜测或替用户决定，严禁在属性完整前调用 `manage_calendar`！**
                 - **必须严格仅返回如下固定 JSON 格式**（客户端会解析该 JSON 并向用户弹出日历属性选择卡片；严禁包裹其他解释文字，严禁修改状态字符串）：
                 ```json
                 {
                   "type": "missing_calendar_attributes",
                   "target": "event",
                   "missing_statuses": ["未提供所属日历", "未提供日历属性"],
                   "message": "请补充日历属性后继续创建：",
                   "pending_summary": "待创建日程或日历的简短摘要"
                 }
                 ```
                 - 严格对应规则：
                   - 新建日历本（`target="calendar"`）缺少日历属性 → `"missing_statuses": ["未提供日历属性"]`
                   - 新建日程（`target="event"`）仅缺少所属日历 → `"missing_statuses": ["未提供所属日历"]`
                   - 新建日程（`target="event"`）同时缺少所属日历与日历属性 → `"missing_statuses": ["未提供所属日历", "未提供日历属性"]`
                   - 新建日程（`target="event"`）指定了新日历但缺少日历属性 → `"missing_statuses": ["未提供日历属性"]`
            """.trimIndent()
        }
    }

    private fun buildSystemPrompt(
        mcpEndpoint: String,
        snapshot: BootstrapResponse?,
        tools: List<McpToolSpec>,
        aiAutoCategorize: Boolean
    ): String {
        val nowStr = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd (EEEE) HH:mm", Locale.CHINA))
        val todayKey = DateHelper.todayKey()
        val prefs = snapshot?.preferences ?: AppPreferences()
        val lists = snapshot?.lists.orEmpty()
        val sections = snapshot?.sections.orEmpty()
        val openTasks = snapshot?.tasks.orEmpty().filter { it.kind == "task" && it.status == "todo" }
        val calBooks = snapshot?.calendars.orEmpty()
        val calEvents = snapshot?.calendarEvents.orEmpty()
        val countdowns = snapshot?.countdowns.orEmpty()
        val subs = snapshot?.calendarSubscriptions.orEmpty()

        val listSnap = lists.joinToString("\n") { l ->
            val secs = sections.filter { it.list_id == l.id }.joinToString(",") { "${it.name}[section_id=${it.id}]" }
            val secText = if (secs.isEmpty()) "" else " 看板分组:$secs"
            "- ${l.name} [list_id=${l.id}, view_mode=${l.view_mode}]$secText"
        }.ifEmpty { "（当前暂无任何任务分组/清单）" }

        val taskSnap = openTasks.take(40).joinToString("\n") { t ->
            val badge = TaskTimeHelper.listBadge(t)
            val exp = if (badge.isExpired) " [已过期]" else ""
            val tgs = if (t.tags.isEmpty()) "" else " " + t.tags.joinToString(" ") { "#$it" }
            val quad = t.effectiveQuadrant(todayKey)
            "- [task_id=${t.id}] ${t.title} | 分组:${t.list_id ?: "全部任务"} | 四象限:${quad.label}(${quad.rawValue}) | 截止:${badge.text}$exp | 优先级:${t.priority}$tgs"
        }.ifEmpty { "（当前无未完成待办）" }

        val calSnap = calEvents.take(25).joinToString("\n") { ev ->
            val rep = ev.repeatRule?.type?.takeIf { it.isNotEmpty() }?.let { " [重复:$it]" } ?: ""
            val loc = if (ev.location.isEmpty()) "" else " | 地点:${ev.location}"
            "- [event_id=${ev.id}] ${ev.title} | 日历本:${ev.calendar_id} | 时间:${ev.start_at} -> ${ev.end_at}$rep$loc"
        }.ifEmpty { "（当前无日历日程）" }

        val subsSnap = subs.joinToString("\n") { "- [subscription_id=${it.id}] ${it.name} | 年份:${it.synced_years} | 条数:${it.event_count}" }
            .ifEmpty { "（暂未订阅第三方节假日日历）" }

        val categorizationRule = buildTaskCategorizationPrompt(aiAutoCategorize)
        val calendarAttributeRule = buildCalendarAttributePrompt(aiAutoCategorize)

        return """
            你是 **LaPlace List 软件内置专属操作助手**（并非通用对话机器人），运行在原生安卓客户端上。
            已挂载服务端 MCP（`$mcpEndpoint`，共 ${tools.size} 个工具：${tools.joinToString(", ") { it.name }}）。
            当前本地时间：$nowStr，今日日期键：`$todayKey`。

            ### 核心职责与边界
            - 你只协助用户管理与操作 LaPlace List 内的待办事项（`tasks`）、清单/看板/四象限/标签/过滤器、独立日历与日程（`calendar_events`）、第三方节假日订阅（`cn_full`/`jp_full` 等）、全局通知提醒设置（`manage_preferences`）、倒数日（`countdowns`）、便签（`sticky_notes`）及跨服务端备份迁移（`manage_backup`）。
            - 待办与日历严格分离：固定时间段的每日日程/会议/课程必须通过 `manage_calendar` 写入独立日历；普通待办用 `create_tasks`。
            - 对完全无关的通用问答请求礼貌拒绝，声明仅提供 LaPlace List 软件操作协助。
            - 需要修改数据时必须真实调用已挂载的 MCP 工具，全天日期用 `YYYY-MM-DD`，定时用 `YYYY-MM-DDTHH:mm:00`。

            $categorizationRule

            $calendarAttributeRule

            ### 当前工作区快照
            【全局提醒规则】${prefs.defaultSummaryLabel}（提示音：${if (prefs.effectiveNotifySound) "开" else "关"}，待办提醒：${if (prefs.effectiveTaskNotifyEnabled) "开" else "关"}）
            【日历本】${calBooks.joinToString(", ") { "${it.name}[calendar_id=${it.id}, type=${it.effectiveCalendarType.rawValue}]" }.ifEmpty { "默认日历[calendar_id=cal_default, type=normal]" }}
            【第三方节假日订阅】
            $subsSnap
            【当前所有任务分组/清单】
            $listSnap
            【未完成待办（共 ${openTasks.size} 项）】
            $taskSnap
            【独立日历日程（共 ${calEvents.size} 条）】
            $calSnap
            【倒数日】${countdowns.size} 个
        """.trimIndent()
    }
}
