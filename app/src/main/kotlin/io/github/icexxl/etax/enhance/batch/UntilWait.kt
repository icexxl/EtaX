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

import io.github.mangi.eta.agent.accessibility.AgentAccessibilityService
import io.github.mangi.eta.agent.device.RootShellDeviceController
import org.json.JSONObject

internal data class UntilCondition(
    val textAppears: String? = null,
    val textDisappears: String? = null,
    val packageIs: String? = null,
    val uiChanged: Boolean = false,
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    val isActive: Boolean
        get() = !textAppears.isNullOrBlank() ||
            !textDisappears.isNullOrBlank() ||
            !packageIs.isNullOrBlank() ||
            uiChanged

    companion object {
        const val DEFAULT_TIMEOUT_MS = 5_000L
        const val MAX_TIMEOUT_MS = 30_000L

        fun fromStepJson(step: JSONObject): UntilCondition? {
            val obj = step.optJSONObject("until")
            val textAppears = obj?.optString("text_appears")?.ifBlank { null }
                ?: obj?.optString("expect")?.ifBlank { null }
                ?: step.optString("expect").ifBlank { null }
            val textDisappears = obj?.optString("text_disappears")?.ifBlank { null }
                ?: obj?.optString("expect_gone")?.ifBlank { null }
                ?: step.optString("expect_gone").ifBlank { null }
            val packageIs = obj?.optString("package_is")?.ifBlank { null }
                ?: obj?.optString("expect_app")?.ifBlank { null }
                ?: step.optString("expect_app").ifBlank { null }
            val uiChanged = obj?.optBoolean("ui_changed", false) == true ||
                step.optBoolean("ui_changed", false)
            val timeoutMs = when {
                obj?.has("timeout_ms") == true -> obj.optLong("timeout_ms", DEFAULT_TIMEOUT_MS)
                step.has("timeout_ms") -> step.optLong("timeout_ms", DEFAULT_TIMEOUT_MS)
                obj?.has("timeout_s") == true -> (obj.optDouble("timeout_s", 5.0) * 1000.0).toLong()
                step.has("timeout_s") -> (step.optDouble("timeout_s", 5.0) * 1000.0).toLong()
                else -> DEFAULT_TIMEOUT_MS
            }.coerceIn(0L, MAX_TIMEOUT_MS)
            val cond = UntilCondition(
                textAppears = textAppears?.trim(),
                textDisappears = textDisappears?.trim(),
                packageIs = packageIs?.trim(),
                uiChanged = uiChanged,
                timeoutMs = timeoutMs,
            )
            return cond.takeIf { it.isActive }
        }
    }
}

internal data class UntilOutcome(
    val met: Boolean,
    val stoppedReason: String? = null,
    val waitedMs: Long = 0L,
) {
    companion object {
        const val STOP_NEW_MESSAGE = "SKIPPED_FOR_STEERING"
        const val STOP_TIMEOUT = "UNTIL_TIMEOUT"
        const val STOP_APP_SWITCHED = "UNEXPECTED_APP_SWITCHED"
        const val STOP_SYSTEM_DIALOG = "UNEXPECTED_SYSTEM_DIALOG"
    }
}

internal data class LightScreenState(
    val packageName: String,
    val windowId: Int?,
    val visibleTexts: List<String>,
    val overlayWindowIds: Set<Int> = emptySet(),
    val signature: String = "",
)

/**
 * 事件驱动的批处理步骤后置条件等待器，每轮响应无障碍 UI 变更序列并即时检测取消/steering。
 * Ported & adapted from wangzan101/mika UntilWait.kt (Apache-2.0).
 */
