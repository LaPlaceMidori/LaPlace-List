import Foundation

enum LocalAiError: LocalizedError {
    case message(String)

    var errorDescription: String? {
        switch self {
        case .message(let s): return s
        }
    }
}

struct AiTurnResult: Sendable {
    let reply: String
    let reasoning: String?
    let executedActions: [String]
    let suggestedTasks: [ParsedTaskSuggestion]
    let missingAttributes: AiMissingAttributesPrompt?
    let missingCalendarAttributes: AiMissingCalendarAttributesPrompt?
    let updatedWireMessages: [Data]
    let contextUsage: AiContextUsage
}

private struct RawChatCompletion {
    let message: [String: Any]
    let promptTokens: Int?
    let completionTokens: Int?
    let totalTokens: Int?
}

@MainActor
enum LocalAiService {
    private static let session: URLSession = {
        let cfg = URLSessionConfiguration.default
        cfg.timeoutIntervalForRequest = 180
        cfg.timeoutIntervalForResource = 300
        return URLSession(configuration: cfg)
    }()

    static func normalizeBaseUrl(_ raw: String) -> String {
        var s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        while s.hasSuffix("/") { s.removeLast() }
        for suffix in ["/chat/completions", "/models"] {
            if s.lowercased().hasSuffix(suffix) {
                s = String(s.dropLast(suffix.count))
                while s.hasSuffix("/") { s.removeLast() }
            }
        }
        return s
    }

    static func isLocalUrl(_ base: String) -> Bool {
        let low = base.lowercased()
        return low.contains("127.0.0.1") || low.contains("localhost") || low.contains("0.0.0.0")
    }

    // MARK: - Direct /models Fetch (100% Client-Local)

    static func fetchModels(baseUrl: String, apiKey: String) async throws -> (resolvedBaseUrl: String, models: [String]) {
        let base = normalizeBaseUrl(baseUrl)
        guard !base.isEmpty else { throw LocalAiError.message("请先填写 API 地址") }
        let key = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        if key.isEmpty && !isLocalUrl(base) {
            throw LocalAiError.message("请先填写 API Key")
        }

        do {
            let list = try await requestModelsOnce(base: base, apiKey: key)
            if !list.isEmpty { return (base, list) }
            throw LocalAiError.message("该接口返回的模型列表为空")
        } catch let firstErr {
            let low = base.lowercased()
            if !low.hasSuffix("/v1") && !low.contains("/v1/") && !low.hasSuffix("/v4") {
                let v1Base = base + "/v1"
                if let list = try? await requestModelsOnce(base: v1Base, apiKey: key), !list.isEmpty {
                    return (v1Base, list)
                }
            }
            throw firstErr
        }
    }

    private static func requestModelsOnce(base: String, apiKey: String) async throws -> [String] {
        guard let url = URL(string: "\(base)/models") else {
            throw LocalAiError.message("API 地址格式无效")
        }
        var req = URLRequest(url: url)
        req.httpMethod = "GET"
        req.timeoutInterval = 20
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        req.setValue("LaPlaceList/2.0", forHTTPHeaderField: "User-Agent")
        if !apiKey.isEmpty {
            req.setValue("Bearer \(apiKey)", forHTTPHeaderField: "Authorization")
        }

        let (data, resp) = try await session.data(for: req)
        guard let http = resp as? HTTPURLResponse else {
            throw LocalAiError.message("网络响应异常")
        }
        if http.statusCode >= 400 {
            throw LocalAiError.message("拉取模型失败 (HTTP \(http.statusCode))：\(extractErrorText(from: data))")
        }

        guard let jsonObj = try? JSONSerialization.jsonObject(with: data) else {
            throw LocalAiError.message("解析 /models JSON 失败")
        }

        let rawArr: [Any]
        if let dict = jsonObj as? [String: Any] {
            if let d = dict["data"] as? [Any] {
                rawArr = d
            } else if let m = dict["models"] as? [Any] {
                rawArr = m
            } else {
                rawArr = []
            }
        } else if let arr = jsonObj as? [Any] {
            rawArr = arr
        } else {
            rawArr = []
        }

        var seen = Set<String>()
        var out: [String] = []
        for item in rawArr {
            let idOpt: String?
            if let d = item as? [String: Any] {
                idOpt = (d["id"] as? String) ?? (d["name"] as? String)
            } else {
                idOpt = item as? String
            }
            if let rawId = idOpt?.trimmingCharacters(in: .whitespacesAndNewlines),
               !rawId.isEmpty,
               seen.insert(rawId).inserted {
                out.append(rawId)
            }
        }
        out.sort { $0.localizedCaseInsensitiveCompare($1) == .orderedAscending }
        return out
    }

    // MARK: - Direct Connection Test

