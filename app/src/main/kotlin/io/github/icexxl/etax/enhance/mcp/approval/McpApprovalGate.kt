package io.github.icexxl.etax.enhance.mcp.approval

import io.github.icexxl.etax.enhance.safety.PaymentConfirmationContext
import io.github.mangi.eta.agent.mcp.McpRunTool
import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.config.Prefs
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject

internal class McpApprovalGate(
    private val runController: AgentRunController,
    private val emitEvent: (AgentEvent) -> Unit,
    private val isEnabled: () -> Boolean = { Prefs.isEnabled(Prefs.Keys.AGENT_MCP_APPROVAL_ENABLED) },
    private val isUnattended: () -> Boolean = { PaymentConfirmationContext.isUnattended },
    private val confirmTimeoutMs: Long = DEFAULT_CONFIRM_TIMEOUT_MS,
) {
    private val runApprovedTools = ConcurrentHashMap<String, Boolean>()

    fun checkBeforeCall(
        tool: McpRunTool,
        arguments: JSONObject,
    ): String? {
        val assessment = McpRiskEvaluator.assess(
            globalApprovalEnabled = isEnabled(),
            server = tool.server,
            tool = tool.definition,
        )
        if (!assessment.requiresApproval) return null

        val cacheKey = "${tool.server.id}\u0000${tool.definition.name}"
        if (assessment.allowSessionCache && runApprovedTools[cacheKey] == true) {
            return null
        }

        val details = McpApprovalArgSummarizer.summarize(
            serverName = tool.server.name,
            toolName = tool.definition.name,
            toolTitle = tool.definition.title,
            riskLevel = assessment.riskLevel,
            arguments = arguments,
        )
        val detailsJson = McpApprovalArgSummarizer.encodeDetailsBounded(details)
        val actionSummary = "${tool.server.name} · ${details.actionTitle}"

        if (isUnattended()) {
            return approvalUnavailableJson(
                serverName = tool.server.name,
                toolName = tool.definition.name,
                actionSummary = actionSummary,
                reason = assessment.reason,
            )
        }

        val requestId = UUID.randomUUID().toString()
        val pending = AgentRunController.PendingConfirmation(
            requestId = requestId,
            actionSummary = actionSummary,
            reason = assessment.reason,
            packageName = "",
            nodeText = tool.definition.name,
            category = CATEGORY_MCP,
            riskLevel = assessment.riskLevel,
            detailsJson = detailsJson,
        )
        emitEvent(
            AgentEvent.ConfirmationRequested(
                requestId = pending.requestId,
                actionSummary = pending.actionSummary,
                reason = pending.reason,
                packageName = pending.packageName,
                nodeText = pending.nodeText,
                category = pending.category,
                riskLevel = pending.riskLevel,
                detailsJson = pending.detailsJson,
            ),
        )

        val approved = try {
            runController.awaitConfirmation(pending, timeoutMs = confirmTimeoutMs)
        } catch (cancelled: AgentRunCancelledException) {
            emitEvent(AgentEvent.ConfirmationResolved(requestId = requestId, approved = false))
            throw cancelled
        }

        emitEvent(AgentEvent.ConfirmationResolved(requestId = requestId, approved = approved))
        if (approved) {
            if (assessment.allowSessionCache) {
                runApprovedTools[cacheKey] = true
            }
            return null
        }

        return userDeniedJson(
            serverName = tool.server.name,
            toolName = tool.definition.name,
            actionSummary = actionSummary,
            reason = assessment.reason,
        )
    }

    companion object {
        const val CATEGORY_MCP = "mcp"
        const val CODE_APPROVAL_UNAVAILABLE = "MCP_APPROVAL_UNAVAILABLE"
        const val CODE_USER_DENIED = "MCP_USER_DENIED"
        const val DEFAULT_CONFIRM_TIMEOUT_MS = 120_000L

        fun approvalUnavailableJson(
            serverName: String,
            toolName: String,
            actionSummary: String,
            reason: String,
        ): String = JSONObject()
            .put("ok", false)
            .put("code", CODE_APPROVAL_UNAVAILABLE)
            .put("server", serverName)
            .put("tool", toolName)
            .put("action_summary", actionSummary)
            .put("reason", reason)
            .put(
                "message",
                "当前运行在无人值守上下文（定时任务或子代理）中，MCP 动作「$actionSummary」（$reason）需要人工确认，已拒绝执行，请勿绕路重试。",
            )
            .toString()

        fun userDeniedJson(
            serverName: String,
            toolName: String,
            actionSummary: String,
            reason: String,
        ): String = JSONObject()
            .put("ok", false)
            .put("code", CODE_USER_DENIED)
            .put("server", serverName)
            .put("tool", toolName)
            .put("action_summary", actionSummary)
            .put("reason", reason)
            .put(
                "message",
                "用户已拒绝或确认超时未授权该 MCP 操作「$actionSummary」，请停止并向用户确认下一步指示，禁止绕过或重试。",
            )
            .toString()
    }
}
