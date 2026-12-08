package com.laplacelist.android.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.laplacelist.android.background.LaPlaceDaemonService
import com.laplacelist.android.background.NotificationHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.UUID

data class AppUiState(
    val profiles: List<ServerProfile> = emptyList(),
    val activeProfile: ServerProfile? = null,
    val data: BootstrapResponse? = null,
    val aiConfig: LocalAiConfig = LocalAiConfig(),
    val aiChatMessages: List<AiChatMsg> = emptyList(),
    val aiChatBusy: Boolean = false,
    val aiDraftInput: String = "",
    val mcpTools: List<McpToolSpec> = emptyList(),
    val mcpServerName: String? = null,
    val syncState: String = "offline",
    val isLoading: Boolean = false,
    val isBackupBusy: Boolean = false,

    val activeModule: MainModule = MainModule.CALENDAR,
    val scope: TaskScope = TaskScope.Today,
    val selectedTaskId: String? = null,
    val selectedEventId: String? = null,
    val searchText: String = "",
    val sortMode: String = "default",
    val showCompleted: Boolean = true,

    val pendingBackupImport: BackupImportDraft? = null,
    val oledTrueDark: Boolean = false,
    val toastMessage: String? = null,
    val toastId: Long = 0L
)

/**
 * Single source of truth for the entire Android client (1:1 parity with macOS AppStore.swift):
 * - Single-flight coalesced refresh with monotonic syncSeq guard
 * - Real-time WebSocket auto-reconnect + 80ms debounce
 * - Coordinates local disk cache, AlarmManager exact notifications, Foreground Service & WorkManager
 * - Full CRUD for Tasks, Lists, Tags, Matrix, Calendars, Events, Subscriptions, Countdowns, Sticky Notes, Preferences, Backup Export/Import & MCP
 */
