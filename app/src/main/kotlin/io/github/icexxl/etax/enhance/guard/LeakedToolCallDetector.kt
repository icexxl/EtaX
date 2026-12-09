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

/**
 * Detects pseudo / leaked tool calls emitted as plain assistant text when structured `toolCalls`
 * is empty (e.g. `<tool_call>`, `<function_calls>`, `<invoke name=`, or raw tool JSON payloads)
 * and builds a bounded corrective retry prompt.
 *
 * Ported & adapted from wangzan101/mika LeakedToolCall.kt (Apache-2.0).
 */
internal object LeakedToolCallDetector {
    const val MAX_CORRECTIONS = 2

    fun detect(
        assistantText: String,
        availableToolNames: Set<String> = emptySet(),
    ): Boolean {
        val text = assistantText.trim()
        if (text.isEmpty()) return false
        if (TAG_REGEX.containsMatchIn(text)) return true

        val jsonCandidate = extractTopLevelJsonCandidate(text)
        if (jsonCandidate != null) {
            val obj = runCatching { JSONObject(jsonCandidate) }.getOrNull()
            if (obj != null) {
                val toolName = obj.optString("name").ifBlank { obj.optString("tool") }.trim()
                val hasArgs = obj.has("arguments") || obj.has("args") || obj.has("parameters")
                if (toolName.isNotEmpty() && hasArgs) {
                    if (availableToolNames.isEmpty() || toolName in availableToolNames) {
                        return true
                    }
                }
            }
        }
        return false
    }

    fun correctivePrompt(availableToolNames: Set<String> = emptySet()): String {
        val sample = availableToolNames.take(6).joinToString(", ")
        val hint = if (sample.isNotEmpty()) "（当前可用工具示例：$sample）" else ""
        return "你刚才把工具调用写成了纯文本标记或 JSON，系统不会执行纯文本中的工具调用$hint。" +
            "如确实需要操作，请通过正式的结构化 tool_calls 发起调用；若已得出答案，请直接向用户说明结果。"
    }

    private fun extractTopLevelJsonCandidate(text: String): String? {
        val unfenced = FENCED_JSON_REGEX.find(text)?.groupValues?.getOrNull(1)?.trim() ?: text
        val start = unfenced.indexOf('{')
        val end = unfenced.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        // Only trigger if most of the message or a standalone block looks like a JSON tool call.
        val prefix = unfenced.substring(0, start).trim()
        if (prefix.length > 80) return null
        return unfenced.substring(start, end + 1)
    }

    private val TAG_REGEX = Regex(
        pattern = """<\s*(tool_call|function_calls|function_call|invoke)\b|<\|tool_call(?:s)?_begin\|>|<｜tool▁call▁begin｜>|```tool_call\b""",
        option = RegexOption.IGNORE_CASE,
    )

    private val FENCED_JSON_REGEX = Regex(
        pattern = """```(?:json)?\s*\n(\{[\s\S]*?\})\s*\n```""",
        option = RegexOption.IGNORE_CASE,
    )
}