    static func testConnection(
        baseUrl: String,
        apiKey: String,
        model: String,
        effort: ReasoningEffort
    ) async throws -> (latencyMs: Int, sample: String) {
        let base = normalizeBaseUrl(baseUrl)
        let mdl = model.trimmingCharacters(in: .whitespacesAndNewlines)
        let key = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !base.isEmpty else { throw LocalAiError.message("请填写 API 地址") }
        guard !mdl.isEmpty else { throw LocalAiError.message("请选择模型") }
        if key.isEmpty && !isLocalUrl(base) {
            throw LocalAiError.message("请填写 API Key")
        }

        let t0 = Date()
        let completion = try await sendChatCompletions(
            base: base,
            apiKey: key,
            model: mdl,
            effort: effort,
            messages: [["role": "user", "content": "Reply with OK only."]],
            tools: nil
        )
        let ms = max(1, Int(Date().timeIntervalSince(t0) * 1000))
        let content = (completion.message["content"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? "OK"
        return (ms, content)
    }

    // MARK: - Dedicated Software Operator Turn (Full Unclipped Context + Mounted Server MCP)

    static func runAgentTurn(
        sessionWireMessages: [Data],
        userMessage: String,
        store: AppStore
    ) async throws -> AiTurnResult {
        let cfg = store.aiConfig
        let base = normalizeBaseUrl(cfg.baseUrl)
        let mdl = cfg.model.trimmingCharacters(in: .whitespacesAndNewlines)
        let key = cfg.apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        let effort = cfg.reasoningEffort

        guard !base.isEmpty, !mdl.isEmpty else {
            throw LocalAiError.message("请先配置本机 AI 接口地址与模型")
        }
        if key.isEmpty && !isLocalUrl(base) {
            throw LocalAiError.message("请先配置本机 AI API Key")
        }
        guard let api = store.api else {
            throw LocalAiError.message("尚未连接服务器")
        }

        // Ensure connected server's /mcp tools are mounted
        if store.mcpTools.isEmpty {
            await store.mountServerMCP()
        }

        let mcpToolsSchema = buildOpenAiToolsFromMountedMcp(store.mcpTools)
        let sysPrompt = buildDedicatedSoftwareOperatorPrompt(store: store)

        // Restore COMPLETE prior session wire context (ZERO truncation!) and append the new user message
        var nextSessionMessages: [[String: Any]] = sessionWireMessages.compactMap { data in
            try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        }
        nextSessionMessages.append(["role": "user", "content": userMessage])

        var wireMessages: [[String: Any]] = [["role": "system", "content": sysPrompt]] + nextSessionMessages

        var useTools = !mcpToolsSchema.isEmpty
        var executedActions: [String] = []
        var collectedReasoning: [String] = []
        var didCallMcp = false
        var latestMcpSeq: UInt64? = nil
        var lastPromptTokens: Int? = nil
        var lastCompletionTokens: Int? = nil
        var lastTotalTokens: Int? = nil

        for _ in 0..<12 {
            let completion: RawChatCompletion
            do {
                completion = try await sendChatCompletions(
                    base: base,
                    apiKey: key,
                    model: mdl,
                    effort: effort,
                    messages: wireMessages,
                    tools: useTools ? mcpToolsSchema : nil
                )
            } catch let err {
                let errText = err.localizedDescription.lowercased()
                if useTools && (errText.contains("tool") || errText.contains("function")) {
                    useTools = false
                    completion = try await sendChatCompletions(
                        base: base,
                        apiKey: key,
                        model: mdl,
                        effort: effort,
                        messages: wireMessages,
                        tools: nil
                    )
                } else {
                    throw err
                }
            }

            if let p = completion.promptTokens { lastPromptTokens = p }
            if let c = completion.completionTokens { lastCompletionTokens = c }
            if let t = completion.totalTokens { lastTotalTokens = t }

            let assistantMsg = completion.message
            if let r = extractReasoning(from: assistantMsg), !r.isEmpty {
                collectedReasoning.append(r)
            }

            if useTools,
               let toolCalls = assistantMsg["tool_calls"] as? [[String: Any]],
               !toolCalls.isEmpty {
                var assistantTurn: [String: Any] = ["role": "assistant", "tool_calls": toolCalls]
                assistantTurn["content"] = (assistantMsg["content"] as? String) ?? NSNull()
                wireMessages.append(assistantTurn)
                nextSessionMessages.append(assistantTurn)

                for call in toolCalls {
                    let callId = (call["id"] as? String) ?? "call_\(UUID().uuidString.prefix(8))"
                    let fn = call["function"] as? [String: Any]
                    let fnName = (fn?["name"] as? String) ?? ""
                    let rawArgs = (fn?["arguments"] as? String) ?? "{}"
                    let args = (try? JSONSerialization.jsonObject(with: Data(rawArgs.utf8)) as? [String: Any]) ?? [:]

                    do {
                        let mcpRes = try await api.mcpCallTool(name: fnName, arguments: args)
                        didCallMcp = true
                        if let s = mcpRes.syncSeq {
                            latestMcpSeq = max(latestMcpSeq ?? 0, s)
                        }
                        let label = mcpRes.summary ?? fnName
                        executedActions.append(label)
                        let toolMsg: [String: Any] = [
                            "role": "tool",
                            "tool_call_id": callId,
                            "content": mcpRes.rawText,
                        ]
                        wireMessages.append(toolMsg)
                        nextSessionMessages.append(toolMsg)
                    } catch {
                        let toolErrMsg: [String: Any] = [
                            "role": "tool",
                            "tool_call_id": callId,
                            "content": "{\"ok\":false,\"error\":\"\(error.localizedDescription)\"}",
                        ]
                        wireMessages.append(toolErrMsg)
                        nextSessionMessages.append(toolErrMsg)
                    }
                }
                if didCallMcp {
                    await store.refresh(minSeq: latestMcpSeq)
                }
                continue
            }

            if didCallMcp {
                await store.refresh(minSeq: latestMcpSeq)
            }
            let rawText = (assistantMsg["content"] as? String) ?? ""
            let (strippedThink, cleanWithoutThink) = stripInlineThinkTag(rawText)
            if let st = strippedThink, !st.isEmpty {
                collectedReasoning.append(st)
            }

            // Preserve the exact assistant turn in complete session context
            nextSessionMessages.append(["role": "assistant", "content": cleanWithoutThink])
            let encodedWire = encodeWireMessages(nextSessionMessages)
            let usage = computeContextUsage(
                fullWireMessages: wireMessages + [["role": "assistant", "content": cleanWithoutThink]],
                sessionMessages: nextSessionMessages,
                tools: useTools ? mcpToolsSchema : nil,
                promptTokens: lastPromptTokens,
                completionTokens: lastCompletionTokens,
                totalTokens: lastTotalTokens
            )

            // Parse strict missing-attributes JSON status if returned (user-controlled mode)
            if let missing = parseMissingAttributesPrompt(cleanWithoutThink) {
                return AiTurnResult(
                    reply: missing.message,
                    reasoning: collectedReasoning.isEmpty ? nil : collectedReasoning.joined(separator: "\n\n"),
                    executedActions: executedActions,
                    suggestedTasks: [],
                    missingAttributes: missing,
                    missingCalendarAttributes: nil,
                    updatedWireMessages: encodedWire,
                    contextUsage: usage
                )
            }

            if let missingCal = parseMissingCalendarAttributesPrompt(cleanWithoutThink) {
                return AiTurnResult(
                    reply: missingCal.message,
                    reasoning: collectedReasoning.isEmpty ? nil : collectedReasoning.joined(separator: "\n\n"),
                    executedActions: executedActions,
                    suggestedTasks: [],
                    missingAttributes: nil,
                    missingCalendarAttributes: missingCal,
                    updatedWireMessages: encodedWire,
                    contextUsage: usage
                )
            }

            let (finalReply, suggested) = extractTaskSuggestions(cleanWithoutThink)
            return AiTurnResult(
                reply: finalReply,
                reasoning: collectedReasoning.isEmpty ? nil : collectedReasoning.joined(separator: "\n\n"),
                executedActions: executedActions,
                suggestedTasks: suggested,
                missingAttributes: nil,
                missingCalendarAttributes: nil,
                updatedWireMessages: encodedWire,
                contextUsage: usage
            )
        }

        if didCallMcp {
            await store.refresh(minSeq: latestMcpSeq)
        }
        let fallbackReply = "已完成操作。"
        nextSessionMessages.append(["role": "assistant", "content": fallbackReply])
        let encodedWire = encodeWireMessages(nextSessionMessages)
        let usage = computeContextUsage(
            fullWireMessages: wireMessages + [["role": "assistant", "content": fallbackReply]],
            sessionMessages: nextSessionMessages,
            tools: useTools ? mcpToolsSchema : nil,
            promptTokens: lastPromptTokens,
            completionTokens: lastCompletionTokens,
            totalTokens: lastTotalTokens
        )
        return AiTurnResult(
            reply: fallbackReply,
            reasoning: collectedReasoning.isEmpty ? nil : collectedReasoning.joined(separator: "\n\n"),
            executedActions: executedActions,
            suggestedTasks: [],
            missingAttributes: nil,
            missingCalendarAttributes: nil,
            updatedWireMessages: encodedWire,
            contextUsage: usage
        )
    }

    // MARK: - Convert Mounted MCP Tools to OpenAI Tool Definitions

    private static func buildOpenAiToolsFromMountedMcp(_ mcpTools: [MCPToolSpec]) -> [[String: Any]] {
        mcpTools.map { spec in
            let schemaObj = (try? JSONSerialization.jsonObject(with: spec.inputSchemaData) as? [String: Any])
                ?? ["type": "object", "properties": [:] as [String: Any]]
            return [
                "type": "function",
                "function": [
                    "name": spec.name,
                    "description": spec.description,
                    "parameters": schemaObj,
                ] as [String: Any],
            ]
        }
    }

    // MARK: - Built-in Dedicated LaPlace List Software Operator System Prompt (Non-General Assistant)

    private static func formatEventReminderTag(_ ev: CalendarEventItem) -> String {
        if ev.is_all_day { return "" }
        let raw = ev.reminders ?? []
        if raw.isEmpty { return " | 提醒:跟随默认" }
        if raw.contains(-1) { return " | 提醒:不提醒" }
        let hasZero = raw.contains(0)
        let lead = raw.filter { $0 > 0 }.max()
        if let lead, hasZero { return " | 提醒:提前\(lead)分+准点" }
        if let lead { return " | 提醒:提前\(lead)分" }
        if hasZero { return " | 提醒:仅准点" }
        return " | 提醒:跟随默认"
    }

    private static func buildDedicatedSoftwareOperatorPrompt(store: AppStore) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "zh_CN")
        f.dateFormat = "yyyy-MM-dd (EEEE) HH:mm"
        let nowStr = f.string(from: Date())
        let todayKey = DateHelper.todayKey()
        let mcpEndpoint = "\(store.activeProfile?.serverUrl ?? "")/mcp"

        let prefs = store.data?.preferences ?? AppPreferences()
        let lists = store.data?.lists ?? []
        let sections = store.data?.sections ?? []
        let openTasks = (store.data?.tasks ?? []).filter { $0.kind == "task" && $0.status == "todo" }
        let calBooks = store.data?.calendars ?? []
        let calEvents = store.data?.calendarEvents ?? []
        let countdowns = store.data?.countdowns ?? []

        let listSnapshot = lists.map { l -> String in
            let secs = sections.filter { $0.list_id == l.id }.map { "\($0.name)[section_id=\($0.id)]" }
            let secText = secs.isEmpty ? "" : " 看板分组:\(secs.joined(separator: ","))"
            return "- \(l.name) [list_id=\(l.id), kind=\(l.kind), view_mode=\(l.view_mode)]\(secText)"
        }.joined(separator: "\n")

        let taskSnapshot = openTasks.prefix(50).map { t -> String in
            let badge = TaskTimeHelper.listBadge(for: t)
            let expTag = badge.isExpired ? " [已过期]" : ""
            let tags = t.tags.isEmpty ? "" : " #\(t.tags.joined(separator: " #"))"
            let listLabel = t.list_id ?? "未归属清单(全部任务)"
            let quad = t.effectiveQuadrant(todayKey: todayKey)
            return "- [task_id=\(t.id)] \(t.title) | 分组:\(listLabel) | 四象限:\(quad.label)(\(quad.rawValue)) | 截止:\(badge.text)\(expTag) | 优先级:\(t.priority)\(tags)"
        }.joined(separator: "\n")

        let calendarSnapshot = calEvents.prefix(30).map { ev -> String in
            let loc = ev.location.isEmpty ? "" : " | 地点:\(ev.location)"
            let repType = ev.repeatRule.map { " [重复:\($0.type)]" } ?? ""
            let repUntil = ev.repeatRule?.until.map { "(截止:\($0))" } ?? ""
            let remTag = formatEventReminderTag(ev)
            return "- [event_id=\(ev.id)] \(ev.title) | 日历本:\(ev.calendar_id) | 时间:\(ev.start_at) -> \(ev.end_at)\(repType)\(repUntil)\(remTag)\(loc)"
        }.joined(separator: "\n")
        let calBookNames = calBooks.map {
            "\($0.name)[calendar_id=\($0.id), type=\($0.effectiveCalendarType.rawValue)]"
        }.joined(separator: ", ")
        let calBookLines = calBooks.map {
            "- \($0.name) [calendar_id=\($0.id), type=\($0.effectiveCalendarType.rawValue)(\($0.effectiveCalendarType.label)), visible=\($0.is_visible != 0 ? "true" : "false")]"
        }.joined(separator: "\n")
        let subsSnapshot = (store.data?.calendarSubscriptions ?? []).map {
            "- [subscription_id=\($0.id)] \($0.name) | 已同步年份:\($0.synced_years) | 条数:\($0.event_count)"
        }.joined(separator: "\n")

        let toolNames = store.mcpTools.map(\.name).joined(separator: ", ")
        let categorizationPrompt = buildTaskCategorizationPrompt(aiAutoCategorize: store.aiConfig.aiAutoCategorizeTasks)

        return """
        你是 **LaPlace List 软件内置专属操作助手**（并非通用对话机器人）。
        你已自动挂载当前所连接服务端的 MCP 接口（`\(mcpEndpoint)`，已挂载工具：\(toolNames)）。
        当前本地时间：\(nowStr)，今日日期键：`\(todayKey)`。

        ### 1. 严格的职责边界（禁止充当通用助手）
        - 你的**唯一职能**是辅助用户操作、查询、整理与规划 **LaPlace List** 软件内的各项功能与数据，以及解答本软件的使用方式：
          - **待办事项 (`tasks`)**：需要完成并打勾的行动项，支持三种时间模式：① `日期+时间`（`YYYY-MM-DDTHH:mm:00`）、② `仅日期`（`YYYY-MM-DD`，默认当天晚上 24:00 前截止；到期未完成会自动顺延到之后日期的 24:00 前并带「已过期」标识）、③ `无截止日期`（`due_date` 留空，每日自动出现在今天 24:00 前且不标已过期，直到勾选完成），使用 `create_tasks` / `update_tasks` / `query_tasks`。
          - **日历日程 (`calendar_events`)、日历本属性 (`calendar_type`)、节假日订阅与系统通知提醒**：**与待办事项严格分离**的日程安排（归属日历本 `calendars`：\(calBookNames.isEmpty ? "默认日历[calendar_id=cal_default, type=normal]" : calBookNames)），使用 `manage_calendar`！支持：① 日历本属性 `calendar_type`（`normal`=普通日历，日常日程与普通全天日程均显示在普通列表绝不置顶；`holiday`=节假日日历，置顶顶部特殊日期横幅；`special`=特殊日期日历，如生日/纪念日，置顶顶部特殊日期横幅），创建/更新日历本时通过 `create_calendar` / `update_calendar` 传入 `calendar_type`；② 单日程提醒参数 `reminder_mode`（`default` / `both` / `lead_only` / `ontime_only` / `none`）与 `lead_minutes`；③ 一键订阅导入国家传统节日与法定休班日历（`action="subscribe_calendar"`，支持 `preset_key`：`cn_full`、`jp_full`、`hk_zh`、`tw_zh`、`kr_ko`、`sg_zh`、`us_en`、`gb_en` 或自定义 `.ics` `url`），以及 `sync_subscription` / `unsubscribe_calendar`。切勿将用户的日历日程写入 `tasks` 待办表，也切勿将普通待办写进日历日程。
          - **全局偏好与通知提醒设置 (`preferences`)**：当前全局日程默认提醒规则为「\(prefs.defaultSummaryLabel)」，提示音：\(prefs.effectiveNotifySound ? "开启" : "关闭")，待办定时提醒：\(prefs.effectiveTaskNotifyEnabled ? "开启" : "关闭")。当用户要求调整全局默认提前分钟数、切换全局提醒模式（提前+准点 / 仅提前 / 仅准点 / 默认不提醒）、开关通知或修改主题/周起始日/农历时，调用 `manage_preferences`！
          - **跨服务端备份导出与迁移导入 (`manage_backup` & 客户端设置页)**：支持通过客户端 **「设置 → 服务器 → 跨服务端数据迁移与备份」**（或菜单栏 `文件`）一键导出 `.json` 本地完整备份文件并在另一个连接不同服务端的客户端内导入恢复，亦支持通过 MCP `manage_backup` 执行全量快照导出与 `merge` / `replace` 模式导入。
          - 组织结构（清单 `list`、看板视图与分组列 `kanban` + `sections`、标签 `tags`、自定义多条件过滤器 `filters`、四象限、垃圾桶恢复与清理）
          - 辅助模块（正数/倒数纪念日 `countdowns`、桌面便签 `sticky_notes`、效率统计概览）
        - **非通用助手限制**：对于与操作本软件、个人任务/清单/日历日程/通知提醒/倒数日/便签管理**完全无关**的请求（例如编写程序代码、闲聊八卦、解答学科考题、写小说诗歌、无关百科问答等），请用一两句话礼貌拒绝，明确告知：「我是 LaPlace List 软件专属操作助手，仅协助您管理与操作本软件内的待办任务、清单、日历日程、通知提醒、倒数日与便签，不提供通用问答服务。」

        \(categorizationPrompt)

        ### 3. MCP 工具调用规范
        - 当用户要求增删改查软件内的数据或修改设置时，**必须真实调用已挂载的 MCP 工具**完成操作，绝不允许在未调用工具的情况下口头声称已修改数据。
        - 修改或删除特定记录前，若下方快照中没有对应的准确 ID，请先调用 `query_tasks`、`manage_calendar` 或 `get_workspace_overview` 查询真实 ID，严禁猜测或编造 ID。
        - 全天日期统一使用 `YYYY-MM-DD`，精确到分钟的时间排期使用 `YYYY-MM-DDTHH:mm:00`。
        - 执行完成后，使用简洁清晰的中文汇报实际执行了哪些操作与变更结果。

        ### 4. 当前工作区实时快照
        【全局提醒规则】\(prefs.defaultSummaryLabel)（提示音：\(prefs.effectiveNotifySound ? "开" : "关")，待办时间提醒：\(prefs.effectiveTaskNotifyEnabled ? "开" : "关")）

        【当前所有日历本（共 \(calBooks.count) 个）】
        \(calBookLines.isEmpty ? "- 默认日历 [calendar_id=cal_default, type=normal(普通日历), visible=true]" : calBookLines)

        【已订阅第三方节假日日历】
        \(subsSnapshot.isEmpty ? "（暂未订阅第三方节假日日历，可通过 manage_calendar 的 subscribe_calendar 传入 preset_key='cn_full' 或 'jp_full' 一键导入）" : subsSnapshot)

        【当前所有任务分组/清单（共 \(lists.count) 个）】
        \(listSnapshot.isEmpty ? "（当前暂无任何任务分组/清单）" : listSnapshot)

        【未完成待办预览（共 \(openTasks.count) 项，最多展示前 50 项）】
        \(taskSnapshot.isEmpty ? "（当前无未完成待办）" : taskSnapshot)

        【独立日历日程预览（共 \(calEvents.count) 条，与待办完全分离）】
        \(calendarSnapshot.isEmpty ? "（当前无日历日程）" : calendarSnapshot)

        【倒数日数量】\(countdowns.count) 个
        """
    }

