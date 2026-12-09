package io.github.icexxl.etax.enhance.safety

import io.github.mangi.eta.agent.runtime.AgentRuntimeSession
import io.github.mangi.eta.agent.runtime.archive.recoveryProjection
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AgentRuntimeSessionReplayConfirmationTest {
    @Test
    fun confirmationResolvedStripsRequestedFromReplay() {
        val session = AgentRuntimeSession(runId = "run-1")
        val requested = AgentEvent.ConfirmationRequested(
            requestId = "req-1",
            actionSummary = "tap_element: 确认支付",
            reason = "付款",
            packageName = "com.shop.app",
            nodeText = "确认支付",
        )
        session.emit(requested)

        val firstAttach = mutableListOf<AgentEvent>()
        assertTrue(session.attach(eventSink = { firstAttach += it }, resultSink = {}))
        assertTrue(firstAttach.any { it is AgentEvent.ConfirmationRequested && it.requestId == "req-1" })

        session.emit(AgentEvent.ConfirmationResolved(requestId = "req-1", approved = true))

        val secondAttach = mutableListOf<AgentEvent>()
        assertTrue(session.attach(eventSink = { secondAttach += it }, resultSink = {}))
        assertFalse(secondAttach.any { it is AgentEvent.ConfirmationRequested })
        assertFalse(secondAttach.any { it is AgentEvent.ConfirmationResolved })
    }

    @Test
    fun terminalEventStripsUnresolvedConfirmationFromReplay() {
        val session = AgentRuntimeSession(runId = "run-2")
        session.emit(AgentEvent.ConfirmationRequested("req-stale", "下单", "提交订单"))
        session.emit(AgentEvent.RunFinished(round = 1, contentChars = 5))

        val replayed = mutableListOf<AgentEvent>()
        session.attach(eventSink = { replayed += it }, resultSink = {})
        assertFalse(replayed.any { it is AgentEvent.ConfirmationRequested })
        assertTrue(replayed.any { it is AgentEvent.RunFinished })
    }

    @Test
    fun wireRoundTripAndRecoveryProjectionHandleConfirmationEvents() {
        val req = AgentEvent.ConfirmationRequested("r-9", "支付", "涉及付款", "com.bank", "支付")
        val decodedReq = AgentRuntimeWire.eventFromBundle(AgentRuntimeWire.eventToBundle(req))
        assertEquals(req, decodedReq)

        val res = AgentEvent.ConfirmationResolved("r-9", true)
        val decodedRes = AgentRuntimeWire.eventFromBundle(AgentRuntimeWire.eventToBundle(res))
        assertEquals(res, decodedRes)

        assertNull(req.recoveryProjection())
        assertNull(res.recoveryProjection())
    }
}
