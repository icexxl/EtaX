package io.github.icexxl.etax.enhance.safety

import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.agent.runtime.AgentRunController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class AgentRunControllerConfirmationTest {
    @Test
    fun approveAndDenyResolveMatchingRequestOnly() {
        val controller = AgentRunController()
        val pending = AgentRunController.PendingConfirmation(
            requestId = "req-1",
            actionSummary = "tap_element: 确认支付",
            reason = "涉及付款",
            packageName = "com.shop.app",
        )
        val started = CountDownLatch(1)
        val done = CountDownLatch(1)
        val outcome = AtomicBoolean(false)

        Thread {
            started.countDown()
            outcome.set(controller.awaitConfirmation(pending, timeoutMs = 5_000L))
            done.countDown()
        }.start()

        assertTrue(started.await(2, TimeUnit.SECONDS))
        Thread.sleep(30)
        assertNotNull(controller.currentPendingConfirmation())
        assertFalse(controller.resolveConfirmation("wrong-id", true))
        assertTrue(controller.resolveConfirmation("req-1", true))
        assertTrue(done.await(2, TimeUnit.SECONDS))
        assertTrue(outcome.get())
        assertNull(controller.currentPendingConfirmation())
    }

    @Test
    fun denyReturnsFalseAndTimeoutReturnsFalse() {
        val controller = AgentRunController()
        val deniedPending = AgentRunController.PendingConfirmation("req-2", "转账", "资金转账")
        val done = CountDownLatch(1)
        val outcome = AtomicBoolean(true)

        Thread {
            outcome.set(controller.awaitConfirmation(deniedPending, timeoutMs = 5_000L))
            done.countDown()
        }.start()

        while (controller.currentPendingConfirmation() == null) Thread.sleep(10)
        assertTrue(controller.resolveConfirmation("req-2", false))
        assertTrue(done.await(2, TimeUnit.SECONDS))
        assertFalse(outcome.get())

        val timedOut = controller.awaitConfirmation(
            AgentRunController.PendingConfirmation("req-timeout", "提交订单", "下单"),
            timeoutMs = 40L,
        )
        assertFalse(timedOut)
        assertNull(controller.currentPendingConfirmation())
    }

    @Test
    fun cancelWakesBlockedConfirmationWaiterWithCancelledException() {
        val controller = AgentRunController()
        val caught = AtomicReference<Throwable?>()
        val done = CountDownLatch(1)

        Thread {
            try {
                controller.awaitConfirmation(
                    AgentRunController.PendingConfirmation("req-cancel", "确认付款", "付款"),
                    timeoutMs = 10_000L,
                )
            } catch (t: Throwable) {
                caught.set(t)
            } finally {
                done.countDown()
            }
        }.start()

        while (controller.currentPendingConfirmation() == null) Thread.sleep(10)
        controller.cancel()
        assertTrue(done.await(2, TimeUnit.SECONDS))
        assertEquals(AgentRunCancelledException::class.java, caught.get()?.javaClass)
        assertNull(controller.currentPendingConfirmation())
    }
}
