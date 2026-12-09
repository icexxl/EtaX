package io.github.icexxl.etax.channel.openclaw

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 将 OpenClaw 会话消息流导出为自持的 Markdown 文档（纯 Kotlin，无 Android 依赖）。 */
object OpenClawMarkdownExporter {

    fun export(
        agentName: String,
        sessionLabel: String,
        messages: List<OpenClawMessage>,
    ): String {
        val cleanAgent = agentName.trim().ifBlank { "OpenClaw" }
        val cleanSession = sessionLabel.trim()
        val heading = if (cleanSession.isNotEmpty() && cleanSession != cleanAgent) {
            "$cleanAgent · $cleanSession"
        } else {
            cleanAgent
        }
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val blocks = messages.mapNotNull { message ->
            if (message.streaming) return@mapNotNull null
            val roleTitle = when (message.role) {
                OpenClawMessage.Role.USER -> "用户"
                OpenClawMessage.Role.ASSISTANT -> cleanAgent
                OpenClawMessage.Role.SYSTEM -> "系统"
            }
            val sections = buildList {
                val ts = if (message.timestamp > 0L) formatter.format(Date(message.timestamp)) else ""
                val headerLine = if (ts.isNotEmpty()) "## $roleTitle · $ts" else "## $roleTitle"
                add(headerLine)
                message.reasoning?.trim()?.takeIf { it.isNotEmpty() }?.let { reasoning ->
                    add("<details>\n<summary>思考过程</summary>\n\n$reasoning\n\n</details>")
                }
                if (message.tools.isNotEmpty()) {
                    val toolLines = message.tools.joinToString("\n") { step ->
                        val summary = step.summary.trim()
                        if (summary.isNotEmpty()) "> - **${step.name}**: $summary" else "> - **${step.name}**"
                    }
                    add(toolLines)
                }
                val fileLabel = message.mediaName?.takeIf { it.isNotBlank() }
                    ?: message.mediaUrl?.takeIf { it.isNotBlank() }?.let { OpenClawMedia.displayName(it, null) }
                if (fileLabel != null) {
                    add("_附件：${fileLabel}_")
                }
                message.text.trim().takeIf { it.isNotEmpty() }?.let(::add)
            }
            if (sections.size <= 1) return@mapNotNull null
            sections.joinToString("\n\n")
        }
        return buildString {
            append("# ").append(heading.replace('\n', ' ')).append('\n')
            blocks.forEach { block ->
                append('\n').append(block).append('\n')
            }
        }
    }

    fun defaultFileName(
        agentName: String,
        sessionLabel: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): String {
        val rawTitle = sessionLabel.trim().ifBlank { agentName.trim() }.ifBlank { "会话" }
        val sanitized = rawTitle
            .replace(WHITESPACE_RUNS, " ")
            .replace(FILENAME_UNSAFE_CHARS, "")
            .trim()
            .take(MAX_FILENAME_TITLE_CHARS)
            .trim()
            .ifBlank { "会话" }
        val timestamp = SimpleDateFormat(FILENAME_TIMESTAMP_PATTERN, Locale.US).format(Date(nowMillis))
        return "OpenClaw-$sanitized-$timestamp.md"
    }

    private val FILENAME_UNSAFE_CHARS = Regex("[\\\\/:*?\"<>|\\p{C}]")
    private val WHITESPACE_RUNS = Regex("\\s+")
    private const val MAX_FILENAME_TITLE_CHARS = 40
    private const val FILENAME_TIMESTAMP_PATTERN = "yyyyMMdd-HHmm"
}