class AppRepository(private val appContext: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val localStore = LocalStateStore(appContext)
    private val refreshMutex = Mutex()
    private val aiChatPersistMutex = Mutex()

    private val _state = MutableStateFlow(AppUiState())
    val state: StateFlow<AppUiState> = _state.asStateFlow()

    @Volatile
    private var apiClient: LaPlaceApiClient? = null
    @Volatile
    private var aiSessionWireMessages: List<JsonObject> = emptyList()
    @Volatile
    private var aiConversationGeneration: Long = 0L
    private var aiTurnJob: Job? = null
    private var wsSocket: WebSocket? = null
    private var wsLoopJob: Job? = null
    private var wsDebounceJob: Job? = null
    private var toastJob: Job? = null
    private var lastAppliedSyncSeq: Long = 0L

    val api: LaPlaceApiClient? get() = apiClient

    companion object {
        @Volatile
        private var instance: AppRepository? = null

        fun get(context: Context): AppRepository {
            return instance ?: synchronized(this) {
                instance ?: AppRepository(context.applicationContext).also { instance = it }
            }
        }

        fun onExternalSnapshotSynced(snapshot: BootstrapResponse) {
            instance?.applySnapshot(snapshot)
        }
    }

    init {
        val savedProfiles = localStore.loadProfilesPayload()
        val savedAi = localStore.loadAiConfig()
        val savedAiChat = localStore.loadAiChatHistory()
        val cachedSnap = localStore.loadCachedSnapshot()
        val savedOled = localStore.loadOledTrueDark()
        val active = savedProfiles.profiles.firstOrNull { it.id == savedProfiles.activeProfileId }

        aiSessionWireMessages = savedAiChat.wireMessages

        _state.update {
            it.copy(
                profiles = savedProfiles.profiles,
                activeProfile = active,
                data = cachedSnap,
                aiConfig = savedAi,
                aiChatMessages = savedAiChat.messages,
                oledTrueDark = savedOled
            )
        }

        if (cachedSnap != null) {
            lastAppliedSyncSeq = cachedSnap.syncSeq ?: cachedSnap.server.syncSeq ?: 0L
        }

        // Listen for live snapshots synced by the independent `:daemon` process
        runCatching {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    val fresh = localStore.loadCachedSnapshot() ?: return
                    applySnapshot(fresh, notifyDaemon = false)
                }
            }
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                IntentFilter(LaPlaceDaemonService.ACTION_SNAPSHOT_UPDATED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }

        if (active != null) {
            apiClient = LaPlaceApiClient(active.serverUrl, active.apiKey)
            startBackgroundInfrastructure()
            scope.launch {
                refresh()
                mountServerMcp()
                startForegroundWebSocket()
            }
        }
    }

    private fun startBackgroundInfrastructure() {
        LaPlaceDaemonService.start(appContext)
    }

    fun showToast(msg: String) {
        val nextId = System.nanoTime()
        _state.update { it.copy(toastMessage = msg, toastId = nextId) }
        toastJob?.cancel()
        toastJob = scope.launch {
            delay(2800L)
            _state.update { if (it.toastId == nextId) it.copy(toastMessage = null) else it }
        }
    }

    fun setOledTrueDark(enabled: Boolean) {
        _state.update { it.copy(oledTrueDark = enabled) }
        localStore.saveOledTrueDark(enabled)
    }

    fun handleDeepLink(host: String?, path: String?) {
        val target = (host ?: path?.trim('/')).orEmpty().trim().lowercase()
        when (target) {
            "tasks", "today" -> _state.update { it.copy(activeModule = MainModule.TASKS, scope = TaskScope.Today) }
            "calendar" -> _state.update { it.copy(activeModule = MainModule.CALENDAR) }
            "matrix", "workspace" -> _state.update { it.copy(activeModule = MainModule.MATRIX) }
            "kanban" -> _state.update { it.copy(activeModule = MainModule.KANBAN) }
            "countdown" -> _state.update { it.copy(activeModule = MainModule.COUNTDOWN) }
            "sticky", "notes" -> _state.update { it.copy(activeModule = MainModule.STICKY) }
            "stats" -> _state.update { it.copy(activeModule = MainModule.STATS) }
            "ai" -> _state.update { it.copy(activeModule = MainModule.AI) }
            "settings" -> _state.update { it.copy(activeModule = MainModule.SETTINGS) }
        }
    }

    // MARK: - Navigation & UI State

    fun selectModule(module: MainModule) {
        _state.update { it.copy(activeModule = module) }
    }

    fun selectScope(taskScope: TaskScope) {
        _state.update { cur ->
            cur.copy(
                activeModule = MainModule.TASKS,
                scope = taskScope,
                selectedTaskId = null,
                selectedEventId = null
            )
        }
    }

    fun selectTask(taskId: String?) {
        _state.update { it.copy(selectedTaskId = taskId) }
    }

    fun selectEvent(eventId: String?) {
        _state.update { it.copy(selectedEventId = eventId) }
    }

    fun handleNotificationNavigation(entityKind: String?, entityId: String?) {
        if (entityKind == "event") {
            _state.update {
                it.copy(
                    activeModule = MainModule.CALENDAR,
                    selectedEventId = entityId?.takeIf { id -> id.isNotBlank() }
                )
            }
        } else if (entityKind == "task") {
            _state.update {
                it.copy(
                    activeModule = MainModule.TASKS,
                    scope = TaskScope.Today,
                    selectedTaskId = entityId?.takeIf { id -> id.isNotBlank() }
                )
            }
        }
    }

    fun setSearchText(q: String) {
        _state.update { it.copy(searchText = q) }
    }

    fun setSortMode(mode: String) {
        _state.update { it.copy(sortMode = mode) }
    }

    fun setShowCompleted(show: Boolean) {
        _state.update { it.copy(showCompleted = show) }
    }

    fun saveAiConfig(cfg: LocalAiConfig) {
        _state.update { it.copy(aiConfig = cfg) }
        localStore.saveAiConfig(cfg)
    }

    fun setAiAutoCategorize(enabled: Boolean) {
        saveAiConfig(_state.value.aiConfig.copy(aiAutoCategorizeTasks = enabled))
    }

    // MARK: - Local-Only AI Conversation State & Persistence
    // Strictly on-device (noBackupFilesDir); never synced to LaPlace Server or workspace backups.

    fun setAiDraftInput(value: String) {
        _state.update { it.copy(aiDraftInput = value) }
    }

    private fun scheduleAiChatPersist(expectedGeneration: Long) {
        scope.launch(Dispatchers.IO) {
            aiChatPersistMutex.withLock {
                if (aiConversationGeneration == expectedGeneration) {
                    val snapshot = LocalAiChatHistory(
                        messages = _state.value.aiChatMessages,
                        wireMessages = aiSessionWireMessages
                    )
                    localStore.saveAiChatHistory(snapshot)
                }
            }
        }
    }

    fun markAiMissingAttributesSubmitted(msgId: String, summary: String) {
        val gen = aiConversationGeneration
        _state.update { cur ->
            cur.copy(
                aiChatMessages = cur.aiChatMessages.map { m ->
                    if (m.id == msgId) m.copy(submittedAttributesSummary = summary) else m
                }
            )
        }
        scheduleAiChatPersist(gen)
    }

    fun dispatchAiMessage(displayText: String, wireText: String) {
        val cleanDisplay = displayText.trim()
        val cleanWire = wireText.trim()
        if (cleanWire.isEmpty() || _state.value.aiChatBusy) return
        val api = apiClient
        if (api == null) {
            showToast("尚未连接服务器")
            return
        }

        val gen = aiConversationGeneration
        val currentWire = aiSessionWireMessages
        val userMsg = AiChatMsg(role = "user", text = cleanDisplay.ifEmpty { cleanWire })
        _state.update {
            it.copy(
                aiChatMessages = it.aiChatMessages + userMsg,
                aiChatBusy = true
            )
        }
        scheduleAiChatPersist(gen)

        aiTurnJob = scope.launch {
            try {
                // Silent background MCP mounting (only structured MCP tool calls go to LaPlace Server)
                if (_state.value.mcpTools.isEmpty()) mountServerMcp()
                val res = LocalAiService.runAgentTurn(
                    sessionWireMessages = currentWire,
                    userMessage = cleanWire,
                    aiConfig = _state.value.aiConfig,
                    api = api,
                    snapshot = _state.value.data,
                    mcpTools = _state.value.mcpTools
                )
                if (aiConversationGeneration != gen) return@launch

                aiSessionWireMessages = res.updatedWireMessages
                val assistantMsg = AiChatMsg(
                    role = "assistant",
                    text = res.reply,
                    reasoning = res.reasoning,
                    executedActions = res.executedActions,
                    missingAttributes = res.missingAttributes,
                    missingCalendarAttributes = res.missingCalendarAttributes
                )
                _state.update {
                    it.copy(aiChatMessages = it.aiChatMessages + assistantMsg)
                }
                scheduleAiChatPersist(gen)

                if (res.didMutateServer) {
                    refresh(minSeq = res.latestSyncSeq)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (aiConversationGeneration != gen) return@launch
                val errMsg = AiChatMsg(
                    role = "assistant",
                    text = "请求失败：${e.message}",
                    isError = true
                )
                _state.update {
                    it.copy(aiChatMessages = it.aiChatMessages + errMsg)
                }
                scheduleAiChatPersist(gen)
            } finally {
                if (aiConversationGeneration == gen) {
                    _state.update { it.copy(aiChatBusy = false) }
                    aiTurnJob = null
                }
            }
        }
    }

    fun clearAiChatHistory() {
        val nextGen = aiConversationGeneration + 1L
        aiConversationGeneration = nextGen
        aiTurnJob?.cancel()
        aiTurnJob = null
        aiSessionWireMessages = emptyList()
        _state.update {
            it.copy(
                aiChatMessages = emptyList(),
                aiChatBusy = false,
                aiDraftInput = ""
            )
        }
        localStore.clearAiChatHistory()
        scope.launch(Dispatchers.IO) {
            aiChatPersistMutex.withLock {
                if (aiConversationGeneration == nextGen) {
                    localStore.clearAiChatHistory()
                }
            }
        }
    }

    // MARK: - Connection & Sync

    private fun persistProfiles() {
        val st = _state.value
        localStore.saveProfilesPayload(
            ServerProfilesPayload(
                activeProfileId = st.activeProfile?.id,
                profiles = st.profiles
            )
        )
    }

    suspend fun connect(label: String, rawServerUrl: String, rawApiKey: String, existingId: String? = null) {
        val cleanUrl = rawServerUrl.trim().trimEnd('/')
        val cleanKey = rawApiKey.trim()
        val cleanLabel = label.trim().ifEmpty { cleanUrl.removePrefix("https://").removePrefix("http://") }

        LaPlaceApiClient.testConnection(cleanUrl, cleanKey)

        val currentProfiles = _state.value.profiles.toMutableList()
        val existingIdx = currentProfiles.indexOfFirst {
            (existingId != null && it.id == existingId) || it.serverUrl.equals(cleanUrl, ignoreCase = true)
        }
        val profile = ServerProfile(
            id = if (existingIdx >= 0) currentProfiles[existingIdx].id else (existingId ?: UUID.randomUUID().toString()),
            label = cleanLabel,
            serverUrl = cleanUrl,
            apiKey = cleanKey
        )
        if (existingIdx >= 0) currentProfiles[existingIdx] = profile else currentProfiles.add(0, profile)

        lastAppliedSyncSeq = 0L
        apiClient = LaPlaceApiClient(profile.serverUrl, profile.apiKey)
        _state.update {
            it.copy(
                profiles = currentProfiles,
                activeProfile = profile,
                syncState = "online",
                selectedTaskId = null,
                selectedEventId = null
            )
        }
        persistProfiles()

        refresh()
        mountServerMcp()
        startForegroundWebSocket()
        startBackgroundInfrastructure()
        showToast("已连接服务器「${profile.label}」")
    }

    suspend fun switchProfile(profile: ServerProfile) {
        try {
            connect(profile.label, profile.serverUrl, profile.apiKey, existingId = profile.id)
        } catch (e: Exception) {
            showToast("切换连接失败：${e.message}")
        }
    }

    fun deleteProfile(id: String) {
        val next = _state.value.profiles.filterNot { it.id == id }
        val wasActive = _state.value.activeProfile?.id == id
        _state.update { it.copy(profiles = next) }
        if (wasActive) {
            disconnect()
        } else {
            persistProfiles()
        }
    }

    fun disconnect() {
        wsLoopJob?.cancel()
        wsDebounceJob?.cancel()
        wsSocket?.close(1000, "disconnect")
        wsSocket = null
        apiClient = null
        lastAppliedSyncSeq = 0L
        LaPlaceDaemonService.stop(appContext)
        localStore.clearCachedSnapshot()
        _state.update {
            it.copy(
                activeProfile = null,
                data = null,
                mcpTools = emptyList(),
                mcpServerName = null,
                syncState = "offline",
                selectedTaskId = null,
                selectedEventId = null
            )
        }
        persistProfiles()
    }

    private fun applySnapshot(snap: BootstrapResponse, notifyDaemon: Boolean = true) {
        val seq = snap.syncSeq ?: snap.server.syncSeq ?: 0L
        if (seq > 0L && seq < lastAppliedSyncSeq && _state.value.data != null) return
        if (seq > lastAppliedSyncSeq) lastAppliedSyncSeq = seq

        localStore.saveCachedSnapshot(snap)
        _state.update { it.copy(data = snap, syncState = "online", isLoading = false) }
        if (notifyDaemon && _state.value.activeProfile != null) {
            LaPlaceDaemonService.notifyRefresh(appContext, forceSync = false)
        }
    }

    suspend fun refresh(minSeq: Long? = null) {
        val client = apiClient ?: return
        if (minSeq != null && minSeq > 0L && lastAppliedSyncSeq >= minSeq && !refreshMutex.isLocked) {
            return
        }
        refreshMutex.withLock {
            _state.update { it.copy(isLoading = it.data == null) }
            try {
                val snap = client.bootstrap()
                applySnapshot(snap)
            } catch (e: Exception) {
                _state.update { it.copy(syncState = "offline", isLoading = false) }
            }
        }
    }

    suspend fun mountServerMcp() {
        val client = apiClient ?: return
        runCatching {
            val (srvName, tools) = client.mcpHandshakeAndListTools()
            _state.update { it.copy(mcpServerName = srvName, mcpTools = tools) }
        }
    }

    private fun startForegroundWebSocket() {
        wsLoopJob?.cancel()
        wsSocket?.close(1000, "restart")
        wsSocket = null

        wsLoopJob = scope.launch(Dispatchers.IO) {
            var backoffMs = 1_500L
            while (apiClient != null) {
                val client = apiClient ?: break
                val closed = kotlinx.coroutines.CompletableDeferred<Unit>()
                val ws = client.openWebSocket(object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        backoffMs = 1_500L
                        _state.update { it.copy(syncState = "online") }
                        scope.launch { refresh() }
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val frame = runCatching { AppJson.decodeFromString<WsSyncFrame>(text) }.getOrNull()
                        if (frame?.type == "hello") return
                        val seq = frame?.seq ?: 0L
                        if (seq == 0L || seq > lastAppliedSyncSeq) {
                            wsDebounceJob?.cancel()
                            wsDebounceJob = scope.launch {
                                delay(80L)
                                refresh(minSeq = if (seq > 0L) seq else null)
                            }
                        }
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        _state.update { it.copy(syncState = "offline") }
                        closed.complete(Unit)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        closed.complete(Unit)
                    }
                })
                wsSocket = ws
                closed.await()
                wsSocket = null
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(20_000L)
            }
        }
    }

    // MARK: - Tasks CRUD

    suspend fun quickAddTask(rawText: String, defaultListId: String? = null, defaultDue: String? = null) {
        val client = apiClient ?: return
        val clean = rawText.trim()
        if (clean.isEmpty()) return
        try {
            val body = mapToJsonObject(
                buildMap {
                    put("rawText", clean)
                    if (!defaultListId.isNullOrBlank()) put("list_id", defaultListId)
                    if (!defaultDue.isNullOrBlank()) put("due_date", defaultDue)
                }
            )
            val ack = client.sendAck("/api/v1/tasks", "POST", body)
            refresh(minSeq = ack.syncSeq)
            showToast("已添加任务")
        } catch (e: Exception) {
            showToast("添加任务失败：${e.message}")
        }
    }

    suspend fun createTask(
        title: String,
        listId: String? = null,
        dueDate: String? = null,
        startDate: String? = null,
        isAllDay: Boolean = true,
        priority: Int = 0,
        quadrant: String? = null,
        tags: List<String> = emptyList(),
        selectAfter: Boolean = false
    ) {
        val client = apiClient ?: return
        val clean = title.trim()
        if (clean.isEmpty()) return
        try {
            val body = mapToJsonObject(
                buildMap {
                    put("title", clean)
                    put("kind", "task")
                    put("priority", priority)
                    if (!quadrant.isNullOrBlank()) put("quadrant", quadrant)
                    put("is_all_day", isAllDay)
                    if (!listId.isNullOrBlank()) put("list_id", listId)
                    if (!dueDate.isNullOrBlank()) put("due_date", dueDate)
                    if (!startDate.isNullOrBlank()) put("start_date", startDate)
                    if (tags.isNotEmpty()) put("tags", tags)
                }
            )
            val ack = client.sendAck("/api/v1/tasks", "POST", body)
            refresh(minSeq = ack.syncSeq)
            if (selectAfter && !ack.id.isNullOrBlank()) {
                selectTask(ack.id)
            }
            showToast("已创建任务「$clean」")
        } catch (e: Exception) {
            showToast("创建任务失败：${e.message}")
        }
    }

    suspend fun updateTask(id: String, patch: Map<String, Any?>, toast: String? = null) {
        val client = apiClient ?: return
        try {
            val ack = client.sendAck("/api/v1/tasks/$id", "PATCH", mapToJsonObject(patch))
            refresh(minSeq = ack.syncSeq)
            if (toast != null) showToast(toast)
        } catch (e: Exception) {
            showToast("更新任务失败：${e.message}")
        }
    }

    suspend fun deleteTask(id: String, permanent: Boolean = false) {
        val client = apiClient ?: return
        try {
            val path = if (permanent) "/api/v1/tasks/$id?permanent=1" else "/api/v1/tasks/$id"
            val ack = client.sendAck(path, "DELETE")
            if (_state.value.selectedTaskId == id) selectTask(null)
            refresh(minSeq = ack.syncSeq)
            showToast(if (permanent) "已永久删除任务" else "已移入垃圾桶")
        } catch (e: Exception) {
            showToast("删除任务失败：${e.message}")
        }
    }

    suspend fun restoreTask(id: String) {
        val client = apiClient ?: return
        try {
            val ack = client.sendAck("/api/v1/tasks/$id/restore", "POST")
            refresh(minSeq = ack.syncSeq)
            showToast("已从垃圾桶恢复任务")
        } catch (e: Exception) {
            showToast("恢复任务失败：${e.message}")
        }
    }

    suspend fun emptyTrash() {
        val client = apiClient ?: return
        try {
            val ack = client.sendAck("/api/v1/trash/empty", "DELETE")
            refresh(minSeq = ack.syncSeq)
            showToast("已清空垃圾桶")
        } catch (e: Exception) {
            showToast("清空失败：${e.message}")
        }
    }

    // MARK: - Lists, Tags, Matrix

    suspend fun saveList(id: String?, name: String, color: String, icon: String = "list.bullet", viewMode: String = "list") {
        val client = apiClient ?: return
        val clean = name.trim()
        if (clean.isEmpty()) return
        try {
            val body = mapToJsonObject(mapOf("name" to clean, "color" to color, "icon" to icon, "kind" to "task", "view_mode" to viewMode))
            val ack = if (id == null) {
                client.sendAck("/api/v1/lists", "POST", body)
            } else {
                client.sendAck("/api/v1/lists/$id", "PATCH", body)
            }
            refresh(minSeq = ack.syncSeq)
            showToast(if (id == null) "已新建清单「$clean」" else "已更新清单")
        } catch (e: Exception) {
            showToast("保存清单失败：${e.message}")
        }
    }

    suspend fun updateList(id: String, patch: Map<String, Any?>) {
        val client = apiClient ?: return
        try {
            val ack = client.sendAck("/api/v1/lists/$id", "PATCH", mapToJsonObject(patch))
            refresh(minSeq = ack.syncSeq)
        } catch (e: Exception) {
            showToast("更新清单失败：${e.message}")
        }
    }

    suspend fun deleteList(id: String) {
        val client = apiClient ?: return
        try {
            val ack = client.sendAck("/api/v1/lists/$id", "DELETE")
            _state.update { cur ->
                if (cur.scope == TaskScope.CustomList(id)) {
                    cur.copy(scope = TaskScope.Today, selectedTaskId = null)
                } else {
                    cur
                }
            }
            refresh(minSeq = ack.syncSeq)
            showToast("已删除清单")
        } catch (e: Exception) {
            showToast("删除清单失败：${e.message}")
        }
    }

    suspend fun saveTag(id: String?, name: String, color: String) {
        val client = apiClient ?: return
        val clean = name.trim().trimStart('#')
        if (clean.isEmpty()) return
        try {
            val body = mapToJsonObject(mapOf("name" to clean, "color" to color))
            val ack = if (id == null) client.sendAck("/api/v1/tags", "POST", body)
            else client.sendAck("/api/v1/tags/$id", "PATCH", body)
            refresh(minSeq = ack.syncSeq)
            showToast(if (id == null) "已新建标签 #$clean" else "已更新标签")
        } catch (e: Exception) {
            showToast("保存标签失败：${e.message}")
        }
    }

    suspend fun deleteTag(id: String) {
        val client = apiClient ?: return
        try {
            val targetName = _state.value.data?.tags?.firstOrNull { it.id == id }?.name
            val ack = client.sendAck("/api/v1/tags/$id", "DELETE")
            if (targetName != null && _state.value.scope == TaskScope.Tag(targetName)) {
                selectScope(TaskScope.Today)
            }
            refresh(minSeq = ack.syncSeq)
            showToast("已删除标签")
        } catch (e: Exception) {
            showToast("删除标签失败：${e.message}")
        }
    }

    suspend fun createMatrixView(name: String) {
        val client = apiClient ?: return
        val clean = name.trim()
        if (clean.isEmpty()) return
        try {
            val ack = client.sendAck("/api/v1/matrix-views", "POST", mapToJsonObject(mapOf("name" to clean)))
            refresh(minSeq = ack.syncSeq)
            showToast("已新建四象限视图「$clean」")
        } catch (e: Exception) {
            showToast("创建视图失败：${e.message}")
        }
    }

    suspend fun deleteMatrixView(id: String) {
        val client = apiClient ?: return
        try {
            val ack = client.sendAck("/api/v1/matrix-views/$id", "DELETE")
            refresh(minSeq = ack.syncSeq)
            showToast("已删除四象限视图")
        } catch (e: Exception) {
            showToast("删除失败：${e.message}")
        }
    }

    // MARK: - Independent Calendar Books, Third-Party Subscriptions & Events

    suspend fun createCalendar(
        name: String,
        color: String,
        calendarType: String = CalendarBookType.NORMAL.rawValue
    ): CalendarBookItem? {
        val client = apiClient ?: return null
        val clean = name.trim()
        if (clean.isEmpty()) return null
        val normalizedType = CalendarBookType.parse(calendarType)?.rawValue ?: CalendarBookType.NORMAL.rawValue
        val previousIds = _state.value.data?.calendars?.map { it.id }?.toSet().orEmpty()
        return try {
            val ack = client.sendAck(
                "/api/v1/calendars",
                "POST",
                mapToJsonObject(mapOf("name" to clean, "color" to color, "calendar_type" to normalizedType))
            )
            refresh(minSeq = ack.syncSeq)
            val refreshed = _state.value.data?.calendars.orEmpty()
            val created = ack.id?.takeIf { it.isNotBlank() }?.let { createdId ->
                refreshed.firstOrNull { it.id == createdId }
                    ?: CalendarBookItem(
                        id = createdId,
                        name = clean,
                        color = color,
                        calendar_type = normalizedType,
                        is_default = 0,
                        is_visible = 1
                    )
            } ?: refreshed.lastOrNull { it.id !in previousIds && it.name == clean }
                ?: refreshed.lastOrNull { it.id !in previousIds }
                ?: refreshed.lastOrNull { it.name == clean }
            showToast("已新建日历本「$clean」")
            created
        } catch (e: Exception) {
            showToast("新建日历本失败：${e.message}")
            null
        }
    }

    suspend fun updateCalendar(id: String, patch: Map<String, Any?>) {
        val client = apiClient ?: return
        try {
            val ack = client.sendAck("/api/v1/calendars/$id", "PATCH", mapToJsonObject(patch))
            refresh(minSeq = ack.syncSeq)
        } catch (e: Exception) {
            showToast("更新日历本失败：${e.message}")
        }
    }

    suspend fun deleteCalendar(id: String) {
        val client = apiClient ?: return
        try {
            val ack = client.sendAck("/api/v1/calendars/$id", "DELETE")
            refresh(minSeq = ack.syncSeq)
            showToast("已删除日历本")
        } catch (e: Exception) {
            showToast("删除日历本失败：${e.message}")
        }
    }

    suspend fun subscribeThirdPartyCalendar(
        presetKey: String? = null,
        url: String? = null,
        name: String? = null,
        color: String? = null
    ): Boolean {
        val client = apiClient ?: return false
        return try {
            val body = mapToJsonObject(buildMap {
                if (!presetKey.isNullOrBlank()) put("preset_key", presetKey)
                if (!url.isNullOrBlank()) put("url", url)
                if (!name.isNullOrBlank()) put("name", name)
                if (!color.isNullOrBlank()) put("color", color)
            })
            val ack = client.sendAck("/api/v1/calendar-subscriptions", "POST", body)
            refresh(minSeq = ack.syncSeq)
            showToast("已同步导入服务端并开启月底自动更新")
            true
        } catch (e: Exception) {
            showToast("导入日历失败：${e.message}")
            false
        }
    }

    suspend fun syncCalendarSubscription(subId: String) {
        val client = apiClient ?: return
        try {
            val ack = client.sendAck("/api/v1/calendar-subscriptions/$subId/sync", "POST")
            refresh(minSeq = ack.syncSeq)
            showToast("已拉取更新当年最新节假日消息")
        } catch (e: Exception) {
            showToast("同步失败：${e.message}")
        }
    }

    suspend fun unsubscribeCalendar(subId: String) {
        val client = apiClient ?: return
        try {
            val ack = client.sendAck("/api/v1/calendar-subscriptions/$subId", "DELETE")
            refresh(minSeq = ack.syncSeq)
            showToast("已取消订阅并移除关联日历")
        } catch (e: Exception) {
            showToast("取消订阅失败：${e.message}")
        }
    }

    suspend fun createCalendarEvent(
        title: String,
        calendarId: String = "cal_default",
        startAt: String,
        endAt: String,
        isAllDay: Boolean,
        location: String = "",
        notes: String = "",
        repeatType: String = "",
        repeatUntil: String = "",
        reminders: List<Int> = emptyList()
    ) {
        val client = apiClient ?: return
        val clean = title.trim()
        if (clean.isEmpty()) return
        try {
            val body = mapToJsonObject(buildMap {
                put("title", clean)
                put("calendar_id", calendarId)
                put("start_at", startAt)
                put("end_at", endAt)
                put("is_all_day", isAllDay)
                put("location", location)
                put("notes", notes)
                put("reminders", reminders)
                if (repeatType.isNotEmpty()) {
                    put("repeatRule", buildMap {
                        put("type", repeatType)
                        put("interval", 1)
                        if (repeatUntil.length >= 10) put("until", repeatUntil.substring(0, 10))
                    })
                }
            })
            val ack = client.sendAck("/api/v1/calendar-events", "POST", body)
            refresh(minSeq = ack.syncSeq)
            showToast("已创建日程「$clean」")
        } catch (e: Exception) {
            showToast("创建日程失败：${e.message}")
        }
    }

    suspend fun updateCalendarEvent(id: String, patch: Map<String, Any?>, toast: String? = null) {
        val client = apiClient ?: return
        try {
            val ack = client.sendAck("/api/v1/calendar-events/$id", "PATCH", mapToJsonObject(patch))
            refresh(minSeq = ack.syncSeq)
            if (toast != null) showToast(toast)
        } catch (e: Exception) {
            showToast("更新日程失败：${e.message}")
        }
    }

    suspend fun deleteCalendarEvent(id: String) {
        val client = apiClient ?: return
        try {
            val ack = client.sendAck("/api/v1/calendar-events/$id", "DELETE")
            if (_state.value.selectedEventId == id) selectEvent(null)
            refresh(minSeq = ack.syncSeq)
            showToast("已删除日程")
        } catch (e: Exception) {
            showToast("删除日程失败：${e.message}")
        }
    }

    // MARK: - Countdowns & Sticky Notes

    suspend fun saveCountdown(
        id: String?,
        title: String,
        targetDate: String,
        mode: String,
        includeStart: Boolean,
        coverGradient: String,
        note: String
    ) {
        val client = apiClient ?: return
        val clean = title.trim()
        if (clean.isEmpty()) return
        try {
            val body = mapToJsonObject(
                mapOf(
                    "title" to clean,
                    "target_date" to targetDate,
                    "mode" to mode,
                    "include_start_day" to includeStart,
                    "cover_gradient" to coverGradient,
                    "note" to note
                )
            )
            val ack = if (id == null) client.sendAck("/api/v1/countdowns", "POST", body)
            else client.sendAck("/api/v1/countdowns/$id", "PATCH", body)
            refresh(minSeq = ack.syncSeq)
            showToast(if (id == null) "已创建倒数日" else "已更新倒数日")
        } catch (e: Exception) {
            showToast("保存倒数日失败：${e.message}")
        }
    }

    suspend fun deleteCountdown(id: String) {
        val client = apiClient ?: return
        try {
            val ack = client.sendAck("/api/v1/countdowns/$id", "DELETE")
            refresh(minSeq = ack.syncSeq)
            showToast("已删除倒数日")
        } catch (e: Exception) {
            showToast("删除倒数日失败：${e.message}")
        }
    }

    suspend fun createStickyNote(title: String = "新便签", content: String = "", paperColor: String = "yellow") {
        val client = apiClient ?: return
        try {
            val body = mapToJsonObject(mapOf("title" to title, "content" to content, "paper_color" to paperColor))
            val ack = client.sendAck("/api/v1/sticky-notes", "POST", body)
            refresh(minSeq = ack.syncSeq)
            showToast("已新建便签")
        } catch (e: Exception) {
            showToast("创建便签失败：${e.message}")
        }
    }

    suspend fun updateStickyNote(id: String, patch: Map<String, Any?>) {
        val client = apiClient ?: return
        try {
            val ack = client.sendAck("/api/v1/sticky-notes/$id", "PATCH", mapToJsonObject(patch))
            refresh(minSeq = ack.syncSeq)
        } catch (e: Exception) {
            showToast("更新便签失败：${e.message}")
        }
    }

    suspend fun deleteStickyNote(id: String) {
        val client = apiClient ?: return
        try {
            val ack = client.sendAck("/api/v1/sticky-notes/$id", "DELETE")
            refresh(minSeq = ack.syncSeq)
            showToast("已删除便签")
        } catch (e: Exception) {
            showToast("删除便签失败：${e.message}")
        }
    }

    // MARK: - Preferences & Test Notification

    suspend fun updatePreferences(patch: Map<String, Any?>) {
        val client = apiClient ?: return
        try {
            val ack = client.sendAck("/api/v1/settings", "PUT", mapToJsonObject(patch))
            refresh(minSeq = ack.syncSeq)
        } catch (e: Exception) {
            showToast("设置保存失败：${e.message}")
        }
    }

    fun sendTestNotification() {
        val prefs = _state.value.data?.preferences ?: AppPreferences()
        NotificationHelper.sendTestNotification(
            context = appContext,
            summaryRule = prefs.defaultSummaryLabel,
            playSound = prefs.effectiveNotifySound
        )
        showToast("已发送安卓系统原生测试通知")
    }

    // MARK: - Cross-Server Full Backup Export & Import

    suspend fun fetchBackupExportJson(): String? {
        val client = apiClient ?: return null
        _state.update { it.copy(isBackupBusy = true) }
        return try {
            client.exportBackupJson()
        } catch (e: Exception) {
            showToast("导出备份失败：${e.message}")
            null
        } finally {
            _state.update { it.copy(isBackupBusy = false) }
        }
    }

    fun stageBackupImport(rawJson: String, fileName: String) {
        val draft = BackupImportDraft.parse(rawJson, fileName)
        if (draft == null) {
            showToast("所选文件不是有效的 LaPlace List 备份格式")
            return
        }
        _state.update { it.copy(pendingBackupImport = draft) }
    }

    fun cancelBackupImport() {
        _state.update { it.copy(pendingBackupImport = null) }
    }

    suspend fun executeBackupImport(draft: BackupImportDraft, mode: String): Boolean {
        val client = apiClient ?: return false
        _state.update { it.copy(isBackupBusy = true) }
        return try {
            val res = client.importBackupJson(draft.rawJson, mode)
            _state.update { it.copy(pendingBackupImport = null, selectedTaskId = null, selectedEventId = null) }
            refresh(minSeq = res.syncSeq)
            val c = res.imported
            showToast("导入完成：${c?.tasks ?: 0} 任务 · ${c?.lists ?: 0} 清单 · ${c?.calendars ?: 0} 日历 · ${c?.calendarEvents ?: 0} 日程")
            true
        } catch (e: Exception) {
            showToast("导入同步失败：${e.message}")
            false
        } finally {
            _state.update { it.copy(isBackupBusy = false) }
        }
    }
}