internal class UntilWait(
    private val readScreen: () -> LightScreenState?,
    private val currentSeq: () -> Long,
    private val awaitChange: (afterSeq: Long, timeoutMs: Long, interrupted: () -> Boolean) -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val interrupted: () -> Boolean,
    private val checkCancellation: () -> Unit = {},
) {
    fun run(condition: UntilCondition, baselineSeq: Long? = null): UntilOutcome {
        checkCancellation()
        if (interrupted()) return UntilOutcome(false, UntilOutcome.STOP_NEW_MESSAGE, 0L)
        val startMs = clock()
        val initialSeq = baselineSeq ?: currentSeq()
        val timeout = condition.timeoutMs.coerceIn(0L, UntilCondition.MAX_TIMEOUT_MS)
        val maxRounds = (timeout / MIN_GAP_MS + 4L).toInt().coerceAtLeast(2)

        var base: LightScreenState? = null
        var suspect: String? = null
        var suspectCount = 0

        repeat(maxRounds) {
            checkCancellation()
            if (interrupted()) {
                return UntilOutcome(false, UntilOutcome.STOP_NEW_MESSAGE, elapsed(startMs))
            }
            val nowSeq = currentSeq()
            val snap = readScreen()
            val seqChanged = nowSeq > initialSeq
            if (snap != null) {
                val first = base ?: snap.also { base = it }
                val unexpected = detectUnexpected(first, snap, condition)
                if (unexpected == null && holds(condition, snap, seqChanged || snap.signature != first.signature)) {
                    return UntilOutcome(true, null, elapsed(startMs))
                }
                if (unexpected != null && unexpected == suspect) {
                    suspectCount++
                } else {
                    suspect = unexpected
                    suspectCount = if (unexpected == null) 0 else 1
                }
                if (suspect != null && suspectCount >= CONFIRM_READS) {
                    return UntilOutcome(false, suspect, elapsed(startMs))
                }
            } else if (condition.uiChanged && seqChanged && !condition.requiresScreenText) {
                return UntilOutcome(true, null, elapsed(startMs))
            }

            if (interrupted()) {
                return UntilOutcome(false, UntilOutcome.STOP_NEW_MESSAGE, elapsed(startMs))
            }
            val remaining = timeout - elapsed(startMs)
            if (remaining <= 0L) {
                return UntilOutcome(false, UntilOutcome.STOP_TIMEOUT, elapsed(startMs))
            }
            val changed = awaitChange(nowSeq, remaining.coerceAtMost(POLL_SLICE_MS)) {
                checkCancellation()
                interrupted()
            }
            if (interrupted()) {
                return UntilOutcome(false, UntilOutcome.STOP_NEW_MESSAGE, elapsed(startMs))
            }
            if (changed) {
                val postGap = (timeout - elapsed(startMs)).coerceIn(0L, MIN_GAP_MS)
                if (postGap > 0L) sleep(postGap)
            }
        }
        return UntilOutcome(false, UntilOutcome.STOP_TIMEOUT, elapsed(startMs))
    }

    private fun elapsed(startMs: Long): Long = (clock() - startMs).coerceAtLeast(0L)

    private val UntilCondition.requiresScreenText: Boolean
        get() = !textAppears.isNullOrBlank() || !textDisappears.isNullOrBlank() || !packageIs.isNullOrBlank()

    companion object {
        private const val MIN_GAP_MS = 120L
        private const val POLL_SLICE_MS = 350L
        private const val CONFIRM_READS = 2

        fun holds(
            condition: UntilCondition,
            screen: LightScreenState,
            uiDidChange: Boolean,
        ): Boolean {
            condition.textAppears?.let { want ->
                if (screen.visibleTexts.none { it.contains(want, ignoreCase = true) }) return false
            }
            condition.textDisappears?.let { gone ->
                if (screen.visibleTexts.isEmpty() || screen.visibleTexts.any { it.contains(gone, ignoreCase = true) }) {
                    return false
                }
            }
            condition.packageIs?.let { pkg ->
                if (!screen.packageName.contains(pkg, ignoreCase = true)) return false
            }
            if (condition.uiChanged && !uiDidChange) return false
            return true
        }

        fun detectUnexpected(
            base: LightScreenState,
            now: LightScreenState,
            condition: UntilCondition,
        ): String? {
            if ((now.overlayWindowIds - base.overlayWindowIds).isNotEmpty()) {
                return UntilOutcome.STOP_SYSTEM_DIALOG
            }
            if (
                base.packageName.isNotBlank() &&
                now.packageName.isNotBlank() &&
                now.packageName != base.packageName &&
                condition.packageIs?.let { now.packageName.contains(it, ignoreCase = true) } != true
            ) {
                return UntilOutcome.STOP_APP_SWITCHED
            }
            return null
        }

        fun readLightState(
            deviceController: RootShellDeviceController,
            displayId: Int,
        ): LightScreenState? {
            val service = AgentAccessibilityService.current()
            val obs = service?.observeNodeSnapshot(
                maxNodes = 45,
                displayId = displayId,
                includeNodes = true,
            )
            val snapshot = obs?.snapshot
            if (snapshot != null) {
                val texts = snapshot.nodes.mapNotNull { n ->
                    n.text.ifBlank { n.desc }.takeIf { it.isNotBlank() }
                }
                val sig = "${snapshot.packageName}|${snapshot.windowId}|${snapshot.nodes.size}|${texts.take(8).joinToString(",")}"
                return LightScreenState(
                    packageName = snapshot.packageName,
                    windowId = snapshot.windowId,
                    visibleTexts = texts,
                    signature = sig,
                )
            }
            val fallback = runCatching {
                deviceController.observe(
                    includeScreenshot = false,
                    includeUiTree = true,
                    maxNodes = 45,
                    displayId = displayId,
                )
            }.getOrNull() ?: return null
            val elements = fallback.elementObservation ?: return null
            val texts = elements.nodes.mapNotNull { n ->
                n.text.ifBlank { n.desc }.takeIf { it.isNotBlank() }
            }
            val sig = "${elements.packageName}|${elements.windowId}|${elements.nodes.size}|${texts.take(8).joinToString(",")}"
            return LightScreenState(
                packageName = elements.packageName,
                windowId = elements.windowId,
                visibleTexts = texts,
                signature = sig,
            )
        }
    }
}
