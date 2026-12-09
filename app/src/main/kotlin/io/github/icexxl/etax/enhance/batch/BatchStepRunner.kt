/*
 * Copyright 2026 wangzan101
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.icexxl.etax.enhance.batch

import io.github.icexxl.etax.enhance.knowledge.RunKnowledgeInjector
import io.github.icexxl.etax.enhance.vscreen.MainScreenSpillWatcher
import io.github.mangi.eta.agent.device.RootShellDeviceController
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayController
import org.json.JSONArray
import org.json.JSONObject

internal data class BatchStepSpec(
    val tool: String,
    val args: JSONObject,
    val until: UntilCondition?,
)

/**
 * 一次执行多个连续 GUI/启动动作的批处理器（最多 15 步）：
 * - 每步前检测取消与 user steering（命中则 SKIPPED_FOR_STEERING 立即停下）
 * - 每步可选事件驱动 UntilWait 后置条件
 * - 任一步失败、安全门拒批、虚拟屏主屏溢出、连续 3 步页面停滞均提前停批
 * - 仅在整批结束后做一次轻量 after 观察，大幅降低回合数与 Token 消耗。
 * Ported & adapted from wangzan101/mika BatchRunner.kt (Apache-2.0).
 */
internal class BatchStepRunner(
    private val executeAction: (toolName: String, args: JSONObject) -> String,
    private val currentDisplayId: () -> Int,
    private val readLightState: (displayId: Int) -> LightScreenState?,
    private val currentUiSeq: () -> Long,
    private val awaitUiChange: (afterSeq: Long, timeoutMs: Long, interrupted: () -> Boolean) -> Boolean,
    private val snapshotBefore: () -> RootShellDeviceController.ElementObservation?,
    private val observeAfter: (before: RootShellDeviceController.ElementObservation?) -> JSONObject,
    private val checkCancellation: () -> Unit,
    private val hasPendingSteering: () -> Boolean,
    private val beforeStepGuard: (toolName: String, args: JSONObject, currentPkg: String?) -> String? = { _, _, _ -> null },
    private val checkSpillNeedsUser: (displayId: Int, token: MainScreenSpillWatcher.WatchToken) -> JSONObject? = { _, _ -> null },
    private val knowledgeInjector: RunKnowledgeInjector? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {
    fun run(args: JSONObject): AgentModelClient.ToolResult {
        val rawSteps = args.optJSONArray("steps")
            ?: return errorToolResult("INVALID_ARGUMENT", "do_steps 缺少 steps 数组")
        if (rawSteps.length() !in MIN_STEPS..MAX_STEPS) {
            return errorToolResult(
                "INVALID_ARGUMENT",
                "do_steps 的 steps 数量必须在 $MIN_STEPS 到 $MAX_STEPS 之间",
            )
        }
        val parsed = ArrayList<BatchStepSpec>(rawSteps.length())
        for (i in 0 until rawSteps.length()) {
            val item = rawSteps.optJSONObject(i)
                ?: return errorToolResult("INVALID_ARGUMENT", "第 ${i + 1} 步不是合法 JSON 对象")
            val tool = item.optString("tool").trim()
            if (tool !in ALLOWED_TOOLS) {
                return errorToolResult(
                    "INVALID_ARGUMENT",
                    "第 ${i + 1} 步的工具 '$tool' 不在批处理白名单内",
                )
            }
            val stepArgs = item.optJSONObject("args")?.let { JSONObject(it.toString()) } ?: JSONObject().apply {
                val keys = item.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k !in CONTROL_KEYS) put(k, item.get(k))
                }
            }
            val until = UntilCondition.fromStepJson(item)
            parsed += BatchStepSpec(tool = tool, args = stepArgs, until = until)
        }

        val initialBefore = snapshotBefore()
        val resultsArray = JSONArray()
        var completed = 0
        var stoppedReason: String? = null
        var lastSig: String? = readLightState(currentDisplayId())?.signature
        var sameSigStreak = 0
        val waiter = UntilWait(
            readScreen = { readLightState(currentDisplayId()) },
            currentSeq = currentUiSeq,
            awaitChange = awaitUiChange,
            clock = clock,
            sleep = sleep,
            interrupted = hasPendingSteering,
            checkCancellation = checkCancellation,
        )

        for ((index, step) in parsed.withIndex()) {
            checkCancellation()
            if (hasPendingSteering()) {
                stoppedReason = STOP_STEERING
                appendSkippedSteps(resultsArray, parsed, index, STOP_STEERING)
                break
            }
            val currentPkg = readLightState(currentDisplayId())?.packageName?.ifBlank { null }
                ?: initialBefore?.packageName?.ifBlank { null }
            val guardErrorJson = beforeStepGuard(step.tool, step.args, currentPkg)
            if (guardErrorJson != null) {
                val errObj = runCatching { JSONObject(guardErrorJson) }.getOrNull()
                val errCode = errObj?.optString("code")?.ifBlank { "STEP_BLOCKED" } ?: "STEP_BLOCKED"
                resultsArray.put(
                    JSONObject()
                        .put("step", index)
                        .put("tool", step.tool)
                        .put("ok", false)
                        .put("executed", false)
                        .put("code", errCode)
                        .apply {
                            errObj?.optString("message")?.takeIf { it.isNotBlank() }?.let { put("message", it) }
                        },
                )
                stoppedReason = errCode
                break
            }

            val seqBeforeStep = currentUiSeq()
            val displayBefore = currentDisplayId()
            val spillToken = if (VirtualDisplayController.isShellDisplay(displayBefore)) {
                MainScreenSpillWatcher.arm(displayBefore)
            } else {
                null
            }

            val rawStepOut = try {
                if (step.tool == "wait") {
                    runCancellableWait(step.args)
                } else {
                    executeAction(step.tool, step.args)
                }
            } catch (cancelled: AgentRunCancelledException) {
                throw cancelled
            }
            val stepObj = runCatching { JSONObject(rawStepOut) }.getOrElse {
                JSONObject().put("ok", false).put("code", "INVALID_RESULT").put("message", rawStepOut)
            }
            val stepOk = stepObj.optBoolean("ok", false)
            val entry = JSONObject()
                .put("step", index)
                .put("tool", step.tool)
                .put("ok", stepOk)
                .put("executed", stepObj.optString("code") != STOP_STEERING)

            if (!stepOk) {
                val code = stepObj.optString("code").ifBlank { "STEP_FAILED" }
                entry.put("code", code)
                stepObj.optString("message").takeIf { it.isNotBlank() }?.let { entry.put("message", it) }
                resultsArray.put(entry)
                stoppedReason = if (code == STOP_STEERING) STOP_STEERING else code
                if (code == STOP_STEERING) {
                    appendSkippedSteps(resultsArray, parsed, index + 1, STOP_STEERING)
                }
                break
            }

            completed++
            if (spillToken != null) {
                val spillJson = checkSpillNeedsUser(displayBefore, spillToken)
                if (spillJson != null) {
                    entry.put("main_screen_spill", spillJson)
                    resultsArray.put(entry)
                    stoppedReason = "MAIN_SCREEN_SPILL"
                    break
                }
            }

            var waitOutcome: UntilOutcome? = null
            if (step.until != null) {
                waitOutcome = waiter.run(step.until, baselineSeq = seqBeforeStep)
                entry.put(
                    "wait",
                    JSONObject()
                        .put("met", waitOutcome.met)
                        .put("waited_ms", waitOutcome.waitedMs)
                        .apply {
                            waitOutcome.stoppedReason?.let { put("stopped_reason", it) }
                        },
                )
                if (!waitOutcome.met) {
                    entry.put("ok", false)
                    resultsArray.put(entry)
                    stoppedReason = waitOutcome.stoppedReason ?: UntilOutcome.STOP_TIMEOUT
                    if (stoppedReason == STOP_STEERING) {
                        appendSkippedSteps(resultsArray, parsed, index + 1, STOP_STEERING)
                    }
                    break
                }
            }

            resultsArray.put(entry)

            // 连续 3 步界面无任何变化时提前终止无意义批处理
            if (step.tool in STATE_CHANGING_TOOLS && index < parsed.lastIndex) {
                val afterLight = readLightState(currentDisplayId())
                val currentSig = afterLight?.signature
                if (!currentSig.isNullOrBlank()) {
                    if (currentSig == lastSig) {
                        sameSigStreak++
                        if (sameSigStreak >= STALL_THRESHOLD) {
                            stoppedReason = "NO_PROGRESS_STALL"
                            break
                        }
                    } else {
                        sameSigStreak = 0
                        lastSig = currentSig
                    }
                }
            }
        }

        val afterJson = observeAfter(initialBefore)
        val out = JSONObject()
            .put("ok", stoppedReason == null)
            .put("tool", TOOL_NAME)
            .put("steps_completed", completed)
            .put("total_steps", parsed.size)
            .apply {
                if (stoppedReason != null) put("stopped_reason", stoppedReason)
            }
            .put("results", resultsArray)
            .put("after", afterJson)

        val pkg = afterJson.optString("package").ifBlank { null }
        knowledgeInjector?.injectAppIfNeeded(pkg, out)
        return AgentModelClient.ToolResult(out.toString())
    }

    private fun runCancellableWait(args: JSONObject): String {
        val durationMs = args.optLong("duration_ms", 1_000L).coerceIn(100L, 30_000L)
        var elapsed = 0L
        while (elapsed < durationMs) {
            checkCancellation()
            if (hasPendingSteering()) {
                return JSONObject()
                    .put("ok", false)
                    .put("code", STOP_STEERING)
                    .put("message", "等待被新的用户消息打断")
                    .toString()
            }
            val slice = (durationMs - elapsed).coerceAtMost(100L)
            sleep(slice)
            elapsed += slice
        }
        return JSONObject()
            .put("ok", true)
            .put("tool", "wait")
            .put("duration_ms", durationMs)
            .toString()
    }

    private fun appendSkippedSteps(
        results: JSONArray,
        parsed: List<BatchStepSpec>,
        fromIndex: Int,
        reason: String,
    ) {
        for (idx in fromIndex until parsed.size) {
            results.put(
                JSONObject()
                    .put("step", idx)
                    .put("tool", parsed[idx].tool)
                    .put("ok", false)
                    .put("executed", false)
                    .put("code", reason),
            )
        }
    }

    private fun errorToolResult(code: String, message: String): AgentModelClient.ToolResult =
        AgentModelClient.ToolResult(
            JSONObject()
                .put("ok", false)
                .put("tool", TOOL_NAME)
                .put("code", code)
                .put("message", message)
                .toString(),
        )

    companion object {
        const val TOOL_NAME = "do_steps"
        const val MIN_STEPS = 1
        const val MAX_STEPS = 15
        const val STOP_STEERING = UntilOutcome.STOP_NEW_MESSAGE
        private const val STALL_THRESHOLD = 3

        val ALLOWED_TOOLS = setOf(
            "tap",
            "tap_area",
            "tap_element",
            "long_press",
            "long_press_element",
            "swipe",
            "scroll",
            "scroll_element",
            "type_text",
            "press_key",
            "set_wheel",
            "wait",
            "launch_app",
        )

        private val STATE_CHANGING_TOOLS = ALLOWED_TOOLS - setOf("wait")
        private val CONTROL_KEYS = setOf("tool", "args", "until", "expect", "expect_gone", "expect_app", "ui_changed", "timeout_ms", "timeout_s")
    }
}
