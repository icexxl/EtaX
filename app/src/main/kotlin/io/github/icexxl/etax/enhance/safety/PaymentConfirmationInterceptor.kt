/*
 * Copyright 2026 wangzan101
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.icexxl.etax.enhance.safety

import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.config.Prefs
import org.json.JSONObject
import java.util.UUID

/**
 * Marks the current execution thread as unattended (scheduled task or child subagent).
 * Unattended executions NEVER block waiting for interactive user approval.
 */
internal object PaymentConfirmationContext {
    private val unattendedLocal = ThreadLocal<Boolean>()

    val isUnattended: Boolean
        get() = unattendedLocal.get() == true

    inline fun <T> withUnattended(unattended: Boolean = true, block: () -> T): T {
        val prev = unattendedLocal.get()
        unattendedLocal.set(unattended)
        return try {
            block()
        } finally {
            if (prev == null) unattendedLocal.remove() else unattendedLocal.set(prev)
        }
    }
}

/**
 * Intercepts high-risk GUI actions before execution and obtains explicit user confirmation
 * via [AgentRunController] + [AgentEvent.ConfirmationRequested].
 * Ported & adapted from wangzan101/mika ConfirmationGate.kt (Apache-2.0).
 */
internal class PaymentConfirmationInterceptor(
    private val runController: AgentRunController,
    private val emitEvent: (AgentEvent) -> Unit,
    private val isEnabled: () -> Boolean = { Prefs.isEnabled(Prefs.Keys.AGENT_PAYMENT_CONFIRM_ENABLED) },
    private val isUnattended: () -> Boolean = { PaymentConfirmationContext.isUnattended },
    private val confirmTimeoutMs: Long = DEFAULT_CONFIRM_TIMEOUT_MS,
) {
    /**
     * Checks whether [input] triggers the payment/irreversible confirmation gate.
     * Returns `null` when allowed to proceed, or a structured error JSON string to return
     * directly from the tool without executing the action.
     */
    fun checkBeforeAction(input: PaymentRiskDetector.RiskInput): String? {
        if (!isEnabled()) return null
        val assessment = PaymentRiskDetector.assess(input)
        if (!assessment.risky) return null

        val actionSummary = buildActionSummary(input, assessment.matchedLabel)
        if (isUnattended()) {
            return approvalUnavailableJson(
                actionSummary = actionSummary,
                reason = assessment.reason,
                packageName = input.packageName,
            )
        }

        val requestId = UUID.randomUUID().toString()
        val pending = AgentRunController.PendingConfirmation(
            requestId = requestId,
            actionSummary = actionSummary,
            reason = assessment.reason,
            packageName = input.packageName,
            nodeText = assessment.matchedLabel,
        )
        emitEvent(
            AgentEvent.ConfirmationRequested(
                requestId = pending.requestId,
                actionSummary = pending.actionSummary,
                reason = pending.reason,
                packageName = pending.packageName,
                nodeText = pending.nodeText,
            ),
        )

        val approved = try {
            runController.awaitConfirmation(pending, timeoutMs = confirmTimeoutMs)
        } catch (cancelled: AgentRunCancelledException) {
            emitEvent(AgentEvent.ConfirmationResolved(requestId = requestId, approved = false))
            throw cancelled
        }

        emitEvent(AgentEvent.ConfirmationResolved(requestId = requestId, approved = approved))
        if (approved) return null

        return userDeniedJson(
            actionSummary = actionSummary,
            reason = assessment.reason,
            packageName = input.packageName,
        )
    }

    private fun buildActionSummary(
        input: PaymentRiskDetector.RiskInput,
        matchedLabel: String,
    ): String {
        val pkgPart = input.packageName.takeIf { it.isNotBlank() }?.let { "[$it] " }.orEmpty()
        return "$pkgPart${input.action}: 「$matchedLabel」"
    }

    companion object {
        const val CODE_APPROVAL_UNAVAILABLE = "APPROVAL_UNAVAILABLE"
        const val CODE_USER_DENIED_ACTION = "USER_DENIED_ACTION"
        const val DEFAULT_CONFIRM_TIMEOUT_MS = 120_000L

        fun approvalUnavailableJson(
            actionSummary: String,
            reason: String,
            packageName: String = "",
        ): String = JSONObject()
            .put("ok", false)
            .put("code", CODE_APPROVAL_UNAVAILABLE)
            .put("action_summary", actionSummary)
            .put("reason", reason)
            .apply { if (packageName.isNotBlank()) put("package_name", packageName) }
            .put(
                "message",
                "当前运行在无人值守上下文（定时任务或子代理）中，检测到高风险操作（$actionSummary：$reason），无法弹窗请求人工确认，已拒绝执行。",
            )
            .toString()

        fun userDeniedJson(
            actionSummary: String,
            reason: String,
            packageName: String = "",
        ): String = JSONObject()
            .put("ok", false)
            .put("code", CODE_USER_DENIED_ACTION)
            .put("action_summary", actionSummary)
            .put("reason", reason)
            .apply { if (packageName.isNotBlank()) put("package_name", packageName) }
            .put(
                "message",
                "用户已拒绝或确认超时未授权该高风险操作（$actionSummary），请停止并向用户确认下一步指示。",
            )
            .toString()
    }
}