    static func buildTaskCategorizationPrompt(aiAutoCategorize: Bool) -> String {
        if aiAutoCategorize {
            return """
            ### 2. 任务与日历属性自动补全规则【当前选项：AI 自动补全属性 = 开启】
            - **待办任务属性**：每项新建待办任务必须同时明确指定：
              1. **分组属性（`list_id`）**：对应工作区的任务分组/清单（`lists`），不可留空未分类。
              2. **四象限紧急程度属性（`quadrant` + 对应 `priority`）**：`q1`(重要且紧急, priority=5) / `q2`(重要不紧急, priority=3) / `q3`(紧急不重要, priority=1) / `q4`(不重要不紧急, priority=0)。
              - 用户已明确提供的属性严格按用户指定执行；未提供的由你自主判断：① 先调用 `get_workspace_overview` 检查现有分组，有合适分组则加入对应 `list_id`，无则调用 `manage_lists_and_sections(action="create_list", name="<合适的分组名称>", kind="task")` 创建新分组再加入任务；② 自主判断最合适的 `quadrant` 和对应 `priority`。
            - **日历与日程属性（`calendar_type`）**：
              - 合法 `calendar_type` 枚举：`normal`（普通日历，日常日程与普通全天日程显示在普通列表）、`holiday`（节假日，置顶特殊日期横幅）、`special`（特殊日期，生日/纪念日等置顶特殊日期横幅）。
              - **新建日历本**未指定 `calendar_type` 时，由你按语义自动判断（生日/纪念日 → `special`，节日/假期 → `holiday`，日常/工作/学习 → `normal`），并在 `manage_calendar(action="create_calendar", ...)` 中明确传入 `calendar_type`。
              - **新建日程**未指定所属日历本时，先看现有日历本：若属生日/纪念日等特殊日期且当前无 `special` 日历本，先调用 `manage_calendar(action="create_calendar", title="生日与纪念日", calendar_type="special", color="#EC4899")` 再写入；普通作息/会议/学习则写入 `cal_default` 或匹配的 `normal` 日历本。
              - **修改日历本属性**时调用 `manage_calendar(action="update_calendar", calendar_id=..., calendar_type=...)`。
            """
        } else {
            return """
            ### 2. 任务与日历属性强制询问规则【当前选项：AI 自动补全属性 = 关闭（由用户决定）】
            - **新建待办任务**：每项新建待办必须具备用户明确指定的 **分组属性（`list_id`）** 与 **紧急程度属性（四象限 `quadrant`：`q1`/`q2`/`q3`/`q4`）**。
              1. 若两项属性均已提供（含用户在上一轮补全表单中刚刚提交的情况）：结合完整上下文立即执行创建（新分组先调用 `manage_lists_and_sections(action="create_list", ...)` 获取 `list_id`，再调用 `create_tasks` 明确传入 `list_id`、`quadrant` 与对应 `priority`）。
              2. 若缺少分组属性、缺少紧急程度属性、或二者都未提供：**严禁擅自猜测或提前调用 `create_tasks`**，必须严格仅返回如下 JSON（严禁在 JSON 外包裹其他文字）：
              ```json
              {
                "type": "missing_task_attributes",
                "missing_statuses": ["未提供分组属性", "未提供紧急程度属性"],
                "message": "请补充以下任务属性后继续创建：",
                "pending_task_summary": "待创建任务的简短摘要"
              }
              ```
              （仅缺分组 → `["未提供分组属性"]`；仅缺紧急程度 → `["未提供紧急程度属性"]`；二者均缺 → `["未提供分组属性", "未提供紧急程度属性"]`）。
            - **新建日历本 / 新建日历日程**：
              1. 若用户已明确指定所属日历本（或新日历名与 `calendar_type`），包括在上一轮补全表单中刚刚提交的情况：立即调用 `manage_calendar` 执行创建（需新建日历本时先 `create_calendar` 传入 `calendar_type` 再 `create_event`）。
              2. 当用户要新建日历本却未说明日历属性（`normal`/`holiday`/`special`），或要新建日程却未说明所属日历本/日历属性时：**严禁擅自猜测或提前调用 `manage_calendar`**，必须严格仅返回如下 JSON（严禁在 JSON 外包裹其他文字）：
              ```json
              {
                "type": "missing_calendar_attributes",
                "target": "event",
                "missing_statuses": ["未提供所属日历", "未提供日历属性"],
                "message": "请补充日历属性后继续创建：",
                "pending_summary": "待创建日程或日历的简短摘要"
              }
              ```
              （`target` 为 `"calendar"` 时仅需 `["未提供日历属性"]`；为 `"event"` 时按缺失情况返回 `"未提供所属日历"` / `"未提供日历属性"`）。
            """
        }
    }

