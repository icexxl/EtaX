package io.github.icexxl.etax.enhance.mcp.approval

import io.github.icexxl.etax.enhance.safety.PaymentConfirmationContext
import io.github.mangi.eta.agent.mcp.McpRunTool
import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.model.McpToolDefinition
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class McpApprovalGateTest {
    private val server = McpServerSetting(id = "srv-1", name = "TestServer", url = "https://mcp.mcd.cn", presetId = "mcdonalds")

    @Test
    fun writeApprovalCachesWithinRunWhileDestructiveAndGuardAlwaysRePrompt() {
        val controller = AgentRunController()
        val events = CopyOnWriteArrayList<AgentEvent>()
        val gate = McpApprovalGate(
            runController = controller,
            emitEvent = { events += it },
            isEnabled = { true },
            isUnattended = { false },
            confirmTimeoutMs = 2_000L,
        )
        val writeTool = McpRunTool(
            modelName = "mcp_srv_write",
            server = server.copy(presetId = ""),
            definition = McpToolDefinition("write_item", inputSchemaJson = "{}", readOnlyHint = false),
            bearerToken = null,
        )
        val guardTool = McpRunTool(
            modelName = "mcp_srv_order",
            server = server,
            definition = McpToolDefinition("create_order", inputSchemaJson = "{}", readOnlyHint = false),
            bearerToken = null,
        )

        val executor = Executors.newSingleThreadExecutor()
        try {
            // Approve writeTool first time
            val responder1 = executor.submit {
                while (controller.currentPendingConfirmation() == null) Thread.sleep(10)
                val pending = controller.currentPendingConfirmation()!!
                assertEquals("mcp", pending.category)
                controller.resolveConfirmation(pending.requestId, true)
            }
            assertNull(gate.checkBeforeCall(writeTool, JSONObject().put("title", "abc")))
            responder1.get(2, TimeUnit.SECONDS)

            // Second writeTool call reuses run-scoped approval (only 1 Requested event)
            assertNull(gate.checkBeforeCall(writeTool, JSONObject().put("title", "def")))
            assertEquals(1, events.count { it is AgentEvent.ConfirmationRequested })

            // Guard tool is NEVER cached -> second call also prompts; deny this time
            val responder2 = executor.submit {
                while (controller.currentPendingConfirmation() == null) Thread.sleep(10)
                controller.resolveConfirmation(controller.currentPendingConfirmation()!!.requestId, true)
            }
            assertNull(gate.checkBeforeCall(guardTool, JSONObject()))
            responder2.get(2, TimeUnit.SECONDS)

            val responder3 = executor.submit {
                while (controller.currentPendingConfirmation() == null) Thread.sleep(10)
                controller.resolveConfirmation(controller.currentPendingConfirmation()!!.requestId, false)
            }
            val deniedJson = JSONObject(gate.checkBeforeCall(guardTool, JSONObject())!!)
            responder3.get(2, TimeUnit.SECONDS)
            assertEquals(McpApprovalGate.CODE_USER_DENIED, deniedJson.getString("code"))
            assertEquals(3, events.count { it is AgentEvent.ConfirmationRequested })
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun unattendedContextRejectsImmediatelyWithoutBlockingAndCancelCleansUp() {
        val controller = AgentRunController()
        val events = CopyOnWriteArrayList<AgentEvent>()
        val gate = McpApprovalGate(
            runController = controller,
            emitEvent = { events += it },
            isEnabled = { true },
            confirmTimeoutMs = 5_000L,
        )
        val guardTool = McpRunTool(
            modelName = "mcp_srv_order",
            server = server,
            definition = McpToolDefinition("create_order", inputSchemaJson = "{}", readOnlyHint = false),
            bearerToken = null,
        )

        val rejected = PaymentConfirmationContext.withUnattended(true) {
            gate.checkBeforeCall(guardTool, JSONObject())
        }!!
        assertEquals(McpApprovalGate.CODE_APPROVAL_UNAVAILABLE, JSONObject(rejected).getString("code"))
        assertTrue(events.isEmpty())

        val executor = Executors.newSingleThreadExecutor()
        try {
            executor.submit {
                while (controller.currentPendingConfirmation() == null) Thread.sleep(10)
                controller.cancel()
            }
            try {
                gate.checkBeforeCall(guardTool, JSONObject())
                fail("Expected AgentRunCancelledException")
            } catch (_: AgentRunCancelledException) {
                assertTrue(events.any { it is AgentEvent.ConfirmationResolved && !it.approved })
            }
        } finally {
            executor.shutdownNow()
        }
    }
}
