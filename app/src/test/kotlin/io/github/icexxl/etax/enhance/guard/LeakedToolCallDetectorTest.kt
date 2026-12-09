package io.github.icexxl.etax.enhance.guard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LeakedToolCallDetectorTest {
    private val tools = setOf("tap", "tap_element", "observe_screen", "launch_app")

    @Test
    fun detectsXmlAndMarkerLeakedToolCalls() {
        assertTrue(LeakedToolCallDetector.detect("""<tool_call>{"name":"tap"}</tool_call>""", tools))
        assertTrue(LeakedToolCallDetector.detect("""<function_calls><invoke name="tap_element"/></function_calls>""", tools))
        assertTrue(LeakedToolCallDetector.detect("""<|tool_calls_begin|>tap(x=10)""", tools))
        assertTrue(LeakedToolCallDetector.detect("""```tool_call
{"name":"launch_app"}
```""", tools))
    }

    @Test
    fun detectsRawOrFencedJsonForAvailableTool() {
        assertTrue(
            LeakedToolCallDetector.detect(
                """```json
{"name": "tap", "arguments": {"x": 100, "y": 200}}
```""",
                tools,
            ),
        )
        assertTrue(
            LeakedToolCallDetector.detect(
                """{"tool": "observe_screen", "args": {"include_screenshot": false}}""",
                tools,
            ),
        )
    }

    @Test
    fun ignoresNormalProseAndUnrelatedJson() {
        assertFalse(LeakedToolCallDetector.detect("已完成支付页面检查，请确认是否继续。", tools))
        assertFalse(
            LeakedToolCallDetector.detect(
                """{"name": "user_profile", "arguments": {"age": 20}}""",
                tools,
            ),
        )
        assertTrue(LeakedToolCallDetector.correctivePrompt(tools).contains("tool_calls"))
    }
}
