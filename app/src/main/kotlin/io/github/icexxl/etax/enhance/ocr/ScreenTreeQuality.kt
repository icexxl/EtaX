/*
 * Copyright 2026 wangzan101
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.icexxl.etax.enhance.ocr

import kotlin.math.abs

/**
 * 评估无障碍界面树质量，并在树不足时利用离线 OCR 行补充文本定位。
 * Ported & adapted from wangzan101/mika TreeQuality.kt (Apache-2.0).
 */
internal enum class TreeQuality(val wire: String) {
    ADEQUATE("adequate"),
    PARTIAL("partial"),
    UNUSABLE("unusable"),
    PROTECTED("protected"),
}

internal data class TreeCheck(
    val quality: TreeQuality?,
    val reason: String? = null,
) {
    val poor: Boolean
        get() = quality == TreeQuality.PARTIAL || quality == TreeQuality.UNUSABLE

    val needsOcr: Boolean
        get() = quality == null || poor
}

internal data class OcrTextLine(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val confidence: Float? = null,
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
}

internal data class TreeNodeMetrics(
    val text: String,
    val desc: String,
    val hint: String,
    val clickable: Boolean,
    val editable: Boolean,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val name: String get() = text.ifBlank { desc }
    val meaningful: Boolean
        get() = text.isNotBlank() || desc.isNotBlank() || clickable || editable || hint.isNotBlank()
}

internal object ScreenTreeQuality {
    private const val ENOUGH_NAMED = 6
    private const val RICH_NAMED = 20
    private const val BLIND_AREA_RATIO = 0.2
    private const val NAMED_INSIDE_THRESHOLD = 3
    private const val MISSING_LINES_THRESHOLD = 3
    const val NORMALIZED_MAX = 999

    fun normalizeCoord(value: Int, size: Int): Int {
        if (size <= 0) return 0
        return ((value.toLong() * NORMALIZED_MAX) / size).toInt().coerceIn(0, NORMALIZED_MAX)
    }

    fun assess(
        nodes: List<TreeNodeMetrics>,
        screenWidth: Int,
        screenHeight: Int,
        isProtected: Boolean = false,
        hasWindow: Boolean = true,
        unreadableWindow: Boolean = false,
    ): TreeCheck {
        if (isProtected) return TreeCheck(TreeQuality.PROTECTED, "protected_window")
        if (unreadableWindow && nodes.none { it.meaningful }) {
            return TreeCheck(TreeQuality.UNUSABLE, "unreadable_window")
        }
        if (!hasWindow) return TreeCheck(TreeQuality.ADEQUATE)
        if (nodes.isEmpty()) return TreeCheck(TreeQuality.UNUSABLE, "empty_elements")

        val named = nodes.filter { it.name.isNotBlank() }
        val controls = nodes.filter { it.clickable || it.editable }
        val namedControls = controls.count { it.name.isNotBlank() || it.hint.isNotBlank() }
        val richNamed = named.size >= RICH_NAMED
        if (
            !richNamed &&
            controls.isNotEmpty() &&
            (namedControls == 0 || (controls.size >= 4 && namedControls * 3 <= controls.size))
        ) {
            return TreeCheck(
                quality = if (named.isEmpty()) TreeQuality.UNUSABLE else TreeQuality.PARTIAL,
                reason = "unlabeled_controls",
            )
        }
        if (named.isEmpty()) return TreeCheck(TreeQuality.UNUSABLE, "no_text")
        if (named.size < ENOUGH_NAMED || hasBlindArea(nodes, named, screenWidth, screenHeight)) {
            return TreeCheck(null)
        }
        return TreeCheck(TreeQuality.ADEQUATE)
    }

    fun refineWithOcr(
        initial: TreeCheck,
        missingLines: List<OcrTextLine>?,
    ): TreeCheck {
        if (initial.quality != null) return initial
        if (missingLines == null) return TreeCheck(TreeQuality.ADEQUATE)
        return if (missingLines.size >= MISSING_LINES_THRESHOLD) {
            TreeCheck(TreeQuality.PARTIAL, "text_outside_tree")
        } else {
            TreeCheck(TreeQuality.ADEQUATE)
        }
    }

    /**
     * 过滤已在无障碍节点里存在的文字并合并中英识别器重复框，保留按阅读顺序排列的新增可见文字行。
     */
    fun filterAndDeduplicateOcrLines(
        ocrLines: List<OcrTextLine>,
        treeNodes: List<TreeNodeMetrics>,
        maxLines: Int = 60,
    ): List<OcrTextLine> {
        if (ocrLines.isEmpty()) return emptyList()
        val existingTexts = treeNodes.flatMap { node ->
            listOf(node.text, node.desc, node.hint)
        }.map(::normalizeCompareText)
            .filter { it.isNotEmpty() }

        val deduped = mutableListOf<OcrTextLine>()
        val sorted = ocrLines
            .filter { it.text.isNotBlank() }
            .sortedWith(compareBy<OcrTextLine> { it.top / 24 }.thenBy { it.left })

        for (line in sorted) {
            val normalizedLine = normalizeCompareText(line.text)
            if (normalizedLine.isEmpty()) continue
            val coveredByTree = existingTexts.any { treeText ->
                treeText == normalizedLine ||
                    (normalizedLine.length >= 2 && treeText.contains(normalizedLine))
            }
            if (coveredByTree) continue

            val duplicateIndex = deduped.indexOfFirst { existing ->
                sameLine(existing, line)
            }
            if (duplicateIndex >= 0) {
                val prev = deduped[duplicateIndex]
                val prevScore = prev.confidence ?: 0f
                val currScore = line.confidence ?: 0f
                if (currScore > prevScore || line.text.length > prev.text.length) {
                    deduped[duplicateIndex] = line
                }
            } else {
                deduped += line
            }
            if (deduped.size >= maxLines) break
        }
        return deduped
    }

    private fun hasBlindArea(
        nodes: List<TreeNodeMetrics>,
        named: List<TreeNodeMetrics>,
        screenWidth: Int,
        screenHeight: Int,
    ): Boolean {
        if (screenWidth <= 0 || screenHeight <= 0) return false
        val screenArea = screenWidth.toDouble() * screenHeight.toDouble()
        for (node in nodes) {
            if (node.name.isNotBlank() || node.hint.isNotBlank()) continue
            val w = (node.right - node.left).coerceAtLeast(0).toDouble()
            val h = (node.bottom - node.top).coerceAtLeast(0).toDouble()
            if ((w * h) / screenArea < BLIND_AREA_RATIO) continue
            val namedInside = named.count { candidate ->
                val cx = (candidate.left + candidate.right) / 2
                val cy = (candidate.top + candidate.bottom) / 2
                cx in node.left..node.right && cy in node.top..node.bottom
            }
            if (namedInside < NAMED_INSIDE_THRESHOLD) return true
        }
        return false
    }

    private fun sameLine(a: OcrTextLine, b: OcrTextLine): Boolean {
        val na = normalizeCompareText(a.text)
        val nb = normalizeCompareText(b.text)
        val textMatch = na == nb ||
            (na.length >= 3 && nb.length >= 3 && (na.contains(nb) || nb.contains(na)))
        if (!textMatch) return false
        val yDiff = abs(a.centerY - b.centerY)
        val xDiff = abs(a.centerX - b.centerX)
        return yDiff <= 25 && xDiff <= 80
    }

    private fun normalizeCompareText(raw: String): String =
        raw.trim().lowercase().replace(Regex("[\\s\\p{Punct}]+"), "")
}
