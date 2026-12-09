/*
 * Copyright 2026 wangzan101
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.icexxl.etax.enhance.splash

/**
 * 开屏广告「跳过」控件纯逻辑匹配器（尺寸与文案防误点校验，可在 JVM 单测）。
 * Ported & adapted from wangzan101/mika SplashAd.kt (Apache-2.0).
 */
internal object SplashSkipMatcher {
    data class Candidate(
        val key: Int,
        val text: String,
        val viewId: String?,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
    )

    private val SKIP_WORD = "(跳过|跳過|skip)"
    private val COUNT = "(\\d{1,2}(s|秒|sec)?)"
    private val AD_WORD = "(广告|廣告|ads?)"
    private val SKIP_TEXT = Regex("^$COUNT?$SKIP_WORD$AD_WORD?$COUNT?$", RegexOption.IGNORE_CASE)
    private val CLOSE_AD_TEXT = Regex(
        "^$COUNT?(关闭|關閉|close)$AD_WORD$COUNT?$|^$COUNT(关闭|關閉|close)$",
        RegexOption.IGNORE_CASE,
    )
    private val PUNCT = Regex("[\\s|｜/()（）\\[\\]【】<>《》·•:：,，.。>»›-]+")
    private val SKIP_ID = Regex("skip|splash_?close|ad_?close|close_?ad", RegexOption.IGNORE_CASE)

    val SEARCH_TEXTS = listOf("跳过", "skip")
    val EXTRA_TEXTS = listOf("跳過", "关闭广告")
    val COMMON_IDS = listOf(
        "tt_splash_skip_btn",
        "skip",
        "skip_view",
        "skip_btn",
        "btn_skip",
        "tv_skip",
        "splash_skip",
        "ksad_splash_skip_view",
    )

    fun isSkipText(raw: String): Boolean {
        val t = raw.replace(PUNCT, "").lowercase()
        if (t.isEmpty() || t.length > 12) return false
        return SKIP_TEXT.matches(t) || CLOSE_AD_TEXT.matches(t)
    }

    fun isSkipViewId(viewId: String?): Boolean {
        val simple = viewId?.substringAfterLast('/')?.trim().orEmpty()
        if (simple.isEmpty()) return false
        return SKIP_ID.containsMatchIn(simple)
    }

    fun isSmallSkipBounds(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        screenWidth: Int,
        screenHeight: Int,
    ): Boolean {
        if (screenWidth <= 0 || screenHeight <= 0) return false
        val w = right - left
        val h = bottom - top
        if (w <= 0 || h <= 0) return false
        // 不超过半屏宽、八分之一屏高，避免误点大面积广告页容器或正文中带「跳过」的条款卡片
        return w * 2 <= screenWidth && h * 8 <= screenHeight
    }

    fun pickCandidate(
        candidates: List<Candidate>,
        screenWidth: Int,
        screenHeight: Int,
    ): Candidate? {
        return candidates.firstOrNull { candidate ->
            isSmallSkipBounds(
                left = candidate.left,
                top = candidate.top,
                right = candidate.right,
                bottom = candidate.bottom,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
            ) && (
                isSkipText(candidate.text) ||
                    (candidate.text.isBlank() && isSkipViewId(candidate.viewId))
                )
        }
    }
}
