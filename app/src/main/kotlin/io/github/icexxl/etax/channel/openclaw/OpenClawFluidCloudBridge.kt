package io.github.icexxl.etax.channel.openclaw

import android.content.Context
import io.github.mangi.eta.agent.overlay.AgentOverlayStatus
import io.github.mangi.eta.agent.runtime.AgentExecutionService
import io.github.mangi.eta.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * 将 OpenClaw 长任务的实时阶段（思考 / 工具调用 / 流式正文 / 已回复）同步到系统流体云（Live Update）。
 *
 * - 只在活跃运行期间持有 [AgentExecutionService.OPENCLAW_LEASE_ID]，任务结束后自动切至完成态宽限窗口并释放租约；
 * - 通知停止按钮直接回调 `store.abortRun()`；
 * - 严格让位于本地 AgentRuntimeService 运行态，不抢占本地任务胶囊；
 * - 后台完成时不额外发普通完成通知（由 [OpenClawNotifier] 提供支持快捷回复的高优通知）。
 */
internal class OpenClawFluidCloudBridge(
    context: Context,
    private val scope: CoroutineScope,
    private val store: OpenClawHomeStore,
) {
    private val appContext = context.applicationContext
    private var watchJob: Job? = null
    private var leaseHeld = false
    private var runStartedAt = 0L
    private var activeSessionKey = ""
    private var activeAgentName = "OpenClaw"
    private var baselineAssistantId: String? = null
    private var wasAbortRequested = false

    fun start() {
        if (watchJob?.isActive == true) return
        watchJob = scope.launch {
            store.state.collectLatest { state ->
                handleState(state)
            }
        }
    }

    fun stop() {
        watchJob?.cancel()
        watchJob = null
        if (leaseHeld) {
            leaseHeld = false
            AgentExecutionService.updateOpenClawStatus(appContext, status = null)
            AgentExecutionService.release(AgentExecutionService.OPENCLAW_LEASE_ID)
        }
    }

    private fun handleState(state: OpenClawHomeStore.UiState) {
        val active = state.isRunActive || state.sending
        val sessionKey = state.currentSessionKey.orEmpty()
        val agentName = state.agents.firstOrNull { it.id == state.currentAgentId }?.name
            ?.takeIf { it.isNotBlank() }
            ?: state.currentAgentId.ifBlank { "OpenClaw" }

        if (active) {
            if (!leaseHeld) {
                leaseHeld = true
                runStartedAt = System.currentTimeMillis()
                activeSessionKey = sessionKey
                activeAgentName = agentName
                baselineAssistantId = state.messages
                    .lastOrNull { it.role == OpenClawMessage.Role.ASSISTANT }
                    ?.id
                wasAbortRequested = false
                AgentExecutionService.acquire(
                    context = appContext,
                    id = AgentExecutionService.OPENCLAW_LEASE_ID,
                    allowBoundFallback = false,
                    onStop = { store.abortRun() },
                )
            } else {
                if (sessionKey.isNotBlank()) activeSessionKey = sessionKey
                activeAgentName = agentName
            }
            if (state.isAborting || state.statusBanner == "已请求中止当前任务") {
                wasAbortRequested = true
            }

            val (status, detailText) = mapOverlayStatus(state)
            AgentExecutionService.updateOpenClawStatus(
                context = appContext,
                status = status,
                agentName = activeAgentName,
                sessionKey = activeSessionKey,
                startedAtEpochMs = runStartedAt,
                detailText = detailText,
            )
            return
        }

        if (!leaseHeld) return

        val aborted = wasAbortRequested || state.isAborting || state.statusBanner == "已请求中止当前任务"
        val latestAssistant = state.messages.lastOrNull {
            it.role == OpenClawMessage.Role.ASSISTANT &&
                (activeSessionKey.isBlank() || it.conversationId == activeSessionKey)
        }
        val hasNewReply = latestAssistant != null && latestAssistant.id != baselineAssistantId
        val sessionError = state.error?.takeIf { it.isNotBlank() }

        if (!aborted && (hasNewReply || sessionError != null)) {
            val success = hasNewReply
            val preview = if (hasNewReply) {
                latestAssistant.text.ifBlank {
                    latestAssistant.mediaName?.let { "发来文件：$it" } ?: "已回复"
                }
            } else {
                sessionError.orEmpty()
            }
            val title = if (success) "$activeAgentName 已回复" else "$activeAgentName 回复失败"
            val targetSession = activeSessionKey.ifBlank { sessionKey }
            val viewingTarget = MainActivity.isInForeground &&
                targetSession.isNotBlank() &&
                AgentExecutionService.activeOpenClawSessionKey == targetSession
            AgentExecutionService.publishCompletion(
                context = appContext,
                success = success,
                preview = preview,
                openClawSessionKey = targetSession,
                customTitle = title,
                isAppForeground = viewingTarget,
                persistUntilOpened = !viewingTarget,
            )
        } else {
            AgentExecutionService.updateOpenClawStatus(appContext, status = null)
        }

        leaseHeld = false
        runStartedAt = 0L
        baselineAssistantId = null
        wasAbortRequested = false
        AgentExecutionService.release(AgentExecutionService.OPENCLAW_LEASE_ID)
    }

    private fun mapOverlayStatus(state: OpenClawHomeStore.UiState): Pair<AgentOverlayStatus, String> = when {
        state.liveCompacting -> AgentOverlayStatus.Reasoning to "正在自动压缩上下文…"
        state.liveText.isNotBlank() -> AgentOverlayStatus.GeneratingAnswer to state.liveText.takeLast(200)
        state.liveTools.isNotEmpty() -> {
            val step = state.liveTools.last()
            val summary = step.summary.takeIf { it.isNotBlank() } ?: step.name
            AgentOverlayStatus.RunningTool(step.name) to summary
        }
        state.isAborting -> AgentOverlayStatus.Stopping to ""
        else -> AgentOverlayStatus.Reasoning to state.liveReasoning.takeLast(160)
    }
}
