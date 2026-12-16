package io.github.icexxl.etax.channel.openclaw

import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** 会话上下文用量摘要（与宿主 UI 解耦）。 */
data class OpenClawContextUsage(
    val contextTokens: Int,
    val contextWindow: Int? = null,
    val compactionCount: Int? = null,
    val inputTokens: Int? = null,
    val outputTokens: Int? = null,
    val cacheRead: Int? = null,
    val cacheWrite: Int? = null,
    val estimatedCostUsd: Double? = null,
)

/** 待上传附件条目（支持批量顺序上传，携带本地缓存路径供气泡直接预览与打开）。 */
data class OpenClawUploadItem(
    val name: String,
    val mime: String,
    val bytes: ByteArray,
    val localPath: String? = null,
)

/**
 * 主界面 OpenClaw 模式的状态机。
 *
 * 与旧的 OpenClawChatStore 的区别：
 * - 会话列表来自服务端（/sessions），3 秒刷新，删除会同步消失
 * - agent 可切换，每个 agent 独立会话列表
 * - 打开会话时拉 /history，之后用全局游标增量补齐
 */
class OpenClawHomeStore(
    private val client: OpenClawApi,
    private val settings: OpenClawSettings,
    private val notifier: OpenClawNotifier? = null,
    private val onMessageAlert: ((sessionKey: String, agentName: String, body: String) -> Unit)? = null,
    private val onEvictConnections: () -> Unit = {},
    private val warnLog: (String) -> Unit = {},
) {
    data class UiState(
        val agents: List<AgentDto> = emptyList(),
        val currentAgentId: String = "",
        val sessions: List<SessionDto> = emptyList(),
        val currentSessionKey: String? = null,
        val messages: List<OpenClawMessage> = emptyList(),
        val isLoadingAgents: Boolean = false,
        val isLoadingSessions: Boolean = false,
        val isLoadingHistory: Boolean = false,
        /** 当前会话是否还有更早的消息可加载。 */
        val hasMoreHistory: Boolean = false,
        /** 正在加载更早的一页（顶部「加载更早」）。 */
        val isLoadingMoreHistory: Boolean = false,
        val sending: Boolean = false,
        val running: Boolean = false,
        val error: String? = null,
        /** 当前会话在最近一次刷新中被服务端删除了。 */
        val currentSessionDeleted: Boolean = false,
        /** 有未读活动的会话 key。 */
        val unreadSessions: Set<String> = emptySet(),
        /** 最近一次轮询成功的时间（0=从未）。 */
        val lastPollAt: Long = 0L,
        /** 最近一次真正收到新消息的时间（0=从未）。 */
        val lastRecordAt: Long = 0L,
        /** 侧栏是否显示归档会话（持久化在设置里）。 */
        val showArchived: Boolean = false,
        /** 可选：由历史端点返回的当前会话模型与上下文用量。 */
        val historyModel: String? = null,
        val historyModelProvider: String? = null,
        val historyTotalTokens: Int? = null,
        val historyContextTokens: Int? = null,
        val historyThinkingLevel: String? = null,
        val historyCompactionCount: Int? = null,
        val historyInputTokens: Int? = null,
        val historyOutputTokens: Int? = null,
        val historyCacheRead: Int? = null,
        val historyCacheWrite: Int? = null,
        val historyEstimatedCostUsd: Double? = null,
        /** 当前 agent 可切换的模型目录（插件 0.7.14+）。 */
        val models: List<ModelOptionDto> = emptyList(),
        val isLoadingModels: Boolean = false,
        val isSwitchingModel: Boolean = false,
        /** 当前 agent 可用的斜杠指令与 Skills（插件 0.8.0+）。 */
        val commands: List<CommandOptionDto> = emptyList(),
        val isLoadingCommands: Boolean = false,
        /** 实时流式运行态（插件 0.8.0+）。 */
        val liveActive: Boolean = false,
        /** 流式已结束但终态 Record 尚未落入 messages 的短暂衔接期，避免预览气泡先消失导致列表塌陷跳底。 */
        val liveFinishing: Boolean = false,
        val liveCompacting: Boolean = false,
        val liveRunId: String? = null,
        val liveText: String = "",
        val liveReasoning: String = "",
        val liveTools: List<OpenClawToolStep> = emptyList(),
        /** 会话控制操作状态（中止 / 压缩 / 重置 / 思考强度）。 */
        val isAborting: Boolean = false,
        val isCompacting: Boolean = false,
        val isResetting: Boolean = false,
        val isSwitchingThinking: Boolean = false,
        /** 轻量正向提示（如压缩/重置完成）。 */
        val statusBanner: String? = null,
    ) {
        val isRunActive: Boolean
            get() = running || liveActive

        val activeModelLabel: String?
            get() {
                val session = sessions.firstOrNull { it.sessionKey == currentSessionKey }
                val agent = agents.firstOrNull { it.id == currentAgentId }
                return session?.model?.takeIf { it.isNotBlank() }
                    ?: historyModel?.takeIf { it.isNotBlank() }
                    ?: agent?.model?.takeIf { it.isNotBlank() }
            }

        val activeModelProvider: String?
            get() {
                val session = sessions.firstOrNull { it.sessionKey == currentSessionKey }
                val agent = agents.firstOrNull { it.id == currentAgentId }
                return session?.modelProvider?.takeIf { it.isNotBlank() }
                    ?: historyModelProvider?.takeIf { it.isNotBlank() }
                    ?: agent?.modelProvider?.takeIf { it.isNotBlank() }
            }

        val activeThinkingLevel: String?
            get() {
                val session = sessions.firstOrNull { it.sessionKey == currentSessionKey }
                return session?.thinkingLevel?.takeIf { it.isNotBlank() }
                    ?: historyThinkingLevel?.takeIf { it.isNotBlank() }
            }

        val activeContextUsage: OpenClawContextUsage?
            get() {
                val session = sessions.firstOrNull { it.sessionKey == currentSessionKey }
                val agent = agents.firstOrNull { it.id == currentAgentId }
                val used = session?.totalTokens?.takeIf { it > 0 }
                    ?: historyTotalTokens?.takeIf { it > 0 }
                    ?: return null
                val window = session?.contextTokens?.takeIf { it > 0 }
                    ?: historyContextTokens?.takeIf { it > 0 }
                    ?: agent?.contextTokens?.takeIf { it > 0 }
                return OpenClawContextUsage(
                    contextTokens = used,
                    contextWindow = window,
                    compactionCount = session?.compactionCount ?: historyCompactionCount,
                    inputTokens = session?.inputTokens ?: historyInputTokens,
                    outputTokens = session?.outputTokens ?: historyOutputTokens,
                    cacheRead = session?.cacheRead ?: historyCacheRead,
                    cacheWrite = session?.cacheWrite ?: historyCacheWrite,
                    estimatedCostUsd = session?.estimatedCostUsd ?: historyEstimatedCostUsd,
                )
            }
    }

    private val _state = MutableStateFlow(
        UiState(showArchived = settings.showArchivedSessions()),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** 恢复上次的拉取游标，避免重启后重复处理或丢失积压。 */
    private var cursorLoaded = false
    private val lock = Any()
    private var scope: CoroutineScope? = null
    private var sessionPollJob: Job? = null
    private var messagePollJob: Job? = null
    private var streamPollJob: Job? = null
    private var sseJob: Job? = null
    private var liveFinalizeFallbackJob: Job? = null
    @Volatile private var sseSubscription: OpenClawEventSubscription? = null
    @Volatile private var sseSupported = true
    @Volatile private var sseConnected = false
    @Volatile private var sseSessionKey: String? = null
    private var streamSupported = true
    private var streamRev = 0L
    private var lastSeq = 0L
    private var runningSince = 0L
    /** 当前会话历史分页游标（插件 transcript seq）。 */
    private var historyCursor: Long? = null
    /** sessionKey -> 上次已读时间（毫秒）；从 SharedPreferences 恢复，重启不丢未读。 */
    private val lastSeenAt = settings.loadLastSeenAt().toMutableMap()
    private var pollingEnabled = true
    private var pollFailures = 0
    private var sessionsJob: Job? = null
    private var appForeground = true
    private var chatScreenVisible = true
    private var pendingOpenSession: String? = null
    private var connection = settings.load()
    private var generation = 0L
    private var sessionsRequest = 0L
    /** 本地新建、服务端尚未出现的会话 key。 */
    private val locallyCreated = mutableSetOf<String>()
    private data class UploadRetry(
        val items: List<OpenClawUploadItem>,
        val caption: String,
        val includeCaptionOnFirst: Boolean,
    )
    private val failedUploads = mutableMapOf<String, UploadRetry>()

    /** 上次加载 agent 列表时的可见性签名，用于检测设置页的勾选变化。 */
    private var visibleSignature: String? = null
    /** 首轮只对齐游标，避免把历史消息全部弹成通知。 */
    private var primed = false
    /** 若当前列表由本地缓存秒开预填，记录其 sessionKey；服务端历史返回后无缝替换为权威历史。 */
    private var cachedSnapshotSession: String? = null
    /** 已完成一次服务端历史拉取的 sessionKey。 */
    private var historySyncedSession: String? = null

    fun attach(scope: CoroutineScope) {
        this.scope = scope
        if (!cursorLoaded) {
            cursorLoaded = true
            lastSeq = settings.lastSeq()
            val restoredSession = settings.lastSessionKey()
            // agent 可能还没被显式选过，从会话 key（agent:<id>:...）里补出来
            val agentFromSession = Regex("^agent:([^:]+):").find(restoredSession)
                ?.groupValues?.getOrNull(1)
                ?: ""
            val restoredAgent = settings.lastAgentId().ifBlank { agentFromSession }
            val matchingSession = restoredSession.takeIf {
                agentFromSession.isNotBlank() && agentFromSession == restoredAgent
            }
            if (restoredAgent.isNotBlank() || matchingSession != null) {
                val cached = matchingSession?.let { runCatching { settings.loadCachedMessages(it) }.getOrDefault(emptyList()) }
                    .orEmpty()
                cachedSnapshotSession = if (cached.isNotEmpty()) matchingSession else null
                _state.value = _state.value.copy(
                    currentAgentId = restoredAgent,
                    currentSessionKey = matchingSession,
                    messages = cached,
                )
                if (appForeground && chatScreenVisible) {
                    activeForegroundSessionKey = matchingSession
                }
            }
        }
    }

    /**
     * 拉取某个会话的历史并合并进当前列表。
     * 进程被系统回收后重建、或从后台恢复时也用它，避免「会话在但消息是空的」。
     */
    private fun loadHistoryInto(sessionKey: String) {
        val activeScope = scope ?: return
        historyCursor = null
        _state.value = _state.value.copy(
            isLoadingHistory = true,
            hasMoreHistory = false,
            isLoadingMoreHistory = false,
        )
        val requestGeneration = generation
        val config = config()
        activeScope.launch {
            client.history(config, sessionKey, HISTORY_LIMIT).fold(
                onSuccess = { response ->
                    if (requestGeneration != generation || _state.value.currentSessionKey != sessionKey) return@fold
                    val loaded = response.messages.mapNotNull { it.toMessage() }
                        .map { it.copy(conversationId = sessionKey) }
                    historyCursor = response.nextBefore
                    historySyncedSession = sessionKey
                    val previousMessages = _state.value.messages
                    val baseMessages = if (cachedSnapshotSession == sessionKey) {
                        cachedSnapshotSession = null
                        previousMessages.filter { it.pending || it.failed }
                    } else {
                        previousMessages
                    }
                    val enrichedLoaded = preserveLocalUserAttachments(previousMessages, loaded)
                    val merged = mergeMessages(baseMessages, enrichedLoaded)
                    persistMessageCache(sessionKey, merged)
                    _state.value = _state.value.copy(
                        messages = merged,
                        isLoadingHistory = false,
                        hasMoreHistory = response.hasMore,
                        historyModel = response.model ?: _state.value.historyModel,
                        historyModelProvider = response.modelProvider ?: _state.value.historyModelProvider,
                        historyTotalTokens = response.totalTokens ?: _state.value.historyTotalTokens,
                        historyContextTokens = response.contextTokens ?: _state.value.historyContextTokens,
                        historyThinkingLevel = response.thinkingLevel ?: _state.value.historyThinkingLevel,
                        historyCompactionCount = response.compactionCount ?: _state.value.historyCompactionCount,
                        historyInputTokens = response.inputTokens ?: _state.value.historyInputTokens,
                        historyOutputTokens = response.outputTokens ?: _state.value.historyOutputTokens,
                        historyCacheRead = response.cacheRead ?: _state.value.historyCacheRead,
                        historyCacheWrite = response.cacheWrite ?: _state.value.historyCacheWrite,
                        historyEstimatedCostUsd = response.estimatedCostUsd ?: _state.value.historyEstimatedCostUsd,
                        error = null,
                    )
                },
                onFailure = { failure ->
                    if (requestGeneration != generation || _state.value.currentSessionKey != sessionKey) return@fold
                    _state.value = _state.value.copy(
                        isLoadingHistory = false,
                        hasMoreHistory = false,
                        error = failure.message ?: "加载历史失败",
                    )
                },
            )
        }
    }

    /**
     * 回到前台（或进程被回收后重建）：丢弃可能已失效的连接、清掉错误状态，
     * 并强制刷新 agent / 会话 / 当前会话历史，避免长时间后台后画面空白。
     */
    fun onAppResumed() {
        syncConnection()
        appForeground = true
        activeForegroundSessionKey = if (chatScreenVisible) _state.value.currentSessionKey else null
        pollFailures = 0
        // 休眠或切换网络后连接池里的旧 socket 往往已经失效，先清掉
        runCatching { onEvictConnections() }
        cancelSse()
        if (!config().isConfigured) return
        syncSavedPushToken()
        if (_state.value.error != null) _state.value = _state.value.copy(error = null)
        loadAgents()
        if (_state.value.currentAgentId.isNotBlank()) loadSessions()
        val sessionKey = _state.value.currentSessionKey
        if (sessionKey != null && (_state.value.messages.isEmpty() || historySyncedSession != sessionKey)) {
            _state.value = _state.value.copy(isLoadingHistory = true)
            loadHistoryInto(sessionKey)
        }
        ensureJobs()
    }

    fun config(): OpenClawConfig = settings.load()

    fun mediaClient(): OpenClawApi = client

    fun saveConfig(config: OpenClawConfig) {
        settings.save(config)
        syncConnection()
        _state.value = _state.value.copy(error = null)
    }

    /** 首次进入 OpenClaw 模式时调用。 */
    fun start() {
        syncConnection()
        val activeScope = scope ?: return
        val config = config()
        if (!config.isConfigured) {
            _state.value = _state.value.copy(error = "请先在设置里填写 Gateway 地址与 Token")
            return
        }
        syncSavedPushToken()
        if (_state.value.agents.isNotEmpty() || _state.value.isLoadingAgents) {
            ensureJobs()
            return
        }
        loadAgents()
    }

    /** 自检：立刻拉取一次（不等长轮询）。 */
    fun checkNow() {
        syncConnection()
        val activeScope = scope ?: return
        val config = config()
        if (!config.isConfigured) return
        val requestGeneration = generation
        activeScope.launch {
            client.pull(config, lastSeq, 0).fold(
                onSuccess = { response ->
                    if (requestGeneration != generation) return@fold
                    pollFailures = 0
                    if (_state.value.error?.startsWith("OpenClaw 连接中断") == true) {
                        _state.value = _state.value.copy(error = null)
                    }
                    _state.value = _state.value.copy(lastPollAt = System.currentTimeMillis())
                    handleRecords(response.records, config)
                },
                onFailure = { },
            )
        }
    }

    /** 设置页保存后强制重新拉取 agent（同一 Activity 内导航不会触发 ON_START）。 */
    fun reloadAgents() {
        syncConnection()
        visibleSignature = null
        syncSavedPushToken(force = true)
        loadAgents()
    }

    /** 同步本机 FCM Token 到 OpenClaw 插件；相同连接与 Token 只上报一次。 */
    fun syncPushToken(token: String, force: Boolean = false) {
        val clean = token.trim()
        if (clean.isEmpty()) return
        settings.saveFcmToken(clean)
        val config = config()
        val base = config.normalizedBaseUrl() ?: return
        if (!config.isConfigured) return
        val signature = "$base|${clean.hashCode()}|${config.token.hashCode()}"
        if (!force && signature == settings.fcmRegisteredSignature()) return
        val activeScope = scope ?: return
        val deviceId = settings.deviceId()
        activeScope.launch {
            client.registerPushToken(config, deviceId, clean).onSuccess {
                settings.saveFcmRegisteredSignature(signature)
            }
        }
    }

    private fun syncSavedPushToken(force: Boolean = false) {
        val saved = settings.fcmToken()
        if (saved.isNotBlank()) syncPushToken(saved, force = force)
    }

    /** 设置页改了勾选后，回到前台时刷新 agent 列表。 */
    fun refreshAgentsIfSelectionChanged() {
        val signature = settings.visibleAgentIds().sorted().joinToString(",")
        if (signature == visibleSignature) return
        loadAgents()
    }

    private fun loadAgents() {
        syncConnection()
        val activeScope = scope ?: return
        _state.value = _state.value.copy(isLoadingAgents = true, error = null)
        visibleSignature = settings.visibleAgentIds().sorted().joinToString(",")
        val config = config()
        val requestGeneration = generation
        activeScope.launch {
            client.agents(config).fold(
                onSuccess = { response ->
                    if (requestGeneration != generation) return@fold
                    // 只保留设置页勾选的 agent；没勾选过则显示全部
                    val visible = settings.visibleAgentIds().toSet()
                    val agents = if (visible.isEmpty()) {
                        response.agents
                    } else {
                        response.agents.filter { it.id in visible }.ifEmpty { response.agents }
                    }
                    val ids = agents.map { it.id }
                    val preferred = when {
                        _state.value.currentAgentId in ids -> _state.value.currentAgentId
                        else -> response.defaultAgentId.takeIf { it in ids }
                            ?: ids.firstOrNull().orEmpty()
                    }
                    val agentChanged = _state.value.currentAgentId.isNotBlank() &&
                        _state.value.currentAgentId != preferred
                    if (agentChanged) {
                        settings.saveLastAgentId(preferred)
                        settings.saveLastSessionKey("")
                        historyCursor = null
                        failedUploads.clear()
                    }
                    _state.value = _state.value.copy(
                        agents = agents,
                        currentAgentId = preferred,
                        currentSessionKey = if (agentChanged) null else _state.value.currentSessionKey,
                        sessions = if (agentChanged) emptyList() else _state.value.sessions,
                        messages = if (agentChanged) emptyList() else _state.value.messages,
                        models = if (agentChanged) emptyList() else _state.value.models,
                        isLoadingHistory = if (agentChanged) false else _state.value.isLoadingHistory,
                        isLoadingAgents = false,
                    )
                    pendingOpenSession?.let { pending ->
                        val target = agentOf(pending)
                        if (target in ids && target != _state.value.currentAgentId) {
                            selectAgent(target)
                            ensureJobs()
                            return@fold
                        }
                    }
                    loadSessions()
                    loadModels()
                    loadCommands()
                    val activeSession = _state.value.currentSessionKey
                    if (!agentChanged && activeSession != null &&
                        (_state.value.messages.isEmpty() || historySyncedSession != activeSession) &&
                        !_state.value.isLoadingHistory
                    ) {
                        loadHistoryInto(activeSession)
                    }
                    ensureJobs()
                },
                onFailure = { failure ->
                    if (requestGeneration != generation) return@fold
                    _state.value = _state.value.copy(
                        isLoadingAgents = false,
                        // 已有列表时保持原样，避免后台恢复瞬间的抖动弹出一整条错误
                        error = if (_state.value.agents.isEmpty()) {
                            failure.message ?: "获取 agent 列表失败"
                        } else {
                            _state.value.error
                        },
                    )
                },
            )
        }
    }

    fun stop() {
        activeForegroundSessionKey = null
        sessionPollJob?.cancel()
        messagePollJob?.cancel()
        streamPollJob?.cancel()
        cancelSse()
        sessionPollJob = null
        messagePollJob = null
        streamPollJob = null
    }

    /** 系统网络切换（Wi-Fi ↔ 5G）时调用：立即断开可能半开的旧长连接、清池并秒重连。 */
    fun onNetworkChanged() {
        runCatching { onEvictConnections() }
        if (!pollingEnabled || scope == null || !config().isConfigured) return
        pollFailures = 0
        cancelSse()
        messagePollJob?.cancel()
        messagePollJob = null
        streamPollJob?.cancel()
        streamPollJob = null
        if (_state.value.agents.isNotEmpty()) {
            ensureJobs()
            if (appForeground && _state.value.currentAgentId.isNotBlank()) {
                loadSessions()
            }
        }
    }

    /** 标记用户当前是否正停留在 OpenClaw 聊天主舞台（切到设置页/模型对话时置 false，避免抑制新消息通知）。 */
    fun setChatScreenVisible(visible: Boolean) {
        if (chatScreenVisible == visible) return
        chatScreenVisible = visible
        activeForegroundSessionKey = if (appForeground && chatScreenVisible) {
            _state.value.currentSessionKey
        } else {
            null
        }
    }

    /**
     * 是否允许在后台完全休眠停轮询：
     * 1. 用户开启了“后台休眠省电”
     * 2. FCM 令牌已成功注册到服务端（否则停轮询将彻底收不到提醒）
     * 3. 当前没有正在等待回复的进行中任务（发完消息立刻切后台时，保持 /pull 直到回复到达并弹提醒再休眠）
     */
    private fun canBackgroundSleep(): Boolean =
        settings.backgroundSleepEnabled() &&
            settings.fcmRegisteredSignature().isNotBlank() &&
            !_state.value.isRunActive &&
            !_state.value.sending

    private fun stopPollingJobs() {
        sessionPollJob?.cancel()
        messagePollJob?.cancel()
        streamPollJob?.cancel()
        sessionPollJob = null
        messagePollJob = null
        streamPollJob = null
    }

    /** 前后台切换：前台走单连接 SSE；若任务进行中切后台则保留 SSE 给流体云实时进度，空闲且 FCM 已就绪时休眠停轮询。 */
    fun setAppForeground(foreground: Boolean) {
        activeForegroundSessionKey = if (foreground && chatScreenVisible) _state.value.currentSessionKey else null
        if (appForeground == foreground) return
        appForeground = foreground
        if (!foreground) {
            if (canBackgroundSleep()) {
                cancelSse()
                stopPollingJobs()
                return
            }
            if (!(_state.value.isRunActive || _state.value.sending)) {
                cancelSse()
            }
        }
        setPollingEnabled(true)
    }

    /** 宿主前后台切换统一入口：后台降频、从后台回到前台时清旧连接并刷新。 */
    fun onHostForegroundChanged(foreground: Boolean) {
        if (foreground) {
            if (!appForeground) {
                onAppResumed()
            } else {
                refreshAgentsIfSelectionChanged()
            }
        } else {
            setAppForeground(false)
        }
    }

    /** 从通知点击进入指定会话。 */
    fun openSession(sessionKey: String) {
        syncConnection()
        val agentId = agentOf(sessionKey).takeIf { it.isNotBlank() } ?: return
        pendingOpenSession = sessionKey
        when {
            _state.value.agents.isEmpty() -> {
                selectAgent(agentId)
                start()
            }
            _state.value.currentAgentId != agentId -> selectAgent(agentId)
            else -> {
                selectSession(sessionKey)
                pendingOpenSession = null
            }
        }
    }

    /** 前后台切换时暂停/恢复轮询，避免后台耗电。 */
    fun setPollingEnabled(enabled: Boolean) {
        pollingEnabled = enabled
        if (enabled) {
            if (scope != null && _state.value.agents.isNotEmpty()) ensureJobs()
        } else {
            sessionPollJob?.cancel()
            messagePollJob?.cancel()
            streamPollJob?.cancel()
            cancelSse()
            sessionPollJob = null
            messagePollJob = null
            streamPollJob = null
        }
    }

    fun selectAgent(agentId: String) {
        if (agentId.isBlank() || agentId == _state.value.currentAgentId) return
        if (pendingOpenSession != null && agentOf(pendingOpenSession.orEmpty()) != agentId) {
            pendingOpenSession = null
        }
        generation++
        sessionsRequest++
        cancelSse()
        historyCursor = null
        cachedSnapshotSession = null
        historySyncedSession = null
        failedUploads.clear()
        settings.saveLastAgentId(agentId)
        settings.saveLastSessionKey("")
        streamRev = 0L
        _state.value = _state.value.copy(
            currentAgentId = agentId,
            sessions = emptyList(),
            currentSessionKey = null,
            messages = emptyList(),
            models = emptyList(),
            commands = emptyList(),
            isLoadingModels = false,
            isLoadingCommands = false,
            isSwitchingModel = false,
            isSwitchingThinking = false,
            liveActive = false,
            liveFinishing = false,
            liveCompacting = false,
            liveRunId = null,
            liveText = "",
            liveReasoning = "",
            liveTools = emptyList(),
            historyModel = null,
            historyModelProvider = null,
            historyTotalTokens = null,
            historyContextTokens = null,
            historyThinkingLevel = null,
            historyCompactionCount = null,
            historyInputTokens = null,
            historyOutputTokens = null,
            historyCacheRead = null,
            historyCacheWrite = null,
            historyEstimatedCostUsd = null,
            isLoadingHistory = false,
            isLoadingSessions = false,
            currentSessionDeleted = false,
            sending = false,
            running = false,
            hasMoreHistory = false,
            isLoadingMoreHistory = false,
            error = null,
            statusBanner = null,
        )
        loadSessions()
        loadModels(force = true)
        loadCommands(force = true)
    }

    /** 侧栏过滤开关：显示/隐藏 OpenClaw 侧已归档的会话。 */
    fun setShowArchived(show: Boolean) {
        if (show == _state.value.showArchived) return
        settings.saveShowArchivedSessions(show)
        sessionsRequest++
        _state.value = _state.value.copy(showArchived = show, sessions = emptyList())
        loadSessions()
    }

    fun selectSession(sessionKey: String) {
        pendingOpenSession = null
        if (sessionKey == _state.value.currentSessionKey) return
        markSeen(sessionKey)
        // P1-9：进入会话即清掉该会话的通知
        runCatching { notifier?.clear(sessionKey) }
        settings.saveLastSessionKey(sessionKey)
        failedUploads.clear()
        historyCursor = null
        streamRev = 0L
        val cached = runCatching { settings.loadCachedMessages(sessionKey) }.getOrDefault(emptyList())
        cachedSnapshotSession = if (cached.isNotEmpty()) sessionKey else null
        historySyncedSession = null
        _state.value = _state.value.copy(
            currentSessionKey = sessionKey,
            messages = cached,
            isLoadingHistory = cached.isEmpty(),
            hasMoreHistory = false,
            isLoadingMoreHistory = false,
            currentSessionDeleted = false,
            liveActive = false,
            liveFinishing = false,
            liveCompacting = false,
            liveRunId = null,
            liveText = "",
            liveReasoning = "",
            liveTools = emptyList(),
            historyModel = null,
            historyModelProvider = null,
            historyTotalTokens = null,
            historyContextTokens = null,
            historyThinkingLevel = null,
            historyCompactionCount = null,
            historyInputTokens = null,
            historyOutputTokens = null,
            historyCacheRead = null,
            historyCacheWrite = null,
            historyEstimatedCostUsd = null,
            unreadSessions = _state.value.unreadSessions - sessionKey,
            error = null,
            statusBanner = null,
        )
        if (appForeground && chatScreenVisible) activeForegroundSessionKey = sessionKey
        loadHistoryInto(sessionKey)
        restartSseIfSessionChanged(sessionKey)
    }

    /** 顶部「加载更早」：按游标取上一页 50 条，插入到当前消息列表前面。 */
    fun loadMoreHistory() {
        val sessionKey = _state.value.currentSessionKey ?: return
        val cursor = historyCursor ?: return
        if (_state.value.isLoadingMoreHistory || !_state.value.hasMoreHistory) return
        val activeScope = scope ?: return
        _state.value = _state.value.copy(isLoadingMoreHistory = true, error = null)
        val requestGeneration = generation
        val config = config()
        activeScope.launch {
            client.history(config, sessionKey, HISTORY_LIMIT, cursor).fold(
                onSuccess = { response ->
                    if (requestGeneration != generation || _state.value.currentSessionKey != sessionKey) return@fold
                    val loaded = response.messages.mapNotNull { it.toMessage() }
                        .map { it.copy(conversationId = sessionKey) }
                    historyCursor = response.nextBefore
                    _state.value = _state.value.copy(
                        messages = mergeMessages(_state.value.messages, loaded),
                        isLoadingMoreHistory = false,
                        hasMoreHistory = response.hasMore,
                    )
                },
                onFailure = { failure ->
                    if (requestGeneration != generation || _state.value.currentSessionKey != sessionKey) return@fold
                    _state.value = _state.value.copy(
                        isLoadingMoreHistory = false,
                        error = failure.message ?: "加载更早的消息失败",
                    )
                },
            )
        }
    }

    /** 在指定 agent 下新建会话并切换过去。 */
    fun newSession(agentId: String = _state.value.currentAgentId) {
        val id = "c_" + UUID.randomUUID().toString().replace("-", "").take(12)
        val key = "agent:$agentId:eta:direct:$id"
        locallyCreated.add(key)
        val placeholder = SessionDto(
            sessionKey = key,
            label = "新会话",
            agentId = agentId,
            channel = "eta",
            updatedAt = System.currentTimeMillis(),
            hasActiveRun = false,
        )
        markSeen(key)
        settings.saveLastSessionKey(key)
        historyCursor = null
        cachedSnapshotSession = null
        historySyncedSession = key
        streamRev = 0L
        _state.value = _state.value.copy(
            currentSessionKey = key,
            sessions = listOf(placeholder) + _state.value.sessions,
            messages = emptyList(),
            hasMoreHistory = false,
            isLoadingMoreHistory = false,
            currentSessionDeleted = false,
            liveActive = false,
            liveFinishing = false,
            liveCompacting = false,
            liveRunId = null,
            liveText = "",
            liveReasoning = "",
            liveTools = emptyList(),
            historyModel = null,
            historyModelProvider = null,
            historyTotalTokens = null,
            historyContextTokens = null,
            historyThinkingLevel = null,
            historyCompactionCount = null,
            historyInputTokens = null,
            historyOutputTokens = null,
            historyCacheRead = null,
            historyCacheWrite = null,
            historyEstimatedCostUsd = null,
            error = null,
            statusBanner = null,
        )
        if (appForeground && chatScreenVisible) activeForegroundSessionKey = key
        restartSseIfSessionChanged(key)
    }

    /** 拉取当前 agent 可用的斜杠指令与已装 Skills（兼容旧版插件 404 时静默退回默认常用指令）。 */
    fun loadCommands(force: Boolean = false) {
        val activeScope = scope ?: return
        val agentId = _state.value.currentAgentId.takeIf { it.isNotBlank() } ?: return
        val config = config()
        if (!config.isConfigured) return
        if (!force && (_state.value.isLoadingCommands || _state.value.commands.isNotEmpty())) return
        val requestGeneration = generation
        _state.value = _state.value.copy(isLoadingCommands = true)
        activeScope.launch {
            client.commands(config, agentId).fold(
                onSuccess = { response ->
                    if (requestGeneration != generation || _state.value.currentAgentId != agentId) return@fold
                    _state.value = _state.value.copy(
                        commands = response.commands,
                        isLoadingCommands = false,
                    )
                },
                onFailure = {
                    if (requestGeneration != generation || _state.value.currentAgentId != agentId) return@fold
                    _state.value = _state.value.copy(isLoadingCommands = false)
                },
            )
        }
    }

    /** 切换当前会话思考强度（off / minimal / low / medium / high / xhigh / adaptive / default）。 */
    fun selectThinkingLevel(level: String) {
        val activeScope = scope ?: return
        val config = config()
        if (!config.isConfigured) {
            _state.value = _state.value.copy(error = "请先在设置里填写 Gateway 地址与 Token")
            return
        }
        val agentId = _state.value.currentAgentId.takeIf { it.isNotBlank() } ?: return
        if (_state.value.currentSessionKey == null) {
            newSession(agentId)
        }
        val sessionKey = _state.value.currentSessionKey ?: return
        val requestGeneration = generation
        _state.value = _state.value.copy(isSwitchingThinking = true, error = null)
        activeScope.launch {
            client.setSessionThinking(config, sessionKey, level).fold(
                onSuccess = { response ->
                    if (requestGeneration != generation) return@fold
                    val nextLevel = response.thinkingLevel?.takeIf { it.isNotBlank() }
                    val updatedSessions = _state.value.sessions.map { item ->
                        if (item.sessionKey == sessionKey) item.copy(thinkingLevel = nextLevel) else item
                    }
                    _state.value = _state.value.copy(
                        sessions = updatedSessions,
                        historyThinkingLevel = if (_state.value.currentSessionKey == sessionKey) nextLevel else _state.value.historyThinkingLevel,
                        isSwitchingThinking = false,
                        error = null,
                    )
                    loadSessions()
                },
                onFailure = { failure ->
                    if (requestGeneration != generation) return@fold
                    val message = when (failure) {
                        is OpenClawClient.Failure.Http -> when (failure.code) {
                            404 -> "当前渠道插件不支持切换思考强度，请升级到 0.8.0+"
                            else -> "切换思考强度失败（HTTP ${failure.code}）"
                        }
                        else -> failure.message ?: "切换思考强度失败"
                    }
                    _state.value = _state.value.copy(isSwitchingThinking = false, error = message)
                },
            )
        }
    }

    /** 中止当前会话正在运行的任务。 */
    fun abortRun() {
        val activeScope = scope ?: return
        val sessionKey = _state.value.currentSessionKey ?: return
        val config = config()
        if (!config.isConfigured || _state.value.isAborting) return
        val requestGeneration = generation
        _state.value = _state.value.copy(isAborting = true, error = null)
        activeScope.launch {
            client.abortSession(config, sessionKey).fold(
                onSuccess = {
                    if (requestGeneration != generation) return@fold
                    runningSince = 0L
                    _state.value = _state.value.copy(
                        isAborting = false,
                        running = false,
                        liveActive = false,
                        liveFinishing = false,
                        liveCompacting = false,
                        statusBanner = "已请求中止当前任务",
                    )
                    if (!appForeground) {
                        cancelSse()
                        if (canBackgroundSleep()) {
                            stopPollingJobs()
                        } else {
                            ensureJobs()
                        }
                    } else {
                        loadSessions()
                    }
                },
                onFailure = { failure ->
                    if (requestGeneration != generation) return@fold
                    val message = when (failure) {
                        is OpenClawClient.Failure.Http -> when (failure.code) {
                            404 -> "当前渠道插件不支持中止任务，请升级到 0.8.0+"
                            else -> "中止任务失败（HTTP ${failure.code}）"
                        }
                        else -> failure.message ?: "中止任务失败"
                    }
                    _state.value = _state.value.copy(isAborting = false, error = message)
                },
            )
        }
    }

    /** 一键压缩当前会话上下文。 */
    fun compactSession(instructions: String? = null) {
        val activeScope = scope ?: return
        val sessionKey = _state.value.currentSessionKey ?: return
        val config = config()
        if (!config.isConfigured || _state.value.isCompacting) return
        val requestGeneration = generation
        _state.value = _state.value.copy(isCompacting = true, error = null, statusBanner = null)
        activeScope.launch {
            client.compactSession(config, sessionKey, instructions).fold(
                onSuccess = { response ->
                    if (requestGeneration != generation) return@fold
                    val updatedSessions = _state.value.sessions.map { item ->
                        if (item.sessionKey == sessionKey) {
                            item.copy(
                                totalTokens = response.totalTokens ?: item.totalTokens,
                                contextTokens = response.contextTokens ?: item.contextTokens,
                                compactionCount = response.compactionCount ?: item.compactionCount,
                            )
                        } else item
                    }
                    _state.value = _state.value.copy(
                        sessions = updatedSessions,
                        historyTotalTokens = response.totalTokens ?: _state.value.historyTotalTokens,
                        historyContextTokens = response.contextTokens ?: _state.value.historyContextTokens,
                        historyCompactionCount = response.compactionCount ?: _state.value.historyCompactionCount,
                        isCompacting = false,
                        statusBanner = response.summary.takeIf { it.isNotBlank() }?.lines()?.firstOrNull()?.take(80)
                            ?: "上下文压缩完成",
                    )
                    loadSessions()
                },
                onFailure = { failure ->
                    if (requestGeneration != generation) return@fold
                    val message = when (failure) {
                        is OpenClawClient.Failure.Http -> when (failure.code) {
                            404 -> "当前渠道插件不支持压缩上下文，请升级到 0.8.0+"
                            else -> "压缩上下文失败（HTTP ${failure.code}）"
                        }
                        else -> failure.message ?: "压缩上下文失败"
                    }
                    _state.value = _state.value.copy(isCompacting = false, error = message)
                },
            )
        }
    }

    /** 重置当前会话上下文（/new）。 */
    fun resetSession() {
        val activeScope = scope ?: return
        val sessionKey = _state.value.currentSessionKey ?: return
        val config = config()
        if (!config.isConfigured || _state.value.isResetting) return
        val requestGeneration = generation
        _state.value = _state.value.copy(isResetting = true, error = null, statusBanner = null)
        activeScope.launch {
            client.resetSession(config, sessionKey).fold(
                onSuccess = {
                    if (requestGeneration != generation) return@fold
                    historyCursor = null
                    cachedSnapshotSession = null
                    historySyncedSession = sessionKey
                    streamRev = 0L
                    runCatching { settings.clearCachedMessages(sessionKey) }
                    _state.value = _state.value.copy(
                        messages = emptyList(),
                        hasMoreHistory = false,
                        liveActive = false,
                        liveFinishing = false,
                        liveCompacting = false,
                        liveRunId = null,
                        liveText = "",
                        liveReasoning = "",
                        liveTools = emptyList(),
                        historyTotalTokens = null,
                        historyCompactionCount = null,
                        isResetting = false,
                        statusBanner = "当前会话已重置",
                    )
                    loadSessions()
                },
                onFailure = { failure ->
                    if (requestGeneration != generation) return@fold
                    val message = when (failure) {
                        is OpenClawClient.Failure.Http -> when (failure.code) {
                            404 -> "当前渠道插件不支持重置会话，请升级到 0.8.0+"
                            else -> "重置会话失败（HTTP ${failure.code}）"
                        }
                        else -> failure.message ?: "重置会话失败"
                    }
                    _state.value = _state.value.copy(isResetting = false, error = message)
                },
            )
        }
    }

    fun dismissStatusBanner() {
        _state.value = _state.value.copy(statusBanner = null)
    }

    /** 拉取当前 agent 可切换的模型列表（兼容旧版插件 404 时静默退回空列表）。 */
    fun loadModels(force: Boolean = false) {
        val activeScope = scope ?: return
        val agentId = _state.value.currentAgentId.takeIf { it.isNotBlank() } ?: return
        val config = config()
        if (!config.isConfigured) return
        if (!force && (_state.value.isLoadingModels || _state.value.models.isNotEmpty())) return
        val requestGeneration = generation
        _state.value = _state.value.copy(isLoadingModels = true)
        activeScope.launch {
            client.models(config, agentId).fold(
                onSuccess = { response ->
                    if (requestGeneration != generation || _state.value.currentAgentId != agentId) return@fold
                    _state.value = _state.value.copy(
                        models = response.models,
                        isLoadingModels = false,
                    )
                },
                onFailure = {
                    if (requestGeneration != generation || _state.value.currentAgentId != agentId) return@fold
                    _state.value = _state.value.copy(isLoadingModels = false)
                },
            )
        }
    }

    /** 切换当前会话的模型（或恢复 agent 默认模型）。 */
    fun selectModel(
        model: String,
        modelProvider: String? = null,
        isDefault: Boolean = false,
    ) {
        val activeScope = scope ?: return
        val config = config()
        if (!config.isConfigured) {
            _state.value = _state.value.copy(error = "请先在设置里填写 Gateway 地址与 Token")
            return
        }
        val agentId = _state.value.currentAgentId.takeIf { it.isNotBlank() } ?: return
        if (_state.value.currentSessionKey == null) {
            newSession(agentId)
        }
        val sessionKey = _state.value.currentSessionKey ?: return
        val requestGeneration = generation
        _state.value = _state.value.copy(isSwitchingModel = true, error = null)
        activeScope.launch {
            client.setSessionModel(
                config = config,
                sessionKey = sessionKey,
                model = model,
                modelProvider = modelProvider,
                isDefault = isDefault,
            ).fold(
                onSuccess = { response ->
                    if (requestGeneration != generation) return@fold
                    val nextModel = response.model?.takeIf { it.isNotBlank() } ?: model.takeIf { it.isNotBlank() }
                    val nextProvider = response.modelProvider?.takeIf { it.isNotBlank() } ?: modelProvider
                    val nextContextTokens = response.contextTokens
                    val updatedSessions = _state.value.sessions.map { item ->
                        if (item.sessionKey == sessionKey) {
                            item.copy(
                                model = nextModel ?: item.model,
                                modelProvider = nextProvider ?: item.modelProvider,
                                contextTokens = nextContextTokens ?: item.contextTokens,
                            )
                        } else {
                            item
                        }
                    }
                    _state.value = _state.value.copy(
                        sessions = updatedSessions,
                        historyModel = if (_state.value.currentSessionKey == sessionKey) nextModel ?: _state.value.historyModel else _state.value.historyModel,
                        historyModelProvider = if (_state.value.currentSessionKey == sessionKey) nextProvider ?: _state.value.historyModelProvider else _state.value.historyModelProvider,
                        historyContextTokens = if (_state.value.currentSessionKey == sessionKey) nextContextTokens ?: _state.value.historyContextTokens else _state.value.historyContextTokens,
                        isSwitchingModel = false,
                        error = null,
                    )
                    loadSessions()
                },
                onFailure = { failure ->
                    if (requestGeneration != generation) return@fold
                    val message = when (failure) {
                        is OpenClawClient.Failure.Http -> when (failure.code) {
                            404 -> "当前渠道插件不支持切换模型，请升级到 0.7.14+"
                            409 -> "当前会话已锁定模型，无法切换"
                            403 -> "该模型不在当前助手的允许列表中"
                            else -> "切换模型失败（HTTP ${failure.code}）"
                        }
                        else -> failure.message ?: "切换模型失败"
                    }
                    _state.value = _state.value.copy(
                        isSwitchingModel = false,
                        error = message,
                    )
                },
            )
        }
    }

    fun send(text: String) {
        val body = text.trim()
        if (body.isEmpty()) return
        val sessionKey = _state.value.currentSessionKey ?: return
        val config = config()
        if (!config.isConfigured) {
            _state.value = _state.value.copy(error = "请先在设置里填写 Gateway 地址与 Token")
            return
        }
        if (scope == null || _state.value.sending) return
        primed = true
        val localId = "local-" + UUID.randomUUID()
        appendMessages(
            listOf(
                OpenClawMessage(
                    id = localId,
                    conversationId = sessionKey,
                    role = OpenClawMessage.Role.USER,
                    text = body,
                    timestamp = System.currentTimeMillis(),
                    pending = true,
                ),
            ),
        )
        sendOptimistic(sessionKey, localId, body, config)
    }

    private fun sendOptimistic(sessionKey: String, localId: String, body: String, config: OpenClawConfig) {
        val activeScope = scope ?: return
        val requestGeneration = generation
        runningSince = System.currentTimeMillis()
        _state.value = _state.value.copy(sending = true, running = true, error = null)
        activeScope.launch {
            client.postInbound(config.copy(conversationId = sessionKey), body, localId).fold(
                onSuccess = {
                    if (requestGeneration != generation || _state.value.currentSessionKey != sessionKey) return@fold
                    updateOptimistic(localId, failed = false)
                    _state.value = _state.value.copy(sending = false)
                },
                onFailure = { failure ->
                    if (requestGeneration != generation || _state.value.currentSessionKey != sessionKey) return@fold
                    updateOptimistic(localId, failed = true)
                    runningSince = 0L
                    _state.value = _state.value.copy(
                        sending = false,
                        running = false,
                        error = failure.message ?: "发送失败",
                    )
                },
            )
        }
    }

    /** 上传单个附件给当前会话。 */
    fun uploadFile(name: String, mime: String, bytes: ByteArray, caption: String = ""): Boolean =
        uploadFiles(listOf(OpenClawUploadItem(name = name, mime = mime, bytes = bytes)), caption = caption)

    /** 批量上传多个附件给当前会话：合并为单条带多附件的用户消息展示，顺序上传并支持失败条目重试。 */
    fun uploadFiles(items: List<OpenClawUploadItem>, caption: String = ""): Boolean {
        if (items.isEmpty()) return false
        val sessionKey = _state.value.currentSessionKey ?: return false
        val config = config()
        if (!config.isConfigured) {
            _state.value = _state.value.copy(error = "请先在设置里填写 Gateway 地址与 Token")
            return false
        }
        val activeScope = scope ?: return false
        if (_state.value.sending) return false
        primed = true
        val now = System.currentTimeMillis()
        val localId = "local-up-" + UUID.randomUUID()
        val message = OpenClawMessage(
            id = localId,
            conversationId = sessionKey,
            role = OpenClawMessage.Role.USER,
            text = caption,
            timestamp = now,
            mediaName = items.first().name,
            attachments = items.map { item ->
                OpenClawAttachment(
                    name = item.name,
                    mime = item.mime.ifBlank { OpenClawMedia.mimeOf(item.name) },
                    localPath = item.localPath,
                )
            },
            pending = true,
        )
        appendMessages(listOf(message))
        uploadBatchOptimistic(
            sessionKey = sessionKey,
            localId = localId,
            items = items,
            caption = caption,
            includeCaptionOnFirst = true,
            config = config,
        )
        return true
    }

    private fun uploadBatchOptimistic(
        sessionKey: String,
        localId: String,
        items: List<OpenClawUploadItem>,
        caption: String,
        includeCaptionOnFirst: Boolean,
        config: OpenClawConfig,
    ) {
        val activeScope = scope ?: return
        val requestGeneration = generation
        runningSince = System.currentTimeMillis()
        _state.value = _state.value.copy(sending = true, running = true, error = null)
        activeScope.launch {
            var anySuccess = false
            var captionDelivered = !includeCaptionOnFirst
            var lastError: String? = null
            val remainingFailed = mutableListOf<OpenClawUploadItem>()
            items.forEachIndexed { index, item ->
                val itemCaption = if (!captionDelivered && index == 0) caption else ""
                client.uploadMedia(
                    config.copy(conversationId = sessionKey),
                    item.name,
                    item.mime,
                    itemCaption,
                    item.bytes,
                ).fold(
                    onSuccess = {
                        anySuccess = true
                        if (itemCaption.isNotEmpty()) captionDelivered = true
                    },
                    onFailure = { failure ->
                        lastError = failure.message ?: "上传失败"
                        remainingFailed.add(item)
                    },
                )
            }
            if (requestGeneration != generation || _state.value.currentSessionKey != sessionKey) return@launch
            if (remainingFailed.isEmpty()) {
                failedUploads.remove(localId)
                updateOptimistic(localId, failed = false)
            } else {
                failedUploads[localId] = UploadRetry(
                    items = remainingFailed,
                    caption = caption,
                    includeCaptionOnFirst = !captionDelivered,
                )
                updateOptimistic(localId, failed = true)
            }
            if (!anySuccess) runningSince = 0L
            _state.value = _state.value.copy(
                sending = false,
                running = anySuccess,
                error = lastError,
            )
        }
    }

    fun retryMessage(localId: String) {
        if (_state.value.sending) return
        val message = _state.value.messages.firstOrNull {
            it.id == localId && it.failed && it.conversationId == _state.value.currentSessionKey
        } ?: return
        val config = config()
        if (!config.isConfigured) return
        updateOptimistic(localId, failed = false, pending = true)
        val upload = failedUploads[localId]
        if (upload != null) {
            uploadBatchOptimistic(
                sessionKey = message.conversationId,
                localId = localId,
                items = upload.items,
                caption = upload.caption,
                includeCaptionOnFirst = upload.includeCaptionOnFirst,
                config = config,
            )
        } else {
            sendOptimistic(message.conversationId, localId, message.text, config)
        }
    }

    private fun updateOptimistic(localId: String, failed: Boolean, pending: Boolean = false) {
        val updated = _state.value.messages.map {
            if (it.id == localId) it.copy(failed = failed, pending = pending) else it
        }
        _state.value = _state.value.copy(messages = updated)
        if (!failed && !pending) {
            _state.value.currentSessionKey?.let { persistMessageCache(it, updated) }
        }
    }

    fun clearError() {
        _state.value = _state.value.copy(error = null)
    }

    // ── 内部 ────────────────────────────────────────────────────────────────

    private fun agentOf(sessionKey: String): String =
        Regex("^agent:([^:]+):").find(sessionKey)?.groupValues?.getOrNull(1).orEmpty()

    private fun syncConnection() {
        val current = settings.load()
        if (connection.normalizedBaseUrl() == current.normalizedBaseUrl() &&
            connection.token == current.token
        ) return
        connection = current
        generation++
        sessionsRequest++
        messagePollJob?.cancel()
        messagePollJob = null
        streamPollJob?.cancel()
        streamPollJob = null
        cancelSse()
        sseSupported = true
        streamSupported = true
        streamRev = 0L
        lastSeq = settings.lastSeq()
        lastSeenAt.clear()
        lastSeenAt.putAll(settings.loadLastSeenAt())
        primed = false
        pollFailures = 0
        runningSince = 0L
        historyCursor = null
        cachedSnapshotSession = null
        historySyncedSession = null
        locallyCreated.clear()
        failedUploads.clear()
        pendingOpenSession = null
        visibleSignature = null
        _state.value = UiState(showArchived = settings.showArchivedSessions())
    }

    private fun cancelSse() {
        sseConnected = false
        sseSessionKey = null
        runCatching { sseSubscription?.cancel() }
        sseSubscription = null
        sseJob?.cancel()
        sseJob = null
    }

    private fun restartSseIfSessionChanged(sessionKey: String?) {
        if (!pollingEnabled || !appForeground || !sseSupported) return
        if (scope == null || !config().isConfigured || _state.value.agents.isEmpty()) return
        if (sseJob?.isActive != true || sseSessionKey != sessionKey) {
            cancelSse()
            ensureJobs()
        }
    }

    private fun ensureJobs() {
        if (!pollingEnabled) return
        val activeRun = _state.value.isRunActive || _state.value.sending
        if (!appForeground && canBackgroundSleep()) return
        val activeScope = scope ?: return
        if (sessionPollJob?.isActive != true && appForeground) {
            sessionPollJob = activeScope.launch {
                while (activeScope.isActive) {
                    val interval = when {
                        !appForeground -> SESSION_POLL_BG_MS
                        sseConnected -> SESSION_POLL_SSE_MS
                        else -> SESSION_POLL_MS
                    }
                    delay(interval)
                    loadSessions()
                }
            }
        }
        if ((appForeground || activeRun) && sseSupported) {
            if (sseJob?.isActive != true) {
                sseJob = activeScope.launch { runSseLoop() }
            }
            return
        }
        if (messagePollJob?.isActive != true) {
            messagePollJob = activeScope.launch { pollMessages() }
        }
        if (appForeground && streamPollJob?.isActive != true && streamSupported) {
            streamPollJob = activeScope.launch { pollLiveStream() }
        }
    }

    /** 单连接 SSE 事件循环（插件 0.8.1+）：承载消息推送、流式输出与会话变更通知。 */
    private suspend fun runSseLoop() {
        val activeScope = scope ?: return
        var backoffMs = 800L
        while (activeScope.isActive && (appForeground || _state.value.isRunActive || _state.value.sending) && sseSupported) {
            syncConnection()
            val config = config()
            val requestGeneration = generation
            if (!config.isConfigured) {
                delay(2_000)
                continue
            }
            val sessionKey = _state.value.currentSessionKey
            sseSessionKey = sessionKey
            val closedSignal = kotlinx.coroutines.CompletableDeferred<Pair<Int?, Throwable?>>()
            val sub = client.openEvents(
                config = config,
                since = lastSeq,
                sessionKey = sessionKey,
                onEvent = { event ->
                    activeScope.launch {
                        if (requestGeneration != generation) return@launch
                        when (event) {
                            OpenClawSseEvent.Connected -> {
                                sseConnected = true
                                backoffMs = 800L
                                pollFailures = 0
                                messagePollJob?.cancel()
                                messagePollJob = null
                                streamPollJob?.cancel()
                                streamPollJob = null
                                if (_state.value.error?.startsWith("OpenClaw 连接中断") == true) {
                                    _state.value = _state.value.copy(error = null)
                                }
                                _state.value = _state.value.copy(lastPollAt = System.currentTimeMillis())
                                // 首连对齐完成后即可开启实时推送（积压消息在 Connected 后紧随到达）
                                primed = true
                            }
                            is OpenClawSseEvent.Record -> {
                                handleRecords(listOf(event.record), config)
                            }
                            is OpenClawSseEvent.Stream -> {
                                val snap = event.snapshot
                                if (_state.value.currentSessionKey == snap.sessionKey || snap.sessionKey.isBlank()) {
                                    val wasActive = _state.value.liveActive
                                    streamRev = maxOf(streamRev, snap.rev)
                                    if (snap.active) {
                                        liveFinalizeFallbackJob?.cancel()
                                        liveFinalizeFallbackJob = null
                                        _state.value = _state.value.copy(
                                            liveActive = true,
                                            liveFinishing = false,
                                            liveCompacting = snap.compacting,
                                            liveRunId = snap.runId,
                                            liveText = snap.text,
                                            liveReasoning = snap.reasoning,
                                            liveTools = snap.tools.map { OpenClawToolStep(it.name, it.summary, it.at) },
                                            running = true,
                                        )
                                    } else if (wasActive) {
                                        val nextReasoning = snap.reasoning.ifBlank { _state.value.liveReasoning }
                                        val nextTools = if (snap.tools.isNotEmpty()) {
                                            snap.tools.map { OpenClawToolStep(it.name, it.summary, it.at) }
                                        } else {
                                            _state.value.liveTools
                                        }
                                        val keepForHandoff = _state.value.liveText.isNotBlank() ||
                                            nextReasoning.isNotBlank() ||
                                            nextTools.isNotEmpty()
                                        _state.value = _state.value.copy(
                                            liveActive = false,
                                            liveFinishing = keepForHandoff,
                                            liveCompacting = false,
                                            liveReasoning = nextReasoning,
                                            liveTools = nextTools,
                                        )
                                        if (keepForHandoff) {
                                            scheduleLiveFinalizeFallback(generation, _state.value.currentSessionKey)
                                        }
                                    }
                                }
                            }
                            is OpenClawSseEvent.SessionsChanged -> {
                                loadSessions()
                            }
                        }
                    }
                },
                onClosed = { httpCode, failure ->
                    closedSignal.complete(httpCode to failure)
                },
            )
            if (sub == null) {
                // 测试假实现或客户端未实现 SSE：平滑退回长轮询
                sseSupported = false
                sseConnected = false
                ensureJobs()
                return
            }
            sseSubscription = sub
            try {
                val (httpCode, failure) = closedSignal.await()
                sseConnected = false
                sseSubscription = null
                if (httpCode == 404 || httpCode == 405) {
                    // 旧版插件不支持 /events，静默降级回原有长轮询
                    sseSupported = false
                    ensureJobs()
                    return
                }
                if (failure != null) {
                    pollFailures += 1
                    if (pollFailures >= 3) {
                        _state.value = _state.value.copy(error = "OpenClaw 连接中断，正在重连…")
                    }
                }
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                runCatching { sub.cancel() }
                sseSubscription = null
                sseConnected = false
                throw cancel
            }
            delay(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(5_000L)
        }
    }

    /** 实时流式长轮询：拉取当前会话的流式正文、思考流、工具进度与自动压缩状态。 */
    private suspend fun pollLiveStream() {
        val activeScope = scope ?: return
        var lastSessionKey: String? = null
        while (activeScope.isActive) {
            try {
                if (!appForeground || !streamSupported) {
                    delay(1_500)
                    continue
                }
                val config = config()
                val sessionKey = _state.value.currentSessionKey
                if (!config.isConfigured || sessionKey.isNullOrBlank()) {
                    delay(800)
                    continue
                }
                if (sessionKey != lastSessionKey) {
                    lastSessionKey = sessionKey
                    streamRev = 0L
                }
                val requestGeneration = generation
                val waitMs = if (_state.value.isRunActive || _state.value.sending) 10_000L else 12_000L
                client.stream(config, sessionKey, streamRev, waitMs).fold(
                    onSuccess = { snap ->
                        if (requestGeneration != generation || _state.value.currentSessionKey != sessionKey) return@fold
                        val wasActive = _state.value.liveActive
                        streamRev = maxOf(streamRev, snap.rev)
                        if (snap.active) {
                            liveFinalizeFallbackJob?.cancel()
                            liveFinalizeFallbackJob = null
                            _state.value = _state.value.copy(
                                liveActive = true,
                                liveFinishing = false,
                                liveCompacting = snap.compacting,
                                liveRunId = snap.runId,
                                liveText = snap.text,
                                liveReasoning = snap.reasoning,
                                liveTools = snap.tools.map { OpenClawToolStep(it.name, it.summary, it.at) },
                                running = true,
                            )
                        } else if (wasActive) {
                            val keepForHandoff = _state.value.liveText.isNotBlank() ||
                                _state.value.liveReasoning.isNotBlank() ||
                                _state.value.liveTools.isNotEmpty()
                            _state.value = _state.value.copy(
                                liveActive = false,
                                liveFinishing = keepForHandoff,
                                liveCompacting = false,
                            )
                            if (keepForHandoff) {
                                scheduleLiveFinalizeFallback(requestGeneration, sessionKey)
                            }
                            checkNow()
                            loadSessions()
                        } else {
                            // 服务端若立即返回 idle 且无变化，短暂退避避免空转
                            delay(400)
                        }
                    },
                    onFailure = { failure ->
                        if (failure is OpenClawClient.Failure.Http && failure.code == 404) {
                            // 旧版插件不支持 /stream，静默关闭流式轮询，继续依赖 /pull
                            streamSupported = false
                            return
                        }
                        delay(2_000)
                    },
                )
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (_: Throwable) {
                delay(2_000)
            }
        }
    }

    private fun loadSessions() {
        syncConnection()
        val activeScope = scope ?: return
        val agentId = _state.value.currentAgentId
        if (agentId.isBlank()) return
        val includeArchived = _state.value.showArchived
        val config = config()
        val requestGeneration = generation
        val request = ++sessionsRequest
        activeScope.launch {
            if (requestGeneration != generation || request != sessionsRequest) return@launch
            _state.value = _state.value.copy(isLoadingSessions = true)
            client.sessions(config, agentId, includeArchived).fold(
                onSuccess = { response ->
                    if (requestGeneration != generation || request != sessionsRequest ||
                        agentId != _state.value.currentAgentId || includeArchived != _state.value.showArchived
                    ) return@fold
                    val current = _state.value.currentSessionKey
                    var sessions = response.sessions
                    // 过滤开关关闭时，仍保留正在查看的归档会话，避免切换到「已删除」提示。
                    if (current != null && sessions.none { it.sessionKey == current }) {
                        val kept = _state.value.sessions.firstOrNull {
                            it.sessionKey == current && it.archived
                        }
                        if (kept != null) sessions = listOf(kept) + sessions
                    }
                    if (current != null) {
                        locallyCreated.removeAll { key -> sessions.any { it.sessionKey == key } }
                    }
                    val deleted = current != null &&
                        current !in locallyCreated &&
                        sessions.none { it.sessionKey == current }
                    val known = _state.value.sessions.associate { it.sessionKey to it.updatedAt }
                    val unread = _state.value.unreadSessions.toMutableSet()
                    var lastSeenChanged = false
                    for (session in sessions) {
                        val seen = lastSeenAt[session.sessionKey]
                        if (seen == null) {
                            // 第一次见到该会话：把当前 updatedAt 作为已读基线。
                            lastSeenAt[session.sessionKey] = session.updatedAt
                            lastSeenChanged = true
                            continue
                        }
                        val previous = known[session.sessionKey]
                        val isFresh = session.updatedAt > seen && (previous == null || session.updatedAt > previous)
                        if (isFresh && session.sessionKey != current) {
                            unread.add(session.sessionKey)
                        }
                    }
                    unread.removeAll { key ->
                        agentOf(key) == agentId && sessions.none { it.sessionKey == key }
                    }
                    // 只清理本次拉取的 agent；其他 agent 的已读基线仍需保留。
                    val keep = sessions.mapTo(mutableSetOf()) { it.sessionKey }
                    if (current != null) keep.add(current)
                    lastSeenChanged = lastSeenAt.keys.removeAll { key ->
                        agentOf(key) == agentId && key !in keep
                    } || lastSeenChanged
                    if (lastSeenChanged) persistLastSeen()
                    _state.value = _state.value.copy(
                        sessions = sessions,
                        isLoadingSessions = false,
                        currentSessionDeleted = deleted,
                        unreadSessions = unread,
                    )
                    val pending = pendingOpenSession
                    if (pending != null && sessions.any { it.sessionKey == pending }) {
                        pendingOpenSession = null
                        selectSession(pending)
                    } else if (pending == null && current == null && sessions.isNotEmpty()) {
                        // 单会话用户默认直接进入首条会话，避免停在空引导页。
                        selectSession(sessions.first().sessionKey)
                    }
                },
                onFailure = { failure ->
                    if (requestGeneration != generation || request != sessionsRequest ||
                        agentId != _state.value.currentAgentId || includeArchived != _state.value.showArchived
                    ) return@fold
                    _state.value = _state.value.copy(
                        isLoadingSessions = false,
                        error = if (_state.value.sessions.isEmpty()) {
                            failure.message ?: "获取会话列表失败"
                        } else {
                            _state.value.error
                        },
                    )
                },
            )
        }
    }

    private suspend fun pollMessages() {
        val activeScope = scope ?: return
        while (activeScope.isActive) {
            try {
            syncConnection()
            val config = config()
            val requestGeneration = generation
            if (!config.isConfigured) {
                delay(2_000)
                continue
            }
            client.pull(config, lastSeq, if (appForeground) MESSAGE_POLL_MS else MESSAGE_POLL_BG_MS).fold(
                onSuccess = { response ->
                    if (requestGeneration != generation) return@fold
                    val records = response.records
                    if (!primed) {
                        primed = true
                        if (records.isNotEmpty()) {
                            // 冷启动积压：静默导入（当前会话补消息、其它会话记未读），不弹通知
                            silentImport(records)
                            lastSeq = maxOf(lastSeq, records.maxOf { it.seq })
                            runCatching { client.ack(config, lastSeq) }
                            settings.saveLastSeq(lastSeq)
                        }
                    } else {
                        handleRecords(records, config)
                        // 服务端若立即返回空（长轮询失效），避免忙循环
                        if (records.isEmpty()) delay(500)
                    }
                    pollFailures = 0
                    if (_state.value.error?.startsWith("OpenClaw 连接中断") == true) {
                        _state.value = _state.value.copy(error = null)
                    }
                    _state.value = _state.value.copy(lastPollAt = System.currentTimeMillis())
                    if (runningSince > 0 && System.currentTimeMillis() - runningSince > 120_000) {
                        runningSince = 0L
                        _state.value = _state.value.copy(running = false)
                    }
                },
                onFailure = {
                    if (requestGeneration != generation) return@fold
                    pollFailures += 1
                    if (pollFailures >= 3) {
                        _state.value = _state.value.copy(error = "OpenClaw 连接中断，正在重试…")
                    }
                    delay(2_000)
                },
            )
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Throwable) {
                delay(2_000)
            }
        }
    }

    /** 冷启动积压：补消息与未读，但不打扰用户（不发通知）。 */
    private fun silentImport(records: List<io.github.icexxl.etax.channel.openclaw.OutboundRecord>) {
        if (records.isEmpty()) return
        val sessionKey = _state.value.currentSessionKey
        val forCurrent = records.filter { sessionKey != null && it.conversationId == sessionKey }
        if (forCurrent.isNotEmpty()) {
            appendMessages(forCurrent.mapNotNull { it.toMessage() })
        }
        val unread = _state.value.unreadSessions.toMutableSet()
        records
            .filter { it.conversationId != sessionKey }
            .forEach { unread.add(it.conversationId) }
        _state.value = _state.value.copy(
            unreadSessions = unread,
            lastRecordAt = System.currentTimeMillis(),
        )
    }

    /** 处理一批新记录：更新游标、追加当前会话、其余发通知。 */
    private suspend fun handleRecords(
        records: List<io.github.icexxl.etax.channel.openclaw.OutboundRecord>,
        config: OpenClawConfig,
    ) {
        if (records.isEmpty()) return
        lastSeq = maxOf(lastSeq, records.maxOf { it.seq })
        runCatching { client.ack(config, lastSeq) }
        settings.saveLastSeq(lastSeq)
        _state.value = _state.value.copy(lastRecordAt = System.currentTimeMillis())
        val sessionKey = _state.value.currentSessionKey
        val forCurrent = records.filter { sessionKey != null && it.conversationId == sessionKey }
        if (forCurrent.isNotEmpty()) {
            val carryReasoning = _state.value.liveReasoning.takeIf { it.isNotBlank() }
            val carryTools = _state.value.liveTools
            val mapped = forCurrent.mapNotNull { it.toMessage() }
            val lastAssistantIdx = mapped.indexOfLast { it.role == OpenClawMessage.Role.ASSISTANT }
            val enriched = if (lastAssistantIdx >= 0 && (carryReasoning != null || carryTools.isNotEmpty())) {
                mapped.mapIndexed { idx, msg ->
                    if (idx == lastAssistantIdx) {
                        msg.copy(
                            reasoning = msg.reasoning ?: carryReasoning,
                            tools = msg.tools.ifEmpty { carryTools },
                        )
                    } else msg
                }
            } else mapped
            liveFinalizeFallbackJob?.cancel()
            liveFinalizeFallbackJob = null
            runningSince = 0L
            // 原子化将终态消息写入列表并同步收起流式气泡，避免分两帧写入导致列表条目错位或跳底。
            synchronized(lock) {
                val merged = mergeMessages(_state.value.messages, enriched)
                _state.value = _state.value.copy(
                    messages = merged,
                    running = false,
                    liveActive = false,
                    liveFinishing = false,
                    liveCompacting = false,
                    liveRunId = null,
                    liveText = "",
                    liveReasoning = "",
                    liveTools = emptyList(),
                )
                _state.value.currentSessionKey?.let { persistMessageCache(it, merged) }
            }
            val userViewingCurrentSession = appForeground && chatScreenVisible
            if (userViewingCurrentSession) {
                // 当前会话的消息立即可见，同步推进已读时间，避免重启后被误判为未读。
                markSeen(sessionKey ?: forCurrent.first().conversationId)
            }
            if (appForeground) {
                loadSessions()
            }
            if (!userViewingCurrentSession) {
                forCurrent.forEach { record ->
                    handleBackgroundRecord(
                        sessionKey = record.conversationId,
                        text = record.text,
                        mediaName = record.mediaName,
                        markUnread = !appForeground || !chatScreenVisible,
                    )
                }
                // 进行中的后台回复送达并弹出提醒后，收起后台 SSE；若 FCM 已就绪则自动回到休眠省电，否则回落低频 /pull。
                if (!appForeground) {
                    cancelSse()
                    if (canBackgroundSleep()) {
                        stopPollingJobs()
                    } else {
                        ensureJobs()
                    }
                }
            }
        }
        records
            .filter { it.conversationId != sessionKey }
            .forEach { record ->
                runCatching { handleBackgroundRecord(record.conversationId, record.text, record.mediaName) }
                    .onFailure { warnLog("OpenClaw background notify failed: ${it.message}") }
            }
    }

    /** 非当前会话的新消息：记未读并发通知。 */
    private fun handleBackgroundRecord(
        sessionKey: String,
        text: String,
        mediaName: String? = null,
        markUnread: Boolean = true,
    ) {
        // 纯附件消息没有正文，用文件名兜底，避免通知/未读被丢弃
        val body = text.ifBlank { mediaName?.takeIf { it.isNotBlank() }?.let { "发来文件：$it" } ?: "" }
        if (body.isBlank()) return
        if (markUnread) {
            _state.value = _state.value.copy(
                unreadSessions = _state.value.unreadSessions + sessionKey,
            )
        }
        // 标题只用 agent 名字，不暴露会话 key/label
        val agentId = Regex("^agent:([^:]+):").find(sessionKey)?.groupValues?.getOrNull(1)
        val agentName = _state.value.agents.firstOrNull { it.id == agentId }?.name
            ?: agentId
            ?: "OpenClaw"
        val customAlert = onMessageAlert
        runCatching {
            if (customAlert != null) {
                customAlert(sessionKey, agentName, body)
            } else {
                notifier?.notify(sessionKey, agentName, body)
            }
        }
            .onFailure { warnLog("OpenClaw notify error: ${it.javaClass.simpleName}: ${it.message}") }
    }

    /** 标记会话已读并立即落盘，重启后未读状态仍能正确恢复。 */
    private fun markSeen(sessionKey: String) {
        // 用 max(本机时间, 服务端 updatedAt)，避免两端时钟偏差让已读会话在重启后又变未读。
        val serverUpdatedAt = _state.value.sessions
            .firstOrNull { it.sessionKey == sessionKey }
            ?.updatedAt
            ?: 0L
        lastSeenAt[sessionKey] = maxOf(System.currentTimeMillis(), serverUpdatedAt)
        persistLastSeen()
    }

    private fun persistLastSeen() {
        runCatching { settings.saveLastSeenAt(lastSeenAt) }
    }

    private fun persistMessageCache(sessionKey: String, messages: List<OpenClawMessage>) {
        runCatching { settings.saveCachedMessages(sessionKey, messages) }
    }

    private fun scheduleLiveFinalizeFallback(expectedGeneration: Long, expectedSessionKey: String?) {
        liveFinalizeFallbackJob?.cancel()
        val activeScope = scope ?: return
        liveFinalizeFallbackJob = activeScope.launch {
            delay(LIVE_FINALIZE_GRACE_MS)
            if (expectedGeneration != generation || _state.value.currentSessionKey != expectedSessionKey) return@launch
            if (_state.value.liveFinishing && !_state.value.liveActive) {
                _state.value = _state.value.copy(
                    liveFinishing = false,
                    liveCompacting = false,
                    liveRunId = null,
                    liveText = "",
                    liveReasoning = "",
                    liveTools = emptyList(),
                )
            }
        }
    }

    private fun appendMessages(incoming: List<OpenClawMessage>) {
        if (incoming.isEmpty()) return
        synchronized(lock) {
            val merged = mergeMessages(_state.value.messages, incoming)
            _state.value = _state.value.copy(messages = merged)
            _state.value.currentSessionKey?.let { persistMessageCache(it, merged) }
        }
    }

    /**
     * 服务端 /history 返回的用户消息不含本地附件路径；重载历史时把本地缓存中同轮次用户消息的
     * attachments 贴回对应的历史消息，并折叠同一批次多附件上传在服务端产生的多余占位用户条目。
     */
    private fun preserveLocalUserAttachments(
        previous: List<OpenClawMessage>,
        loaded: List<OpenClawMessage>,
    ): List<OpenClawMessage> {
        val localWithAttachments = previous.filter {
            it.role == OpenClawMessage.Role.USER && it.resolvedAttachments().isNotEmpty()
        }
        if (localWithAttachments.isEmpty() || loaded.isEmpty()) return loaded
        val usedLocalIndices = BooleanArray(localWithAttachments.size)
        val result = ArrayList<OpenClawMessage>(loaded.size)
        var skipSyntheticStubs = 0
        var lastMergedTimestamp = 0L
        for (msg in loaded) {
            if (msg.role != OpenClawMessage.Role.USER) {
                result.add(msg)
                continue
            }
            val loadedTrimmed = msg.text.trim()
            if (skipSyntheticStubs > 0 &&
                loadedTrimmed == SYNTHETIC_FILE_CAPTION &&
                (lastMergedTimestamp <= 0L || kotlin.math.abs(msg.timestamp - lastMergedTimestamp) <= ATTACHMENT_MATCH_WINDOW_MS)
            ) {
                skipSyntheticStubs -= 1
                continue
            }
            if (msg.resolvedAttachments().isNotEmpty()) {
                result.add(msg)
                continue
            }
            val matchIndex = localWithAttachments.indices.firstOrNull { idx ->
                if (usedLocalIndices[idx]) return@firstOrNull false
                val local = localWithAttachments[idx]
                val localTrimmed = local.text.trim()
                val textMatches = localTrimmed == loadedTrimmed ||
                    (localTrimmed.isEmpty() && loadedTrimmed == SYNTHETIC_FILE_CAPTION)
                val timeMatches = msg.timestamp <= 0L || local.timestamp <= 0L ||
                    kotlin.math.abs(msg.timestamp - local.timestamp) <= ATTACHMENT_MATCH_WINDOW_MS
                textMatches && timeMatches
            }
            if (matchIndex != null) {
                usedLocalIndices[matchIndex] = true
                val local = localWithAttachments[matchIndex]
                val resolved = local.resolvedAttachments()
                val displayText = if (local.text.isBlank() && loadedTrimmed == SYNTHETIC_FILE_CAPTION) {
                    ""
                } else {
                    msg.text
                }
                result.add(
                    msg.copy(
                        text = displayText,
                        mediaName = local.mediaName ?: resolved.firstOrNull()?.name,
                        attachments = resolved,
                    ),
                )
                if (resolved.size > 1) {
                    skipSyntheticStubs = resolved.size - 1
                    lastMergedTimestamp = msg.timestamp
                }
            } else {
                result.add(msg)
            }
        }
        return result
    }

    private fun mergeMessages(
        existing: List<OpenClawMessage>,
        incoming: List<OpenClawMessage>,
    ): List<OpenClawMessage> {
        val known = existing.asSequence().map { it.id }.toHashSet()
        val fresh = incoming.filter { known.add(it.id) }
        if (fresh.isEmpty()) return existing
        return (existing + fresh).sortedBy { it.timestamp }
    }

    companion object {
        /** 当前正在前台查看的 OpenClaw 会话 key，供 FCM 服务避免对当前正看会话弹重复通知。 */
        @Volatile
        var activeForegroundSessionKey: String? = null
            internal set

        private const val SYNTHETIC_FILE_CAPTION = "（用户发送了一个文件）"
        private const val ATTACHMENT_MATCH_WINDOW_MS = 120_000L
        private const val LIVE_FINALIZE_GRACE_MS = 4_000L
        private const val SESSION_POLL_MS = 3_000L
        private const val SESSION_POLL_SSE_MS = 30_000L
        private const val MESSAGE_POLL_MS = 10_000L
        private const val SESSION_POLL_BG_MS = 15_000L
        private const val MESSAGE_POLL_BG_MS = 30_000L
        private const val HISTORY_LIMIT = 50
    }
}