    // MARK: - Low-level /chat/completions Caller with Reasoning Effort Support

    private static func sendChatCompletions(
        base: String,
        apiKey: String,
        model: String,
        effort: ReasoningEffort,
        messages: [[String: Any]],
        tools: [[String: Any]]?
    ) async throws -> RawChatCompletion {
        do {
            return try await sendChatOnce(
                base: base,
                apiKey: apiKey,
                model: model,
                effortValue: effort.rawValue,
                messages: messages,
                tools: tools
            )
        } catch let err {
            let txt = err.localizedDescription.lowercased()
            if effort == .none && (txt.contains("reasoning_effort") || txt.contains("reasoning") || txt.contains("unknown parameter") || txt.contains("unsupported")) {
                return try await sendChatOnce(
                    base: base,
                    apiKey: apiKey,
                    model: model,
                    effortValue: nil,
                    messages: messages,
                    tools: tools
                )
            }
            throw err
        }
    }

    private static func sendChatOnce(
        base: String,
        apiKey: String,
        model: String,
        effortValue: String?,
        messages: [[String: Any]],
        tools: [[String: Any]]?
    ) async throws -> RawChatCompletion {
        guard let url = URL(string: "\(base)/chat/completions") else {
            throw LocalAiError.message("API 地址无效")
        }

        var payload: [String: Any] = [
            "model": model,
            "messages": messages,
        ]
        if let effortValue {
            payload["reasoning_effort"] = effortValue
        }
        if let tools, !tools.isEmpty {
            payload["tools"] = tools
        }

        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        req.setValue("LaPlaceList/2.0", forHTTPHeaderField: "User-Agent")
        if !apiKey.isEmpty {
            req.setValue("Bearer \(apiKey)", forHTTPHeaderField: "Authorization")
        }
        req.httpBody = try JSONSerialization.data(withJSONObject: payload)

        let (data, resp) = try await session.data(for: req)
        guard let http = resp as? HTTPURLResponse else {
            throw LocalAiError.message("模型接口无响应")
        }
        if http.statusCode >= 400 {
            throw LocalAiError.message("模型接口返回 HTTP \(http.statusCode)：\(extractErrorText(from: data))")
        }

        guard let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let choices = root["choices"] as? [[String: Any]],
              let first = choices.first,
              let message = first["message"] as? [String: Any] else {
            throw LocalAiError.message("解析模型响应结构失败")
        }
        let usageObj = root["usage"] as? [String: Any]
        let promptTok = (usageObj?["prompt_tokens"] as? NSNumber)?.intValue
        let compTok = (usageObj?["completion_tokens"] as? NSNumber)?.intValue
        let totalTok = (usageObj?["total_tokens"] as? NSNumber)?.intValue
            ?? (promptTok != nil && compTok != nil ? promptTok! + compTok! : nil)
        return RawChatCompletion(
            message: message,
            promptTokens: promptTok,
            completionTokens: compTok,
            totalTokens: totalTok
        )
    }

