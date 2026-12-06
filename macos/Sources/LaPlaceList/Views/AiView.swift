import LaPlaceUI
import SwiftUI

struct AiView: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient

    private struct Message: Identifiable {
        enum Role: String { case user, assistant }
        let id = UUID()
        let role: Role
        var text: String
        var reasoning: String? = nil
        var executedActions: [String] = []
        var tasks: [ParsedTaskSuggestion] = []
        var addedTaskIds: Set<String> = []
        var missingAttributes: AiMissingAttributesPrompt? = nil
        var submittedAttributesSummary: String? = nil
        var missingCalendarAttributes: AiMissingCalendarAttributesPrompt? = nil
        var submittedCalendarAttributesSummary: String? = nil
        var isError: Bool = false
    }

    @State private var input: String = ""
    @State private var messages: [Message] = []
    @State private var sessionWireMessages: [Data] = []
    @State private var busy: Bool = false
    @State private var showConfigSheet: Bool = false
    @State private var showModelQuickPopover: Bool = false
    @State private var quickModelSearch: String = ""
    @State private var targetListId: String = ""
    @FocusState private var inputFocused: Bool

    private var isAiConfigured: Bool { store.aiConfig.isReady }

    private var headerSubtitle: String {
        isAiConfigured ? store.aiConfig.model : ""
    }

    private var suggestionItems: [LPAISuggestionItem] {
        [
            LPAISuggestionItem(
                id: "triage",
                title: "整理逾期待办",
                prompt: "请帮我检查当前所有已过期和今日待办任务，给出合理的重新排期方案并执行更新。",
                systemImage: "checklist"
            ),
            LPAISuggestionItem(
                id: "kanban",
                title: "目标拆解建看板",
                prompt: "我想推进一个新目标，请帮我新建专属清单、建立看板分组列并拆解关键步骤。",
                systemImage: "rectangle.split.3x1"
            ),
            LPAISuggestionItem(
                id: "schedule",
                title: "编排今日日程",
                prompt: "请结合我今天的待办与已有日程，帮我编排一份合理的今日时间表并写入日历。",
                systemImage: "calendar.badge.clock",
                isHighlighted: true
            ),
            LPAISuggestionItem(
                id: "filter",
                title: "新建高优过滤器",
                prompt: "请帮我创建一个「高优待推进」过滤器，筛选出高优先级待办任务。",
                systemImage: "line.3.horizontal.decrease"
            ),
        ]
    }

    var body: some View {
        VStack(spacing: 0) {
            LPWorkspaceHeader(title: "AI 助手", subtitle: headerSubtitle) {
                if isAiConfigured {
                    LPActionButton(title: "模型设置", symbol: "slider.horizontal.3", kind: .secondary, size: .compact) {
                        showConfigSheet = true
                    }
                    if !messages.isEmpty {
                        LPIconButton(symbol: "trash", help: "清空对话") {
                            resetConversation()
                        }
                    }
                }
            }

            if !isAiConfigured {
                ScrollView {
                    VStack {
                        Spacer(minLength: LPTheme.Space.xl)
                        AiModelConfigCard(onSaved: {
                            inputFocused = true
                        })
                        .frame(maxWidth: 500)
                        Spacer(minLength: LPTheme.Space.xl)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.horizontal, LPListTheme.pagePadding)
                }
            } else {
                ZStack(alignment: .bottom) {
                    Group {
                        if messages.isEmpty && !busy {
                            readyEmptyState
                        } else {
                            conversation
                        }
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)

                    floatingComposer
                        .padding(.horizontal, LPListTheme.pagePadding)
                        .padding(.bottom, LPTheme.Space.l)
                }
            }
        }
        .lpCanvasBackground()
        .onAppear {
            if isAiConfigured { inputFocused = true }
        }
        .sheet(isPresented: $showConfigSheet) {
            VStack(spacing: 0) {
                AiModelConfigCard(isSheet: true, onSaved: {
                    showConfigSheet = false
                }, onCancel: {
                    showConfigSheet = false
                })
                .padding(LPTheme.Space.xl)
            }
            .frame(width: 510)
            .lpCanvasBackground()
            .preferredColorScheme(store.preferredColorScheme)
            .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
            .tint(store.accentColor)
        }
    }

    private func resetConversation() {
        messages.removeAll()
        sessionWireMessages.removeAll()
    }

    // MARK: - Empty Greeting (`LPAIEmptyGreeting` 2x2 Grid)

    private var readyEmptyState: some View {
        ScrollView {
            LPAIEmptyGreeting(
                title: "AI 助手",
                subtitle: nil,
                contextBadge: nil,
                suggestions: suggestionItems,
                showsHint: false,
                onSelectSuggestion: { item in
                    input = item.prompt
                    inputFocused = true
                },
                onSendSuggestion: { item in
                    input = ""
                    dispatchUserMessage(displayText: item.prompt, wireText: item.prompt)
                }
            )
            .padding(.horizontal, LPListTheme.pagePadding)
            .padding(.top, LPTheme.Space.xxl)
            .padding(.bottom, 152)
        }
        .scrollEdgeEffectStyle(ambient.flatChrome ? .hard : .soft, for: .top)
    }

    // MARK: - Centered Conversation Stream (maxWidth: 760pt)

    private var conversation: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: LPTheme.Space.l + 4) {
                    ForEach(messages) { msg in
                        messageRow(msg)
                            .id(msg.id)
                    }
                    if busy {
                        LPAIToolStepRow(
                            title: "正在思考…",
                            systemImage: "sparkles",
                            status: .running
                        )
                        .id("typing")
                    }
                }
                .padding(.horizontal, LPListTheme.pagePadding)
                .padding(.top, LPTheme.Space.xl)
                .padding(.bottom, 152)
                .frame(maxWidth: LPTheme.Width.chat, alignment: .leading)
                .frame(maxWidth: .infinity)
            }
            .scrollEdgeEffectStyle(ambient.flatChrome ? .hard : .soft, for: .top)
            .onChange(of: messages.count) { _, _ in
                withAnimation(LPTheme.Motion.smooth) {
                    if let last = messages.last { proxy.scrollTo(last.id, anchor: .bottom) }
                }
            }
            .onChange(of: busy) { _, isBusy in
                if isBusy {
                    withAnimation(LPTheme.Motion.smooth) {
                        proxy.scrollTo("typing", anchor: .bottom)
                    }
                }
            }
        }
    }

    @ViewBuilder
    private func messageRow(_ msg: Message) -> some View {
        switch msg.role {
        case .user:
            LPAIUserBubble(msg.text)

        case .assistant:
            VStack(alignment: .leading, spacing: LPTheme.Space.m) {
                if let reasoning = msg.reasoning, !reasoning.isEmpty {
                    LPAIReasoningDisclosure(text: reasoning)
                }

                if !msg.executedActions.isEmpty {
                    VStack(alignment: .leading, spacing: 0) {
                        ForEach(Array(msg.executedActions.enumerated()), id: \.offset) { idx, act in
                            LPAIToolStepRow(
                                title: act,
                                systemImage: "wrench.and.screwdriver",
                                status: .applied,
                                connectsUp: idx > 0,
                                connectsDown: idx < msg.executedActions.count - 1
                            )
                        }
                    }
                }

                if !msg.text.isEmpty {
                    if msg.isError {
                        LPSettingsResultCard(state: .failure(msg.text))
                    } else {
                        // Borderless assistant prose (matching Reader LDS 3.0)
                        Text(msg.text)
                            .font(LPTheme.Typography.body)
                            .lineSpacing(4)
                            .foregroundStyle(.primary)
                            .textSelection(.enabled)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }

                if let missing = msg.missingAttributes {
                    MissingAttributesFormCard(
                        prompt: missing,
                        lists: (store.data?.lists ?? []).filter { $0.kind == "task" },
                        submittedSummary: msg.submittedAttributesSummary,
                        busy: busy
                    ) { summaryText, followUpText in
                        submitMissingAttributes(for: msg.id, summary: summaryText, followUpPrompt: followUpText)
                    }
                }

                if let missingCal = msg.missingCalendarAttributes {
                    MissingCalendarAttributesFormCard(
                        prompt: missingCal,
                        calendars: CalendarEventHelper.activeCalendars(store.data?.calendars),
                        submittedSummary: msg.submittedCalendarAttributesSummary,
                        busy: busy
                    ) { summaryText, followUpText in
                        submitMissingCalendarAttributes(for: msg.id, summary: summaryText, followUpPrompt: followUpText)
                    }
                }

                if !msg.tasks.isEmpty {
                    tasksCard(msg)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private func tasksCard(_ msg: Message) -> some View {
        let taskLists = (store.data?.lists ?? []).filter { $0.kind == "task" }
        let allAdded = msg.tasks.allSatisfy { msg.addedTaskIds.contains($0.id) }

        return LPSoftCard(padding: LPTheme.Space.l) {
            VStack(alignment: .leading, spacing: LPTheme.Space.m) {
                HStack(spacing: LPTheme.Space.s) {
                    Text("建议待办")
                        .font(LPTheme.Typography.calloutEmphasis)
                    LPStatusBadge("\(msg.tasks.count)", status: .info)

                    Spacer()

                    if !taskLists.isEmpty {
                        LPMenuPicker(
                            selection: $targetListId,
                            options: [.init(value: "", label: "未归属清单")] + taskLists.map { .init(value: $0.id, label: $0.name) },
                            width: 128,
                            height: 28
                        )
                    }

                    LPActionButton(
                        title: allAdded ? "已添加" : "全部添加",
                        kind: allAdded ? .subtle : .primary,
                        size: .compact
                    ) {
                        addTasks(msg.tasks, in: msg.id)
                    }
                    .disabled(allAdded)
                }

                Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

                ForEach(msg.tasks) { t in
                    let isAdded = msg.addedTaskIds.contains(t.id)
                    HStack(spacing: LPTheme.Space.m - 2) {
                        Circle()
                            .strokeBorder(LPListTheme.priorityColor(t.priority), lineWidth: 1.5)
                            .frame(width: 14, height: 14)

                        Text(t.title)
                            .font(LPTheme.Typography.callout)
                            .lineLimit(2)

                        Spacer(minLength: LPTheme.Space.s)

                        if let label = dueLabel(t) {
                            Text(label)
                                .font(LPTheme.Typography.numeric(11.5, weight: .regular))
                                .foregroundStyle(.secondary)
                        }

                        Button {
                            addTasks([t], in: msg.id)
                        } label: {
                            Image(systemName: isAdded ? "checkmark.circle.fill" : "plus.circle")
                                .font(.system(size: 15))
                                .foregroundStyle(isAdded ? ambient.accent : .secondary)
                        }
                        .buttonStyle(.plain)
                        .disabled(isAdded)
                    }
                    .padding(.vertical, 2)
                }
            }
        }
    }

    // MARK: - Floating Liquid Glass Composer (`LPAIComposerContainer`)

    private var floatingComposer: some View {
        LPAIComposerContainer {
            TextField("输入指令…", text: $input, axis: .vertical)
                .textFieldStyle(.plain)
                .font(LPTheme.Typography.body)
                .lineLimit(1...7)
                .focused($inputFocused)
                .onSubmit { send() }
        } toolbar: {
            HStack(spacing: LPTheme.Space.s) {
                if !store.aiConfig.cachedModels.isEmpty {
                    composerModelChip
                }

                // 6-Level Reasoning Effort Menu Chip
                Menu {
                    Picker("思考能力", selection: Binding(
                        get: { store.aiConfig.reasoningEffort },
                        set: { store.updateReasoningEffort($0) }
                    )) {
                        ForEach(ReasoningEffort.allCases) { level in
                            Text(level.label).tag(level)
                        }
                    }
                    .pickerStyle(.inline)
                } label: {
                    HStack(spacing: 4) {
                        Image(systemName: "brain")
                            .font(.system(size: 11, weight: .medium))
                            .foregroundStyle(store.aiConfig.reasoningEffort == .none ? .secondary : ambient.accent)
                        Text(store.aiConfig.reasoningEffort.label)
                            .font(LPTheme.Typography.captionEmphasis)
                            .foregroundStyle(.primary)
                        Image(systemName: "chevron.up.chevron.down")
                            .font(.system(size: 9, weight: .semibold))
                            .foregroundStyle(.tertiary)
                    }
                    .padding(.horizontal, 10)
                    .frame(height: 28)
                    .background(Capsule(style: .continuous).fill(ambient.surface(.inset)))
                }
                .menuIndicator(.hidden)
                .buttonStyle(.plain)
                .fixedSize()
                .help("思考强度")

                Spacer(minLength: LPTheme.Space.s)

                // Circular Accent Send Button
                Button(action: send) {
                    Image(systemName: "arrow.up")
                        .font(.system(size: 13, weight: .bold))
                        .foregroundStyle(.white)
                        .frame(width: 30, height: 30)
                        .background(
                            Circle().fill(canSend ? ambient.accent : Color.secondary.opacity(0.30))
                        )
                        .contentShape(Circle())
                }
                .buttonStyle(.plain)
                .disabled(!canSend)
                .keyboardShortcut(.return, modifiers: .command)
                .help("发送 (⌘↩)")
                .accessibilityLabel("发送")
            }
        }
        .frame(maxWidth: LPTheme.Width.chat)
        .frame(maxWidth: .infinity)
    }

    private var composerModelChip: some View {
        let models = store.aiConfig.cachedModels
        let q = quickModelSearch.trimmingCharacters(in: .whitespaces).lowercased()
        let filtered = q.isEmpty ? models : models.filter { $0.lowercased().contains(q) }

        return Button {
            quickModelSearch = ""
            showModelQuickPopover.toggle()
        } label: {
            HStack(spacing: 5) {
                Image(systemName: "cpu")
                    .font(.system(size: 11, weight: .medium))
                    .foregroundStyle(ambient.accent)
                Text(store.aiConfig.model)
                    .font(LPTheme.Typography.captionEmphasis)
                    .lineLimit(1)
                    .frame(maxWidth: 150)
                Image(systemName: "chevron.up.chevron.down")
                    .font(.system(size: 9, weight: .semibold))
                    .foregroundStyle(.tertiary)
            }
            .foregroundStyle(.primary)
            .padding(.horizontal, 10)
            .frame(height: 28)
            .background(Capsule(style: .continuous).fill(ambient.surface(.inset)))
        }
        .buttonStyle(.plain)
        .help("切换模型")
        .popover(isPresented: $showModelQuickPopover, arrowEdge: .top) {
            VStack(spacing: 0) {
                HStack(spacing: 8) {
                    Image(systemName: "magnifyingglass")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                    TextField("搜索切换模型（共 \(models.count) 个）…", text: $quickModelSearch)
                        .textFieldStyle(.plain)
                        .font(LPTheme.Typography.callout)
                }
                .padding(.horizontal, 12)
                .frame(height: 36)

                Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 2) {
                        ForEach(filtered, id: \.self) { m in
                            let selected = m == store.aiConfig.model
                            Button {
                                store.updateAiModel(m)
                                showModelQuickPopover = false
                            } label: {
                                HStack(spacing: 8) {
                                    Image(systemName: "checkmark")
                                        .font(.system(size: 11, weight: .semibold))
                                        .foregroundStyle(selected ? ambient.accent : .clear)
                                        .frame(width: 14)
                                    Text(m)
                                        .font(selected ? LPTheme.Typography.calloutEmphasis : LPTheme.Typography.callout)
                                        .foregroundStyle(.primary)
                                        .lineLimit(1)
                                    Spacer()
                                }
                                .padding(.horizontal, 8)
                                .frame(height: 28)
                                .background(
                                    RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
                                        .fill(selected ? ambient.accentSelectionFill : Color.clear)
                                )
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(6)
                }
                .frame(maxHeight: 260)
            }
            .frame(width: 340)
        }
    }

    private var canSend: Bool {
        !busy && !input.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    // MARK: - Actions

    private func dueLabel(_ t: ParsedTaskSuggestion) -> String? {
        guard let raw = t.startDate ?? t.dueDate else { return nil }
        let day = DateHelper.friendlyDay(DateHelper.datePart(raw))
        let time = DateHelper.timePart(raw)
        if day.isEmpty { return nil }
        return time.isEmpty ? day : "\(day) \(time)"
    }

    private func send() {
        let q = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty, !busy else { return }
        input = ""
        dispatchUserMessage(displayText: q, wireText: q)
    }

    private func submitMissingAttributes(for messageId: UUID, summary: String, followUpPrompt: String) {
        guard !busy else { return }
        if let idx = messages.firstIndex(where: { $0.id == messageId }) {
            messages[idx].submittedAttributesSummary = summary
        }
        dispatchUserMessage(displayText: summary, wireText: followUpPrompt)
    }

    private func submitMissingCalendarAttributes(for messageId: UUID, summary: String, followUpPrompt: String) {
        guard !busy else { return }
        if let idx = messages.firstIndex(where: { $0.id == messageId }) {
            messages[idx].submittedCalendarAttributesSummary = summary
        }
        dispatchUserMessage(displayText: summary, wireText: followUpPrompt)
    }

    private func dispatchUserMessage(displayText: String, wireText: String) {
        guard !wireText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, !busy else { return }
        messages.append(Message(role: .user, text: displayText))

        let currentWire = sessionWireMessages
        busy = true
        Task {
            defer { busy = false }
            do {
                let res = try await LocalAiService.runAgentTurn(
                    sessionWireMessages: currentWire,
                    userMessage: wireText,
                    store: store
                )
                sessionWireMessages = res.updatedWireMessages
                messages.append(Message(
                    role: .assistant,
                    text: res.reply,
                    reasoning: res.reasoning,
                    executedActions: res.executedActions,
                    tasks: res.suggestedTasks,
                    missingAttributes: res.missingAttributes,
                    missingCalendarAttributes: res.missingCalendarAttributes
                ))
            } catch {
                messages.append(Message(role: .assistant, text: error.localizedDescription, isError: true))
            }
        }
    }

    private func addTasks(_ items: [ParsedTaskSuggestion], in messageId: UUID) {
        guard let api = store.api else { return }
        let unadded = items.filter { item in
            guard let idx = messages.firstIndex(where: { $0.id == messageId }) else { return true }
            return !messages[idx].addedTaskIds.contains(item.id)
        }
        guard !unadded.isEmpty else { return }

        let validListIds = Set((store.data?.lists ?? []).filter { $0.kind == "task" }.map(\.id))
        let fallbackList: String? = validListIds.contains(targetListId) ? targetListId : nil

        if let idx = messages.firstIndex(where: { $0.id == messageId }) {
            for item in unadded { messages[idx].addedTaskIds.insert(item.id) }
        }

        Task {
            for item in unadded {
                let lid = (item.listId.flatMap { validListIds.contains($0) ? $0 : nil }) ?? fallbackList
                var body: [String: Any] = [
                    "title": item.title,
                    "priority": item.priority,
                    "tags": item.tags ?? [],
                ]
                if let lid {
                    body["list_id"] = lid
                }
                if let d = item.dueDate {
                    body["due_date"] = d
                    body["start_date"] = item.startDate ?? d
                    body["is_all_day"] = item.isAllDay ?? !d.contains("T")
                }
                try? await api.sendVoid("/api/v1/tasks", method: "POST", body: body)
            }
            await store.refresh()
            store.showToast("已添加 \(unadded.count) 项任务", kind: .success)
        }
    }
}

// MARK: - Client-Local AI Configuration Card (Zero Server Upload)

struct AiModelConfigCard: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient
    var isSheet: Bool = false
    var onSaved: (() -> Void)? = nil
    var onCancel: (() -> Void)? = nil

    @State private var baseUrl: String = ""
    @State private var apiKey: String = ""
    @State private var showPlainKey: Bool = false
    @State private var model: String = ""
    @State private var effort: ReasoningEffort = .medium
    @State private var aiAutoCategorizeTasks: Bool = true
    @State private var availableModels: [String] = []
    @State private var loadingModels: Bool = false
    @State private var showModelPopover: Bool = false
    @State private var modelSearch: String = ""
    @State private var lastFetchedSignature: String = ""
    @State private var autoFetchTask: Task<Void, Never>?

    @State private var testing: Bool = false
    @State private var feedbackState: LPSettingsResultState?

    private var isLocalUrl: Bool { LocalAiService.isLocalUrl(baseUrl) }

    private var hasUsableKey: Bool {
        !apiKey.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || isLocalUrl
    }

    private var isValidHttpUrl: Bool {
        let u = baseUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        guard u.lowercased().hasPrefix("http://") || u.lowercased().hasPrefix("https://"),
              let parsed = URL(string: u),
              let host = parsed.host, !host.isEmpty else {
            return false
        }
        return true
    }

    private var canFetchModels: Bool {
        isValidHttpUrl && hasUsableKey && !loadingModels
    }

    private var canSubmit: Bool {
        isValidHttpUrl
            && !model.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && hasUsableKey
            && !testing
    }

    private var filteredModels: [String] {
        let q = modelSearch.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if q.isEmpty { return availableModels }
        return availableModels.filter { $0.lowercased().contains(q) }
    }

    var body: some View {
        LPSoftCard(padding: LPTheme.Space.xl) {
            VStack(alignment: .leading, spacing: LPTheme.Space.l) {
                HStack(spacing: LPTheme.Space.m) {
                    LPIconTile("sparkles", tint: ambient.accent, size: 34)
                    Text("AI 模型配置")
                        .lpHeadline()
                }

                VStack(alignment: .leading, spacing: LPTheme.Space.m) {
                    VStack(alignment: .leading, spacing: 5) {
                        Text("API 地址")
                            .font(LPTheme.Typography.captionEmphasis)
                            .foregroundStyle(.secondary)
                        LPTextField(
                            placeholder: "https://api.openai.com/v1",
                            text: $baseUrl,
                            symbol: "link"
                        )
                        .onChange(of: baseUrl) { _, _ in scheduleAutoFetchModels() }
                    }

                    VStack(alignment: .leading, spacing: 5) {
                        Text("API Key")
                            .font(LPTheme.Typography.captionEmphasis)
                            .foregroundStyle(.secondary)
                        HStack(spacing: 6) {
                            LPTextField(
                                placeholder: isLocalUrl ? "本地接口可留空" : "sk-…",
                                text: $apiKey,
                                symbol: "key",
                                isSecure: !showPlainKey
                            )
                            .onChange(of: apiKey) { _, _ in scheduleAutoFetchModels() }

                            LPIconButton(
                                symbol: showPlainKey ? "eye.slash" : "eye",
                                help: showPlainKey ? "隐藏密钥" : "显示密钥"
                            ) {
                                showPlainKey.toggle()
                            }
                        }
                    }

                    VStack(alignment: .leading, spacing: 5) {
                        HStack(spacing: 6) {
                            Text("可用模型")
                                .font(LPTheme.Typography.captionEmphasis)
                                .foregroundStyle(.secondary)

                            if loadingModels {
                                ProgressView().controlSize(.mini)
                                Text("正在拉取…")
                                    .font(LPTheme.Typography.micro)
                                    .foregroundStyle(.secondary)
                            } else if !availableModels.isEmpty {
                                Text("已获取 \(availableModels.count) 个")
                                    .font(LPTheme.Typography.micro)
                                    .foregroundStyle(ambient.accent)
                            }

                            Spacer()

                            Button {
                                fetchModelsNow(force: true)
                            } label: {
                                HStack(spacing: 4) {
                                    Image(systemName: "arrow.clockwise")
                                        .font(.system(size: 11, weight: .semibold))
                                    Text("刷新模型")
                                        .font(LPTheme.Typography.micro)
                                }
                                .foregroundStyle(canFetchModels ? ambient.accent : Color.secondary.opacity(0.45))
                            }
                            .buttonStyle(.plain)
                            .disabled(!canFetchModels)
                        }

                        if !availableModels.isEmpty {
                            modelDropdownButton
                        } else {
                            LPTextField(
                                placeholder: loadingModels ? "正在获取模型…" : "模型名称",
                                text: $model,
                                symbol: "cpu"
                            )
                        }
                    }

                    VStack(alignment: .leading, spacing: 5) {
                        Text("默认思考强度")
                            .font(LPTheme.Typography.captionEmphasis)
                            .foregroundStyle(.secondary)
                        LPSegmented(
                            selection: $effort,
                            options: ReasoningEffort.allCases.map { LPSegmentedOption($0, $0.label) }
                        )
                    }

                    HStack {
                        Text("AI 自动补全属性")
                            .font(LPTheme.Typography.callout)
                        Spacer()
                        Toggle("", isOn: $aiAutoCategorizeTasks)
                            .labelsHidden()
                            .toggleStyle(.switch)
                            .controlSize(.small)
                    }
                }

                if let feedbackState {
                    LPSettingsResultCard(state: feedbackState)
                }

                HStack(spacing: LPTheme.Space.s) {
                    if !store.aiConfig.baseUrl.isEmpty || !store.aiConfig.apiKey.isEmpty {
                        LPActionButton(title: "清空配置", kind: .subtle, size: .compact) {
                            clearConfig()
                        }
                    }
                    Spacer()
                    if let onCancel, isSheet {
                        LPActionButton(title: "取消", kind: .secondary, size: .compact, action: onCancel)
                    }
                    LPActionButton(title: testing ? "测试中…" : "测试连接", kind: .secondary, size: .compact) {
                        runTest()
                    }
                    .disabled(!canSubmit)

                    LPActionButton(title: "保存配置", kind: .primary, size: .compact) {
                        save()
                    }
                    .disabled(!canSubmit)
                }
            }
        }
        .onAppear {
            let cfg = store.aiConfig
            baseUrl = cfg.baseUrl
            apiKey = cfg.apiKey
            model = cfg.model
            effort = cfg.reasoningEffort
            aiAutoCategorizeTasks = cfg.aiAutoCategorizeTasks
            availableModels = cfg.cachedModels
            if !baseUrl.isEmpty && (!apiKey.isEmpty || isLocalUrl) {
                fetchModelsNow(force: true)
            }
        }
        .onDisappear {
            autoFetchTask?.cancel()
        }
    }

    private var modelDropdownButton: some View {
        let shape = RoundedRectangle(cornerRadius: 10, style: .continuous)
        return Button {
            modelSearch = ""
            showModelPopover.toggle()
        } label: {
            HStack(spacing: 8) {
                Text(model.isEmpty ? "请选择模型" : model)
                    .font(LPTheme.Typography.callout)
                    .foregroundStyle(model.isEmpty ? .secondary : .primary)
                    .lineLimit(1)
                Spacer()
                Image(systemName: "chevron.up.chevron.down")
                    .font(.system(size: 10, weight: .semibold))
                    .foregroundStyle(.tertiary)
            }
            .padding(.horizontal, 12)
            .frame(height: 34)
            .background(shape.fill(ambient.surface(.inset)))
            .overlay(shape.strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth))
            .contentShape(shape)
        }
        .buttonStyle(.plain)
        .popover(isPresented: $showModelPopover, arrowEdge: .bottom) {
            VStack(spacing: 0) {
                HStack(spacing: 8) {
                    Image(systemName: "magnifyingglass")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                    TextField("搜索筛选模型（共 \(availableModels.count) 个）…", text: $modelSearch)
                        .textFieldStyle(.plain)
                        .font(LPTheme.Typography.callout)
                    if !modelSearch.isEmpty {
                        Button { modelSearch = "" } label: {
                            Image(systemName: "xmark.circle.fill")
                                .font(.system(size: 12))
                                .foregroundStyle(.tertiary)
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.horizontal, 12)
                .frame(height: 36)

                Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

                let list = filteredModels
                if list.isEmpty {
                    VStack(spacing: 8) {
                        Text("未找到匹配「\(modelSearch)」的模型")
                            .font(LPTheme.Typography.caption)
                            .foregroundStyle(.secondary)
                        LPActionButton(title: "直接使用「\(modelSearch)」", kind: .secondary, size: .compact) {
                            model = modelSearch.trimmingCharacters(in: .whitespacesAndNewlines)
                            showModelPopover = false
                        }
                    }
                    .padding(20)
                    .frame(maxWidth: .infinity)
                } else {
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: 2) {
                            ForEach(list, id: \.self) { m in
                                let selected = m == model
                                Button {
                                    model = m
                                    showModelPopover = false
                                } label: {
                                    HStack(spacing: 8) {
                                        Image(systemName: "checkmark")
                                            .font(.system(size: 11, weight: .semibold))
                                            .foregroundStyle(selected ? ambient.accent : .clear)
                                            .frame(width: 14)
                                        Text(m)
                                            .font(selected ? LPTheme.Typography.calloutEmphasis : LPTheme.Typography.callout)
                                            .foregroundStyle(.primary)
                                            .lineLimit(1)
                                        Spacer()
                                    }
                                    .padding(.horizontal, 8)
                                    .frame(height: 28)
                                    .background(
                                        RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
                                            .fill(selected ? ambient.accentSelectionFill : Color.clear)
                                    )
                                    .contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)
                            }
                        }
                        .padding(6)
                    }
                    .frame(maxHeight: 280)
                }
            }
            .frame(width: 390)
        }
    }

    // MARK: - Direct Client-Side Auto-Fetch, Test & Local Save

    private func scheduleAutoFetchModels() {
        autoFetchTask?.cancel()
        let u = baseUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        let k = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard isValidHttpUrl && (!k.isEmpty || isLocalUrl) else { return }

        let sig = "\(u)|\(k)"
        guard sig != lastFetchedSignature else { return }

        autoFetchTask = Task {
            try? await Task.sleep(for: .milliseconds(500))
            guard !Task.isCancelled else { return }
            await performFetchModels(url: u, key: k, force: false)
        }
    }

    private func fetchModelsNow(force: Bool) {
        autoFetchTask?.cancel()
        let u = baseUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        let k = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        Task {
            await performFetchModels(url: u, key: k, force: force)
        }
    }

    @MainActor
    private func performFetchModels(url u: String, key k: String, force: Bool) async {
        guard !u.isEmpty else { return }
        let sig = "\(u)|\(k)"
        if !force && sig == lastFetchedSignature { return }

        loadingModels = true
        feedbackState = nil
        defer { loadingModels = false }

        do {
            let res = try await LocalAiService.fetchModels(baseUrl: u, apiKey: k)
            lastFetchedSignature = "\(res.resolvedBaseUrl)|\(k)"
            if res.resolvedBaseUrl != baseUrl {
                baseUrl = res.resolvedBaseUrl
            }
            availableModels = res.models
            if model.isEmpty || !res.models.contains(model) {
                model = res.models.first ?? ""
            }
        } catch {
            if force || !k.isEmpty {
                feedbackState = .failure(error.localizedDescription)
            }
        }
    }

    private func runTest() {
        feedbackState = .running("正在测试接口连接…")
        testing = true
        let u = baseUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        let k = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        let m = model.trimmingCharacters(in: .whitespacesAndNewlines)
        let eff = effort
        Task {
            defer { testing = false }
            do {
                let res = try await LocalAiService.testConnection(baseUrl: u, apiKey: k, model: m, effort: eff)
                feedbackState = .success("连接正常（\(m) · 思考 \(eff.label) · 延迟 \(res.latencyMs) ms）")
            } catch {
                feedbackState = .failure(error.localizedDescription)
            }
        }
    }

    private func save() {
        let next = LocalAiConfig(
            baseUrl: LocalAiService.normalizeBaseUrl(baseUrl),
            apiKey: apiKey.trimmingCharacters(in: .whitespacesAndNewlines),
            model: model.trimmingCharacters(in: .whitespacesAndNewlines),
            reasoningEffort: effort,
            cachedModels: availableModels,
            aiAutoCategorizeTasks: aiAutoCategorizeTasks
        )
        store.saveLocalAiConfig(next)
        store.showToast("已保存到本机", kind: .success)
        onSaved?()
    }

    private func clearConfig() {
        store.saveLocalAiConfig(LocalAiConfig())
        baseUrl = ""
        apiKey = ""
        model = ""
        effort = .medium
        aiAutoCategorizeTasks = true
        availableModels = []
        lastFetchedSignature = ""
        feedbackState = .success("已清除本机 AI 配置")
    }
}

// MARK: - Interactive Missing Task Attributes Card (Group + 4-Quadrant Selector)

private struct MissingAttributesFormCard: View {
    @LPAmbient private var ambient
    let prompt: AiMissingAttributesPrompt
    let lists: [TaskListItem]
    let submittedSummary: String?
    let busy: Bool
    let onSubmit: (_ summaryText: String, _ followUpPrompt: String) -> Void

    @State private var selectedListId: String? = nil
    @State private var newGroupName: String = ""
    @State private var selectedQuadrant: TaskQuadrant? = nil

    private var trimmedNewGroup: String {
        newGroupName.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var selectedExistingList: TaskListItem? {
        guard let lid = selectedListId else { return nil }
        return lists.first(where: { $0.id == lid })
    }

    private var hasGroupInput: Bool {
        selectedExistingList != nil || !trimmedNewGroup.isEmpty
    }

    private var canConfirm: Bool {
        guard submittedSummary == nil, !busy else { return false }
        if prompt.missingGroup && !hasGroupInput { return false }
        if prompt.missingQuadrant && selectedQuadrant == nil { return false }
        return true
    }

    var body: some View {
        LPSoftCard(padding: LPTheme.Space.l) {
            VStack(alignment: .leading, spacing: LPTheme.Space.m) {
                HStack(spacing: 6) {
                    Image(systemName: submittedSummary != nil ? "checkmark.circle.fill" : "exclamationmark.circle.fill")
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(submittedSummary != nil ? ambient.accent : LPTheme.warning)
                    Text(submittedSummary != nil ? "已补充任务属性" : "需要补充任务属性")
                        .font(LPTheme.Typography.calloutEmphasis)
                    if let pending = prompt.pendingTaskSummary, !pending.isEmpty {
                        Text("· \(pending)")
                            .font(LPTheme.Typography.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                    Spacer()
                }

                if let doneSummary = submittedSummary {
                    Text(doneSummary)
                        .font(LPTheme.Typography.callout)
                        .foregroundStyle(.secondary)
                } else {
                    if prompt.missingGroup {
                        VStack(alignment: .leading, spacing: LPTheme.Space.s) {
                            Text("任务分组")
                                .font(LPTheme.Typography.captionEmphasis)
                                .foregroundStyle(.secondary)

                            if !lists.isEmpty {
                                LPFlowLayout(spacing: 6, rowSpacing: 6) {
                                    ForEach(lists) { l in
                                        let active = selectedListId == l.id && trimmedNewGroup.isEmpty
                                        LPSettingsChip(
                                            l.name,
                                            dotColor: LPListTheme.listColor(l),
                                            isSelected: active
                                        ) {
                                            selectedListId = l.id
                                            newGroupName = ""
                                        }
                                    }
                                }
                            }

                            LPTextField(
                                placeholder: "新建分组名称…",
                                text: Binding(
                                    get: { newGroupName },
                                    set: { val in
                                        newGroupName = val
                                        if !val.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                                            selectedListId = nil
                                        }
                                    }
                                ),
                                symbol: "folder.badge.plus"
                            )
                        }
                    }

                    if prompt.missingQuadrant {
                        VStack(alignment: .leading, spacing: LPTheme.Space.s) {
                            Text("紧急程度（四象限）")
                                .font(LPTheme.Typography.captionEmphasis)
                                .foregroundStyle(.secondary)

                            LazyVGrid(columns: [GridItem(.flexible(), spacing: LPTheme.Space.s), GridItem(.flexible(), spacing: LPTheme.Space.s)], spacing: LPTheme.Space.s) {
                                ForEach(TaskQuadrant.allCases) { q in
                                    let active = selectedQuadrant == q
                                    let shape = RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
                                    Button {
                                        selectedQuadrant = q
                                    } label: {
                                        HStack(spacing: 6) {
                                            Circle()
                                                .fill(active ? .white : q.color)
                                                .frame(width: 7.5, height: 7.5)
                                            Text(q.label)
                                                .font(active ? LPTheme.Typography.captionEmphasis : LPTheme.Typography.caption)
                                                .lineLimit(1)
                                            Spacer(minLength: 0)
                                        }
                                        .padding(.horizontal, 10)
                                        .frame(height: 32)
                                        .foregroundStyle(active ? .white : .primary)
                                        .background(shape.fill(active ? q.color : ambient.surface(.inset)))
                                        .overlay(
                                            shape.strokeBorder(
                                                active ? Color.clear : ambient.hairline,
                                                lineWidth: ambient.hairlineWidth
                                            )
                                        )
                                    }
                                    .buttonStyle(.plain)
                                }
                            }
                        }
                    }

                    HStack {
                        Spacer()
                        LPActionButton(title: "确认继续", symbol: "paperplane.fill", kind: .primary, size: .compact) {
                            submitSelection()
                        }
                        .disabled(!canConfirm)
                    }
                    .padding(.top, 2)
                }
            }
        }
    }

    private func submitSelection() {
        var displayParts: [String] = []
        var wireParts: [String] = []

        if prompt.missingGroup {
            if let existing = selectedExistingList {
                displayParts.append("分组：\(existing.name)")
                wireParts.append("任务分组为现有分组「\(existing.name)」（list_id=\(existing.id)）")
            } else if !trimmedNewGroup.isEmpty {
                displayParts.append("新建分组：\(trimmedNewGroup)")
                wireParts.append("新建任务分组「\(trimmedNewGroup)」并将任务加入该分组")
            }
        }
        if prompt.missingQuadrant, let q = selectedQuadrant {
            displayParts.append("四象限：\(q.label)")
            wireParts.append("紧急程度（四象限）为「\(q.label)」（quadrant=\(q.rawValue), priority=\(q.priority)）")
        }

        let summaryText = "已补充属性 · " + displayParts.joined(separator: " / ")
        let followUp = "我已补充任务属性：\(wireParts.joined(separator: "；"))。请结合之前完整上下文中的原任务信息继续完成任务创建。"
        onSubmit(summaryText, followUp)
    }
}

// MARK: - Interactive Missing Calendar Attributes Card (Calendar Book + Type Selector)

private struct MissingCalendarAttributesFormCard: View {
    @LPAmbient private var ambient
    let prompt: AiMissingCalendarAttributesPrompt
    let calendars: [CalendarBookItem]
    let submittedSummary: String?
    let busy: Bool
    let onSubmit: (_ summaryText: String, _ followUpPrompt: String) -> Void

    @State private var selectedCalendarId: String? = nil
    @State private var newCalendarName: String = ""
    @State private var selectedType: CalendarBookType = .normal

    private var trimmedNewName: String {
        newCalendarName.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var selectedExistingCalendar: CalendarBookItem? {
        guard let cid = selectedCalendarId else { return nil }
        return calendars.first(where: { $0.id == cid })
    }

    private var isCalendarTarget: Bool {
        prompt.target == "calendar"
    }

    private var showsTypePicker: Bool {
        isCalendarTarget || !trimmedNewName.isEmpty || (prompt.missingCalendarType && selectedExistingCalendar == nil)
    }

    private var canConfirm: Bool {
        guard submittedSummary == nil, !busy else { return false }
        if isCalendarTarget { return true }
        return selectedExistingCalendar != nil || !trimmedNewName.isEmpty
    }

    var body: some View {
        LPSoftCard(padding: LPTheme.Space.l) {
            VStack(alignment: .leading, spacing: LPTheme.Space.m) {
                HStack(spacing: 6) {
                    Image(systemName: submittedSummary != nil ? "checkmark.circle.fill" : "calendar.badge.exclamationmark")
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(submittedSummary != nil ? ambient.accent : LPTheme.warning)
                    Text(submittedSummary != nil ? "已补充日历属性" : "补充日历属性")
                        .font(LPTheme.Typography.calloutEmphasis)
                    if let pending = prompt.pendingSummary, !pending.isEmpty {
                        Text("· \(pending)")
                            .font(LPTheme.Typography.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                    Spacer()
                }

                if let doneSummary = submittedSummary {
                    Text(doneSummary)
                        .font(LPTheme.Typography.callout)
                        .foregroundStyle(.secondary)
                } else {
                    if !isCalendarTarget {
                        VStack(alignment: .leading, spacing: LPTheme.Space.s) {
                            Text("所属日历")
                                .font(LPTheme.Typography.captionEmphasis)
                                .foregroundStyle(.secondary)

                            if !calendars.isEmpty {
                                LPFlowLayout(spacing: 6, rowSpacing: 6) {
                                    ForEach(calendars) { cal in
                                        let active = selectedCalendarId == cal.id && trimmedNewName.isEmpty
                                        let label = cal.isPinnedSpecial
                                            ? "\(cal.name) · \(cal.effectiveCalendarType.shortLabel)"
                                            : cal.name
                                        LPSettingsChip(
                                            label,
                                            dotColor: Color(hexString: cal.color),
                                            isSelected: active
                                        ) {
                                            selectedCalendarId = cal.id
                                            newCalendarName = ""
                                            selectedType = cal.effectiveCalendarType
                                        }
                                    }
                                }
                            }

                            LPTextField(
                                placeholder: "新建日历名称…",
                                text: Binding(
                                    get: { newCalendarName },
                                    set: { val in
                                        newCalendarName = val
                                        if !val.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                                            selectedCalendarId = nil
                                        }
                                    }
                                ),
                                symbol: "calendar.badge.plus"
                            )
                        }
                    }

                    if showsTypePicker {
                        VStack(alignment: .leading, spacing: LPTheme.Space.s) {
                            Text("日历属性")
                                .font(LPTheme.Typography.captionEmphasis)
                                .foregroundStyle(.secondary)

                            LPSegmented(
                                selection: $selectedType,
                                options: CalendarBookType.allCases.map { LPSegmentedOption($0, $0.label) }
                            )
                        }
                    }

                    HStack {
                        Spacer()
                        LPActionButton(title: "确认继续", symbol: "paperplane.fill", kind: .primary, size: .compact) {
                            submitSelection()
                        }
                        .disabled(!canConfirm)
                    }
                    .padding(.top, 2)
                }
            }
        }
    }

    private func submitSelection() {
        if isCalendarTarget {
            let summary = "日历属性：\(selectedType.label)"
            let followUp = "我已补充日历属性：calendar_type=\(selectedType.rawValue)（\(selectedType.label)）。请结合之前完整上下文立即调用 manage_calendar 完成日历创建。"
            onSubmit(summary, followUp)
            return
        }

        if let existing = selectedExistingCalendar {
            let summary = "所属日历：\(existing.name)"
            let followUp = "我已补充日历属性：所属日历为现有日历「\(existing.name)」（calendar_id=\(existing.id), calendar_type=\(existing.effectiveCalendarType.rawValue)）。请结合之前完整上下文立即调用 manage_calendar 完成日程创建。"
            onSubmit(summary, followUp)
        } else if !trimmedNewName.isEmpty {
            let summary = "新建日历：\(trimmedNewName) · \(selectedType.label)"
            let followUp = "我已补充日历属性：请先调用 manage_calendar(action=\"create_calendar\", title=\"\(trimmedNewName)\", calendar_type=\"\(selectedType.rawValue)\") 新建该日历，再将之前上下文中的日程写入该新日历。"
            onSubmit(summary, followUp)
        }
    }
}
