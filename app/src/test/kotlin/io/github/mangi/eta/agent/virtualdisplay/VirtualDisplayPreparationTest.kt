package io.github.mangi.eta.agent.virtualdisplay

import io.github.mangi.eta.agent.tool.AgentLocalTools
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualDisplayPreparationTest {
    @Test
    fun preparingTokensTrackNestedRequestsAndAreIdempotentOnEnd() {
        val token1 = VirtualDisplayController.beginPreparing()
        val token2 = VirtualDisplayController.beginPreparing()
        try {
            assertTrue(VirtualDisplayController.snapshots.value.preparing)
            VirtualDisplayController.endPreparing(token1)
            VirtualDisplayController.endPreparing(token1)
            assertTrue(VirtualDisplayController.snapshots.value.preparing)
        } finally {
            VirtualDisplayController.endPreparing(token1)
            VirtualDisplayController.endPreparing(token2)
        }
        assertFalse(VirtualDisplayController.snapshots.value.preparing)
    }

    @Test
    fun holdsPreparationOnlyForExpectedVirtualDisplayLaunches() {
        assertTrue(
            AgentLocalTools.shouldHoldVirtualDisplayPreparation(
                toolName = "launch_app",
                argumentsJson = """{"package_name":"com.example.app"}""",
                virtualDisplayEnabled = true,
                virtualDisplayActive = false,
            ),
        )
        assertTrue(
            AgentLocalTools.shouldHoldVirtualDisplayPreparation(
                toolName = "launch_app",
                argumentsJson = """{"package_name":"com.example.app","display":"virtual"}""",
                virtualDisplayEnabled = true,
                virtualDisplayActive = false,
            ),
        )
        assertFalse(
            AgentLocalTools.shouldHoldVirtualDisplayPreparation(
                toolName = "launch_app",
                argumentsJson = """{"package_name":"com.example.app","display":"main"}""",
                virtualDisplayEnabled = true,
                virtualDisplayActive = false,
            ),
        )
        assertTrue(
            AgentLocalTools.shouldHoldVirtualDisplayPreparation(
                toolName = "open_uri",
                argumentsJson = """{"uri":"https://example.com"}""",
                virtualDisplayEnabled = true,
                virtualDisplayActive = false,
            ),
        )
        assertTrue(
            AgentLocalTools.shouldHoldVirtualDisplayPreparation(
                toolName = "do_steps",
                argumentsJson = """{"steps":[{"tool":"launch_app","args":{"package_name":"com.example.app"}}]}""",
                virtualDisplayEnabled = true,
                virtualDisplayActive = false,
            ),
        )
        assertFalse(
            AgentLocalTools.shouldHoldVirtualDisplayPreparation(
                toolName = "do_steps",
                argumentsJson = """{"steps":[{"tool":"launch_app","args":{"package_name":"com.example.app","display":"main"}}]}""",
                virtualDisplayEnabled = true,
                virtualDisplayActive = false,
            ),
        )
        assertFalse(
            AgentLocalTools.shouldHoldVirtualDisplayPreparation(
                toolName = "do_steps",
                argumentsJson = """{"steps":[{"tool":"tap","x":10,"y":20}]}""",
                virtualDisplayEnabled = true,
                virtualDisplayActive = false,
            ),
        )
        assertFalse(
            AgentLocalTools.shouldHoldVirtualDisplayPreparation(
                toolName = "observe_screen",
                argumentsJson = "{}",
                virtualDisplayEnabled = true,
                virtualDisplayActive = false,
            ),
        )
        assertFalse(
            AgentLocalTools.shouldHoldVirtualDisplayPreparation(
                toolName = "launch_app",
                argumentsJson = """{"package_name":"com.example.app"}""",
                virtualDisplayEnabled = false,
                virtualDisplayActive = false,
            ),
        )
        assertFalse(
            AgentLocalTools.shouldHoldVirtualDisplayPreparation(
                toolName = "launch_app",
                argumentsJson = """{"package_name":"com.example.app"}""",
                virtualDisplayEnabled = true,
                virtualDisplayActive = true,
            ),
        )
    }
}
