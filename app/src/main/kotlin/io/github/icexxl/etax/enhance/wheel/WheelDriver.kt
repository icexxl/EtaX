/*
 * Copyright 2026 wangzan101
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.icexxl.etax.enhance.wheel

import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import io.github.icexxl.etax.enhance.ocr.OcrTextLine
import io.github.mangi.eta.agent.accessibility.realText
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class WheelOutcome(
    val ok: Boolean,
    val current: String?,
    val previous: String?,
    val method: String,
    val reason: String? = null,
    val attempts: Int = 0,
)

/**
 * 滚轮控件驱动器：依次尝试「直接输入」「无障碍步进」「校准像素慢拖」并将结果读回校验。
 * Ported & adapted from wangzan101/mika WheelDriver.kt (Apache-2.0).
 */
internal class WheelDriver(
    private val width: Int,
    private val height: Int,
    private val quiet: (quietMs: Long, capMs: Long) -> Unit,
    private val drag: (points: List<Pair<Int, Int>>, slow: Boolean) -> Boolean,
    private val readOcr: () -> List<OcrTextLine>?,
    private val checkInterrupted: () -> Unit = {},
) {
    private var attempts = 0

    private data class Reading(
        val current: String?,
        val items: List<WheelMath.Item>,
        val selected: Int,
    ) {
        val texts: List<String> get() = items.map { it.text }
    }

    private data class Column(
        val root: AccessibilityNodeInfo,
        val box: Rect,
        val left: Int,
        val right: Int,
        val midY: Int,
        val rowHeight: Int,
    )

    fun set(start: AccessibilityNodeInfo, targetValue: String): WheelOutcome {
        checkInterrupted()
        val startBox = Rect().also(start::getBoundsInScreen)
        if (startBox.isEmpty) return outcome(false, null, null, "none", "not_a_wheel")
        val wheel = scrollableWheel(start, startBox)
        val col = columnOf(start, startBox, wheel)
        var now = read(col)
        val from = now.current
        if (from == null && now.items.size < 2) {
            val scrollable = wheel != null || start.isScrollable
            return outcome(
                ok = false,
                current = null,
                previous = null,
                method = "none",
                reason = if (scrollable) "unknown_value" else "not_a_wheel",
            )
        }
        if (WheelMath.matches(from, targetValue)) {
            return outcome(ok = true, current = from, previous = from, method = "none")
        }

        // 1. 若滚轮内存在可直接写入的输入框，直接设置并读回验证
        editableOf(wheel ?: start)?.let { field ->
            if (typeInto(field, targetValue)) {
                now = settled(col)
                if (WheelMath.matches(now.current, targetValue)) {
                    return outcome(true, now.current, from, "text")
                }
            }
        }

        // 2. 支持无障碍 ACTION_SCROLL_FORWARD/BACKWARD 的系统滚轮
        if (wheel != null && canStep(wheel)) {
            val steps = WheelSteps(targetValue, cap = MAX_STEPS)
            var stopped: String? = null
            var rechecks = 0
            loop@ while (true) {
                checkInterrupted()
                when (val s = steps.next(now.current, now.texts)) {
                    WheelSteps.Step.Done -> {
                        now = settled(col)
                        if (WheelMath.matches(now.current, targetValue)) {
                            return outcome(true, now.current, from, "actions")
                        }
                        if (++rechecks > MAX_RECHECKS) {
                            stopped = "not_reached"
                            break@loop
                        }
                    }
                    is WheelSteps.Step.Stop -> {
                        stopped = s.reason
                        break@loop
                    }
                    is WheelSteps.Step.Act -> {
                        val action = if (s.forward) {
                            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        } else {
                            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                        }
                        var done = 0
                        repeat(s.count) {
                            checkInterrupted()
                            if (wheel.performAction(action)) done++
                        }
                        attempts += s.count
                        quiet(STEP_QUIET_MS, STEP_CAP_MS)
                        wheel.refresh()
                        now = settled(col)
                        if (done == 0 && !WheelMath.matches(now.current, targetValue)) {
                            stopped = "at_end"
                            break@loop
                        }
                    }
                }
            }
            if (stopped == "at_end" || stopped == "cap") {
                return outcome(false, now.current, from, "actions", stopped)
            }
        }

        // 3. 自绘滚轮 / 步进无法停准：估算行高并执行分段慢拖 + 实走格数自校准
        val drags = WheelDrags(targetValue, col.rowHeight)
        var lastDragged = 0
        var rechecks = 0
        val dragCap = ((width.coerceAtLeast(1) * 0.45f).toInt()).coerceIn(120, 420)
        val centerX = ((col.left + col.right) / 2).coerceIn(1, (width - 2).coerceAtLeast(1))
        val anchorY = col.midY.coerceIn(col.box.top + 8, (col.box.bottom - 8).coerceAtLeast(col.box.top + 8))

        while (true) {
            checkInterrupted()
            val step = drags.next(
                items = now.texts,
                selected = now.selected,
                centers = now.items.map { it.centerY },
                dragged = lastDragged,
            )
            when (step) {
                WheelDrags.Step.Done -> {
                    now = settled(col)
                    if (WheelMath.matches(now.current, targetValue)) {
                        return outcome(true, now.current, from, "drag")
                    }
                    if (++rechecks > MAX_RECHECKS) {
                        return outcome(false, now.current, from, "drag", "not_reached")
                    }
                }
                is WheelDrags.Step.Stop -> {
                    return outcome(false, now.current, from, "drag", step.reason)
                }
                is WheelDrags.Step.Drag -> {
                    val effectiveHeight = (drags.itemHeight * step.boost).roundToInt().coerceAtLeast(12)
                    val maxSpan = ((col.box.height() * 0.72f).toInt()).coerceAtLeast(effectiveHeight)
                        .coerceAtMost(maxOf(dragCap, effectiveHeight))
                    val segments = WheelMath.drags(step.steps, effectiveHeight, maxSpan)
                    var movedTotal = 0
                    for (dy in segments) {
                        checkInterrupted()
                        val clampedDy = dy.coerceIn(-(anchorY - 16), (height - 16 - anchorY).coerceAtLeast(16))
                        if (abs(clampedDy) < 4) continue
                        val startY = (anchorY + clampedDy / 2).coerceIn(12, (height - 12).coerceAtLeast(12))
                        val endY = (anchorY - clampedDy / 2).coerceIn(12, (height - 12).coerceAtLeast(12))
                        drag(listOf(centerX to startY, centerX to endY), step.slow)
                        attempts++
                        movedTotal += clampedDy
                        quiet(DRAG_QUIET_MS, DRAG_CAP_MS)
                    }
                    lastDragged = movedTotal
                    col.root.refresh()
                    now = settled(col)
                }
            }
        }
    }

    private fun settled(col: Column): Reading {
        quiet(SETTLE_QUIET_MS, SETTLE_CAP_MS)
        col.root.refresh()
        return read(col)
    }

    private fun read(col: Column): Reading {
        val rawNodes = collectLeafItems(col.root, col.left, col.right)
        var items = rawNodes.sortedBy { it.centerY }
        var heightEst = WheelMath.itemHeight(items.map { it.centerY }) ?: col.rowHeight
        var sel = WheelMath.selectedIndex(items, col.midY, heightEst)
        if (items.size < 2) {
            val ocrLines = readOcr().orEmpty().mapNotNull { line ->
                val cx = px(line.centerX, width)
                val cy = px(line.centerY, height)
                val boxH = (px(line.bottom, height) - px(line.top, height)).coerceAtLeast(0)
                if (cx in col.left..col.right) {
                    WheelMath.Item(text = line.text, centerX = cx, centerY = cy, selected = false, height = boxH)
                } else {
                    null
                }
            }.sortedBy { it.centerY }
            if (ocrLines.size > items.size) {
                items = ocrLines
                heightEst = WheelMath.itemHeight(items.map { it.centerY }) ?: col.rowHeight
                sel = WheelMath.selectedIndex(items, col.midY, heightEst)
            }
        }
        val filtered = if (sel in items.indices) WheelMath.column(items, sel) else items
        val finalSel = if (filtered.size == items.size) {
            sel
        } else {
            WheelMath.selectedIndex(filtered, col.midY, WheelMath.itemHeight(filtered.map { it.centerY }) ?: heightEst)
        }
        var current = filtered.getOrNull(finalSel)?.text
        if (current == null && filtered.size >= 2) {
            val above = filtered.lastOrNull { it.centerY < col.midY }?.text
            val below = filtered.firstOrNull { it.centerY > col.midY }?.text
            if (above != null && below != null) {
                current = WheelMath.between(above, below)
            }
        }
        return Reading(
            current = WheelMath.clean(current) ?: current,
            items = filtered,
            selected = finalSel,
        )
    }

    private fun scrollableWheel(start: AccessibilityNodeInfo, startBox: Rect): AccessibilityNodeInfo? {
        if (start.isScrollable) return start
        var cur: AccessibilityNodeInfo? = start.parent
        var hops = 0
        while (cur != null && hops < 4) {
            if (cur.isScrollable) return cur
            cur = cur.parent
            hops++
        }
        if (WheelMath.isWheelClassName(start.className?.toString().orEmpty())) return start
        return null
    }

    private fun columnOf(
        start: AccessibilityNodeInfo,
        startBox: Rect,
        wheel: AccessibilityNodeInfo?,
    ): Column {
        val root = wheel ?: start.parent?.takeIf { !Rect().also(it::getBoundsInScreen).isEmpty } ?: start
        val rootBox = Rect().also(root::getBoundsInScreen)
        val box = if (rootBox.isEmpty) startBox else rootBox
        val narrowCol = start !== root && startBox.width() > 0 && startBox.width() < box.width() * 0.65f
        val left = if (narrowCol) (startBox.left - 8).coerceAtLeast(box.left) else box.left
        val right = if (narrowCol) (startBox.right + 8).coerceAtMost(box.right) else box.right
        val midY = if (narrowCol) startBox.centerY() else box.centerY()
        val rowHeight = if (start !== root && startBox.height() in 12..300) {
            startBox.height()
        } else {
            (box.height() / 5).coerceIn(40, 160)
        }
        return Column(root = root, box = box, left = left, right = right, midY = midY, rowHeight = rowHeight)
    }

    private fun collectLeafItems(
        root: AccessibilityNodeInfo,
        left: Int,
        right: Int,
    ): List<WheelMath.Item> {
        val out = mutableListOf<WheelMath.Item>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue += root
        var visited = 0
        val rect = Rect()
        while (queue.isNotEmpty() && visited < 120) {
            val node = queue.removeFirst()
            visited++
            if (!node.isVisibleToUser) continue
            node.getBoundsInScreen(rect)
            val label = node.realText().ifBlank { node.contentDescription?.toString().orEmpty() }.trim()
            if (label.isNotEmpty() && !rect.isEmpty && rect.centerX() in left..right) {
                out += WheelMath.Item(
                    text = label,
                    centerX = rect.centerX(),
                    centerY = rect.centerY(),
                    selected = node.isSelected,
                    height = rect.height(),
                )
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let(queue::addLast)
            }
        }
        return out
    }

    private fun editableOf(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (root.isEditable && root.isEnabled) return root
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue += root
        var visited = 0
        while (queue.isNotEmpty() && visited < 40) {
            val node = queue.removeFirst()
            visited++
            if (node.isEditable && node.isEnabled && node.isVisibleToUser) return node
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let(queue::addLast)
            }
        }
        return null
    }

    private fun typeInto(field: AccessibilityNodeInfo, value: String): Boolean {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        val ok = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (!ok) return false
        field.performAction(AccessibilityNodeInfo.ACTION_CLEAR_FOCUS)
        quiet(STEP_QUIET_MS, STEP_CAP_MS)
        field.refresh()
        return true
    }

    private fun canStep(wheel: AccessibilityNodeInfo): Boolean {
        val actions = wheel.actionList.orEmpty().map { it.id }
        return AccessibilityNodeInfo.ACTION_SCROLL_FORWARD in actions ||
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD in actions
    }

    private fun px(norm: Int, size: Int): Int =
        if (size <= 1) 0 else ((norm.toLong() * (size - 1)) / 999L).toInt()

    private fun outcome(
        ok: Boolean,
        current: String?,
        previous: String?,
        method: String,
        reason: String? = null,
    ) = WheelOutcome(
        ok = ok,
        current = WheelMath.clean(current) ?: current,
        previous = WheelMath.clean(previous) ?: previous,
        method = method,
        reason = reason,
        attempts = attempts,
    )

    companion object {
        private const val MAX_STEPS = 80
        private const val MAX_RECHECKS = 2
        private const val STEP_QUIET_MS = 180L
        private const val STEP_CAP_MS = 600L
        private const val DRAG_QUIET_MS = 220L
        private const val DRAG_CAP_MS = 750L
        private const val SETTLE_QUIET_MS = 260L
        private const val SETTLE_CAP_MS = 900L
    }
}
