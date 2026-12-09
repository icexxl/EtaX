package io.github.icexxl.etax.channel.openclaw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenClawMarkdownExporterTest {

    @Test
    fun `export formats header, reasoning details, tools, attachments and timestamps`() {
        val messages = listOf(
            OpenClawMessage(
                id = "u1",
                conversationId = "agent:jarvis:eta:direct:c1",
                role = OpenClawMessage.Role.USER,
                text = "帮我分析 report.pdf",
                timestamp = 1_700_000_000_000L,
                mediaName = "report.pdf",
            ),
            OpenClawMessage(
                id = "a1",
                conversationId = "agent:jarvis:eta:direct:c1",
                role = OpenClawMessage.Role.ASSISTANT,
                text = "已经为你总结核心结论。",
                timestamp = 1_700_000_060_000L,
                reasoning = "先读取 PDF 页眉再整理摘要",
                tools = listOf(OpenClawToolStep("read_pdf", "3 页", 1_700_000_030_000L)),
            ),
            OpenClawMessage(
                id = "live",
                conversationId = "agent:jarvis:eta:direct:c1",
                role = OpenClawMessage.Role.ASSISTANT,
                text = "streaming chunk",
                timestamp = 1_700_000_090_000L,
                streaming = true,
            ),
        )

        val md = OpenClawMarkdownExporter.export("Jarvis", "主会话", messages)

        assertTrue(md.startsWith("# Jarvis · 主会话\n"))
        assertTrue(md.contains("## 用户 · "))
        assertTrue(md.contains("_附件：report.pdf_"))
        assertTrue(md.contains("帮我分析 report.pdf"))
        assertTrue(md.contains("## Jarvis · "))
        assertTrue(md.contains("<details>\n<summary>思考过程</summary>\n\n先读取 PDF 页眉再整理摘要\n\n</details>"))
        assertTrue(md.contains("> - **read_pdf**: 3 页"))
        assertTrue(md.contains("已经为你总结核心结论。"))
        assertFalse(md.contains("streaming chunk"))
    }

    @Test
    fun `defaultFileName strips unsafe characters and matches pattern`() {
        val name = OpenClawMarkdownExporter.defaultFileName(
            agentName = "Jarvis",
            sessionLabel = "项目:总结/2026*?",
            nowMillis = 1_700_000_000_000L,
        )
        assertTrue(name.startsWith("OpenClaw-项目总结2026-"))
        assertTrue(name.endsWith(".md"))
        assertFalse(name.contains(':'))
        assertFalse(name.contains('*'))
    }
}
