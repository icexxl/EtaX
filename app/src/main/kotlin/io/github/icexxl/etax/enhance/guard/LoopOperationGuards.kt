/*
 * Copyright 2026 wangzan101
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.icexxl.etax.enhance.guard

import org.json.JSONObject
import java.security.MessageDigest

/**
 * Runtime loop guards for agent tool execution:
 * - Consecutive failure streak (nudge -> hard stop)
 * - No-progress GUI action streak (before/after screen signature unchanged)
 * - State cycle detection (A -> B -> A -> B oscillation)
 * - Repeated identical read-only queries (read loop)
 * Resets cleanly when user injects a steering supplement.
 *
 * Ported & adapted from wangzan101/mika OperationGuards.kt & GuardRules.kt (Apache-2.0).
 */
internal class LoopOperationGuards(
    private val failureNudgeThreshold: Int = DEFAULT_FAILURE_NUDGE,
    private val failureStopThreshold: Int = DEFAULT_FAILURE_STOP,
    private val noProgressNudgeThreshold: Int = DEFAULT_NO_PROGRESS_NUDGE,
    private val noProgressStopThreshold: Int = DEFAULT_NO_PROGRESS_STOP,
    private val readLoopNudgeThreshold: Int = DEFAULT_READ_LOOP_NUDGE,
    private val readLoopStopThreshold: Int = DEFAULT_READ_LOOP_STOP,
    private val cycleStopThreshold: Int = DEFAULT_CYCLE_STOP,
) {
    data class BatchItem(
        val toolName: String,
        val argumentsJson: String,
        val resultContent: String,
    )

    sealed interface GuardOutcome {
        data object Continue : GuardOutcome
        data class Nudge(val rule: String, val message: String) : GuardOutcome
        data class Stop(val code: String = CODE_LOOP_GUARD_TRIGGERED, val rule: String, val reason: String) : GuardOutcome
    }

    private var consecutiveFailures = 0
    private var noProgressStreak = 0
    private var readLoopStreak = 0
    private var cycleHits = 0
    private var lastReadKey: String? = null
    private var lastAfterSig: String? = null
    private val recentStates = ArrayDeque<String>()

    private var failureNudged = false
    private var noProgressNudged = false
    private var readLoopNudged = false
    private var cycleNudged = false

    fun resetForSteering() {
        consecutiveFailures = 0
        noProgressStreak = 0
        readLoopStreak = 0
        cycleHits = 0
        lastReadKey = null
        lastAfterSig = null
        recentStates.clear()
        failureNudged = false
        noProgressNudged = false
        readLoopNudged = false
        cycleNudged = false
    }

    fun recordBatch(items: List<BatchItem>): GuardOutcome {
        if (items.isEmpty()) return GuardOutcome.Continue
        val parsed = items.map { item ->
            val json = runCatching { JSONObject(item.resultContent) }.getOrNull()
            val ok = json?.optBoolean("ok", true) ?: true
            val code = json?.optString("code").orEmpty()
            Triple(item, json, ok to code)
        }

        val relevant = parsed.filter { (_, _, status) -> status.second !in POLICY_EXEMPT_CODES }
        if (relevant.isEmpty()) return GuardOutcome.Continue

        val anySuccess = relevant.any { (_, _, status) -> status.first }
        if (!anySuccess) {
            consecutiveFailures++
            val lastItem = relevant.last().first
            val lastCode = relevant.last().third.second
            if (consecutiveFailures >= failureStopThreshold) {
                return GuardOutcome.Stop(
                    rule = RULE_CONSECUTIVE_FAILURES,
                    reason = "工具连续失败 $consecutiveFailures 回合（最后一次：${lastItem.toolName} / $lastCode），循环防护已中止重复尝试。",
                )
            }
            if (consecutiveFailures >= failureNudgeThreshold && !failureNudged) {
                failureNudged = true
                return GuardOutcome.Nudge(
                    rule = RULE_CONSECUTIVE_FAILURES,
                    message = "注意：工具已连续失败 $consecutiveFailures 回合。请勿机械重试同一参数或操作，请改用其他路径或先重新观察当前状态。",
                )
            }
            return GuardOutcome.Continue
        }

        consecutiveFailures = 0
        failureNudged = false

        var latestNudge: GuardOutcome.Nudge? = null
        for ((item, json, status) in relevant) {
            if (!status.first) continue
            when (val single = evaluateSucceededStep(item.toolName, item.argumentsJson, item.resultContent, json)) {
                is GuardOutcome.Stop -> return single
                is GuardOutcome.Nudge -> latestNudge = single
                GuardOutcome.Continue -> Unit
            }
        }
        return latestNudge ?: GuardOutcome.Continue
    }

    fun recordOutcome(
        toolName: String,
        argumentsJson: String,
        resultContent: String,
    ): GuardOutcome = recordBatch(listOf(BatchItem(toolName, argumentsJson, resultContent)))

    private fun evaluateSucceededStep(
        toolName: String,
        argumentsJson: String,
        resultContent: String,
        json: JSONObject?,
    ): GuardOutcome {
        // Read-only identical polling detection.
        if (toolName in READ_ONLY_TOOLS) {
            val readKey = "$toolName|${argumentsJson.trim()}|${sha256Short(resultContent)}"
            if (readKey == lastReadKey) {
                readLoopStreak++
            } else {
                lastReadKey = readKey
                readLoopStreak = 1
                readLoopNudged = false
            }
            if (readLoopStreak >= readLoopStopThreshold) {
                return GuardOutcome.Stop(
                    rule = RULE_READ_LOOP,
                    reason = "只读工具 $toolName 连续 $readLoopStreak 次参数与返回完全一致，循环防护已停止无效轮询。",
                )
            }
            if (readLoopStreak >= readLoopNudgeThreshold && !readLoopNudged) {
                readLoopNudged = true
                return GuardOutcome.Nudge(
                    rule = RULE_READ_LOOP,
                    message = "注意：只读工具 $toolName 已连续 $readLoopStreak 次返回完全相同结果，请直接基于现有信息推进任务，避免重复读取。",
                )
            }
            return GuardOutcome.Continue
        }
        lastReadKey = null
        readLoopStreak = 0
        readLoopNudged = false

        // Mutating GUI no-progress & A-B-A-B cycle detection.
        if (toolName in MUTATING_GUI_TOOLS && json != null) {
            val sig = extractAfterSignature(json)
            if (sig != null) {
                val changedObj = json.optJSONObject("after")?.takeIf { it.has("screen_changed") }
                val unchanged = if (changedObj != null) {
                    !changedObj.optBoolean("screen_changed", true)
                } else {
                    sig == lastAfterSig
                }
                if (unchanged && lastAfterSig != null) {
                    noProgressStreak++
                } else {
                    noProgressStreak = 0
                    noProgressNudged = false
                }
                lastAfterSig = sig

                if (noProgressStreak >= noProgressStopThreshold) {
                    return GuardOutcome.Stop(
                        rule = RULE_NO_PROGRESS,
                        reason = "连续 $noProgressStreak 个界面动作后页面状态未发生变化，循环防护已停止空转。",
                    )
                }
                if (noProgressStreak >= noProgressNudgeThreshold && !noProgressNudged) {
                    noProgressNudged = true
                    return GuardOutcome.Nudge(
                        rule = RULE_NO_PROGRESS,
                        message = "注意：连续 $noProgressStreak 个界面动作后屏幕没有变化，请重新 observe_screen 检查遮挡、焦点或换用其他交互方式。",
                    )
                }

                // Cycle check (A -> B -> A -> B).
                recentStates.addLast(sig)
                while (recentStates.size > STATE_HISTORY_WINDOW) {
                    recentStates.removeFirst()
                }
                if (recentStates.size >= 4) {
                    val s = recentStates.toList()
                    val n = s.size
                    if (s[n - 1] == s[n - 3] && s[n - 2] == s[n - 4] && s[n - 1] != s[n - 2]) {
                        cycleHits++
                        if (cycleHits >= cycleStopThreshold) {
                            return GuardOutcome.Stop(
                                rule = RULE_STATE_CYCLE,
                                reason = "检测到界面状态在两个页面间往返死循环（A↔B 震荡），循环防护已终止当前尝试。",
                            )
                        }
                        if (!cycleNudged) {
                            cycleNudged = true
                            return GuardOutcome.Nudge(
                                rule = RULE_STATE_CYCLE,
                                message = "注意：检测到操作在两个相同界面之间来回跳转（A→B→A→B），请停止往返并检查目标是否已经完成或需要调整策略。",
                            )
                        }
                    } else if (s[n - 1] != s[n - 3]) {
                        cycleHits = 0
                        cycleNudged = false
                    }
                }
            }
        }
        return GuardOutcome.Continue
    }

    private fun extractAfterSignature(json: JSONObject): String? {
        val after = json.optJSONObject("after") ?: return null
        val explicit = after.optString("tree_signature").takeIf { it.isNotBlank() }
            ?: after.optString("signature").takeIf { it.isNotBlank() }
        if (explicit != null) return explicit
        val pkg = after.optString("package_name")
        val nodes = after.optJSONArray("nodes")?.toString() ?: ""
        if (pkg.isBlank() && nodes.isBlank()) return null
        return sha256Short("$pkg|$nodes")
    }

    private fun sha256Short(raw: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .take(12)
            .joinToString("") { "%02x".format(it) }

    companion object {
        const val CODE_LOOP_GUARD_TRIGGERED = "LOOP_GUARD_TRIGGERED"
        const val RULE_CONSECUTIVE_FAILURES = "consecutive_failures"
        const val RULE_NO_PROGRESS = "no_progress"
        const val RULE_READ_LOOP = "read_loop"
        const val RULE_STATE_CYCLE = "state_cycle"

        private const val DEFAULT_FAILURE_NUDGE = 3
        private const val DEFAULT_FAILURE_STOP = 5
        private const val DEFAULT_NO_PROGRESS_NUDGE = 3
        private const val DEFAULT_NO_PROGRESS_STOP = 5
        private const val DEFAULT_READ_LOOP_NUDGE = 3
        private const val DEFAULT_READ_LOOP_STOP = 5
        private const val DEFAULT_CYCLE_STOP = 2
        private const val STATE_HISTORY_WINDOW = 6

        private val POLICY_EXEMPT_CODES = setOf(
            "USER_DENIED_ACTION",
            "APPROVAL_UNAVAILABLE",
            "APP_ACCESS_DENIED",
        )

        private val READ_ONLY_TOOLS = setOf(
            "observe_screen",
            "read_file",
            "list_directory",
            "stat_file",
            "glob_files",
            "grep_files",
        )

        private val MUTATING_GUI_TOOLS = setOf(
            "tap", "tap_area", "tap_element",
            "long_press", "long_press_element",
            "swipe", "scroll", "scroll_element",
            "set_wheel", "type_text", "input_text", "replace_text", "clear_text", "paste_text", "press_key",
            "back", "home", "recents",
        )
    }
}