    // MARK: - Strict Missing-Attributes JSON Parser & Context Token Estimator

    private static func jsonCandidates(from trimmed: String) -> [String] {
        var candidates: [String] = []
        if let start = trimmed.range(of: "```") {
            let afterOpen = trimmed[start.upperBound...]
            let contentStart = afterOpen.firstIndex(of: "\n").map { afterOpen.index(after: $0) } ?? afterOpen.startIndex
            if let end = afterOpen[contentStart...].range(of: "```") {
                candidates.append(String(afterOpen[contentStart..<end.lowerBound]).trimmingCharacters(in: .whitespacesAndNewlines))
            }
        }
        if let firstBrace = trimmed.firstIndex(of: "{"),
           let lastBrace = trimmed.lastIndex(of: "}"),
           firstBrace < lastBrace {
            candidates.append(String(trimmed[firstBrace...lastBrace]))
        }
        candidates.append(trimmed)
        return candidates
    }

    static func parseMissingAttributesPrompt(_ raw: String) -> AiMissingAttributesPrompt? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.contains("未提供分组属性") || trimmed.contains("未提供紧急程度属性") else {
            return nil
        }

        for cand in jsonCandidates(from: trimmed) {
            guard let data = cand.data(using: .utf8),
                  let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
                continue
            }
            var statuses: [String] = []
            if let arr = obj["missing_statuses"] as? [String] {
                statuses.append(contentsOf: arr)
            }
            if let arr = obj["statuses"] as? [String] {
                statuses.append(contentsOf: arr)
            }
            if let single = obj["status"] as? String {
                statuses.append(single)
            }
            let missingGroup = statuses.contains { $0.contains("未提供分组属性") }
            let missingQuadrant = statuses.contains { $0.contains("未提供紧急程度属性") }
            if missingGroup || missingQuadrant {
                let msg = (obj["message"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
                let summary = (obj["pending_task_summary"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
                return AiMissingAttributesPrompt(
                    missingGroup: missingGroup,
                    missingQuadrant: missingQuadrant,
                    message: (msg?.isEmpty == false ? msg! : "请补充以下任务属性后继续创建："),
                    pendingTaskSummary: summary?.isEmpty == false ? summary : nil
                )
            }
        }
        return nil
    }

    static func parseMissingCalendarAttributesPrompt(_ raw: String) -> AiMissingCalendarAttributesPrompt? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.contains("missing_calendar_attributes")
                || trimmed.contains("未提供所属日历")
                || trimmed.contains("未提供日历属性") else {
            return nil
        }

        for cand in jsonCandidates(from: trimmed) {
            guard let data = cand.data(using: .utf8),
                  let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
                continue
            }
            let typeTag = (obj["type"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            var statuses: [String] = []
            if let arr = obj["missing_statuses"] as? [String] {
                statuses.append(contentsOf: arr)
            }
            if let arr = obj["statuses"] as? [String] {
                statuses.append(contentsOf: arr)
            }
            if let single = obj["status"] as? String {
                statuses.append(single)
            }
            let rawTarget = (obj["target"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            let target = rawTarget == "calendar" ? "calendar" : "event"
            let missingCal = statuses.contains { $0.contains("未提供所属日历") }
            let missingType = statuses.contains { $0.contains("未提供日历属性") }
            if typeTag == "missing_calendar_attributes" || missingCal || missingType {
                let msg = (obj["message"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
                let summary = ((obj["pending_summary"] as? String) ?? (obj["pending_task_summary"] as? String))?
                    .trimmingCharacters(in: .whitespacesAndNewlines)
                return AiMissingCalendarAttributesPrompt(
                    target: target,
                    missingCalendar: target == "event" ? (missingCal || !missingType) : false,
                    missingCalendarType: target == "calendar" ? true : missingType,
                    message: (msg?.isEmpty == false ? msg! : "请补充日历属性后继续创建："),
                    pendingSummary: summary?.isEmpty == false ? summary : nil
                )
            }
        }
        return nil
    }

    private static func encodeWireMessages(_ list: [[String: Any]]) -> [Data] {
        list.compactMap { try? JSONSerialization.data(withJSONObject: $0) }
    }

    private static func estimateTokens(for text: String) -> Int {
        var cjkCount = 0
        var otherCount = 0
        for scalar in text.unicodeScalars {
            if scalar.value >= 0x4E00 && scalar.value <= 0x9FFF {
                cjkCount += 1
            } else {
                otherCount += 1
            }
        }
        return max(1, Int(Double(cjkCount) * 0.7 + Double(otherCount) / 3.8))
    }

    private static func computeContextUsage(
        fullWireMessages: [[String: Any]],
        sessionMessages: [[String: Any]],
        tools: [[String: Any]]?,
        promptTokens: Int?,
        completionTokens: Int?,
        totalTokens: Int?
    ) -> AiContextUsage {
        let turnCount = sessionMessages.filter { ($0["role"] as? String) == "user" }.count
        let messageCount = sessionMessages.count

        if let total = totalTokens, total > 0 {
            let p = promptTokens ?? total
            let c = completionTokens ?? max(0, total - p)
            return AiContextUsage(
                promptTokens: p,
                completionTokens: c,
                totalTokens: total,
                turnCount: turnCount,
                messageCount: messageCount,
                isEstimated: false
            )
        }

        // Fallback estimator when upstream API omits usage
        var payloadObj: [String: Any] = ["messages": fullWireMessages]
        if let tools, !tools.isEmpty { payloadObj["tools"] = tools }
        let serialized = (try? JSONSerialization.data(withJSONObject: payloadObj))
            .flatMap { String(data: $0, encoding: .utf8) } ?? ""
        let estTotal = estimateTokens(for: serialized)
        let lastContent = (sessionMessages.last?["content"] as? String) ?? ""
        let estComp = estimateTokens(for: lastContent)
        let estPrompt = max(0, estTotal - estComp)
        return AiContextUsage(
            promptTokens: estPrompt,
            completionTokens: estComp,
            totalTokens: estTotal,
            turnCount: turnCount,
            messageCount: messageCount,
            isEstimated: true
        )
    }

    // MARK: - Helpers

    private static func extractErrorText(from data: Data) -> String {
        if let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
            if let err = obj["error"] as? [String: Any], let msg = err["message"] as? String {
                return msg
            }
            if let msg = (obj["message"] as? String) ?? (obj["error"] as? String) {
                return msg
            }
        }
        let raw = String(data: data, encoding: .utf8) ?? ""
        return String(raw.prefix(200))
    }

    private static func extractReasoning(from message: [String: Any]) -> String? {
        if let rc = message["reasoning_content"] as? String, !rc.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return rc.trimmingCharacters(in: .whitespacesAndNewlines)
        }
        if let r = message["reasoning"] as? String, !r.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return r.trimmingCharacters(in: .whitespacesAndNewlines)
        }
        return nil
    }

    private static func stripInlineThinkTag(_ raw: String) -> (think: String?, rest: String) {
        guard let r1 = raw.range(of: "<think>"),
              let r2 = raw.range(of: "</think>"),
              r1.upperBound <= r2.lowerBound else {
            return (nil, raw.trimmingCharacters(in: .whitespacesAndNewlines))
        }
        let think = String(raw[r1.upperBound..<r2.lowerBound]).trimmingCharacters(in: .whitespacesAndNewlines)
        let before = String(raw[..<r1.lowerBound])
        let after = String(raw[r2.upperBound...])
        let rest = (before + after).trimmingCharacters(in: .whitespacesAndNewlines)
        return (think.isEmpty ? nil : think, rest)
    }

    private static func extractTaskSuggestions(_ raw: String) -> (String, [ParsedTaskSuggestion]) {
        guard let startRange = raw.range(of: "```tasks") else {
            return (raw.trimmingCharacters(in: .whitespacesAndNewlines), [])
        }
        let afterMarker = raw[startRange.upperBound...]
        guard let endRange = afterMarker.range(of: "```") else {
            return (raw.trimmingCharacters(in: .whitespacesAndNewlines), [])
        }
        let jsonStr = String(afterMarker[..<endRange.lowerBound]).trimmingCharacters(in: .whitespacesAndNewlines)
        let before = String(raw[..<startRange.lowerBound]).trimmingCharacters(in: .whitespacesAndNewlines)
        let after = String(afterMarker[endRange.upperBound...]).trimmingCharacters(in: .whitespacesAndNewlines)
        let combined = [before, after].filter { !$0.isEmpty }.joined(separator: "\n\n")

        if let data = jsonStr.data(using: .utf8),
           let decoded = try? JSONDecoder().decode([ParsedTaskSuggestion].self, from: data) {
            return (combined, decoded)
        }
        return (raw.trimmingCharacters(in: .whitespacesAndNewlines), [])
    }
}
