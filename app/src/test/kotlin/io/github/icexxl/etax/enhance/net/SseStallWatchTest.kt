package io.github.icexxl.etax.enhance.net

import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.readProviderSse
import io.github.mangi.eta.agent.runtime.AgentRunController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class SseStallWatchTest {
    @Test
    fun touchPreventsStallAndCloseCancelsCleanly() {
        var nowNs = 0L
        val stalled = AtomicBoolean(false)
        val watch = SseStallWatch(
            stallTimeoutMs = 100L,
            onStall = { stalled.set(true) },
            nanoTime = { nowNs },
            checkIntervalMs = 20L,
        )
        watch.use {
            nowNs = TimeUnit.MILLISECONDS.toNanos(60)
            watch.touch()
            Thread.sleep(60)
            assertFalse(watch.didStall)
            assertFalse(stalled.get())

            nowNs = TimeUnit.MILLISECONDS.toNanos(120)
            watch.touch()
            Thread.sleep(60)
            assertFalse(watch.didStall)
            assertFalse(stalled.get())
        }
        nowNs = TimeUnit.MILLISECONDS.toNanos(5_000)
        Thread.sleep(60)
        assertFalse(stalled.get())
    }

    @Test
    fun idleWatchTriggersOnStallCallbackOnce() {
        var nowNs = 0L
        val fired = CountDownLatch(1)
        val watch = SseStallWatch(
            stallTimeoutMs = 80L,
            onStall = { fired.countDown() },
            nanoTime = { nowNs },
            checkIntervalMs = 15L,
        )
        watch.use {
            nowNs = TimeUnit.MILLISECONDS.toNanos(90)
            assertTrue("Expected stall callback to fire", fired.await(1, TimeUnit.SECONDS))
            assertTrue(watch.didStall)
        }
    }

    @Test
    fun readProviderSseThrowsRetryableSseStalledWhenStreamStopsSendingLines() {
        val closed = AtomicBoolean(false)
        val closedLatch = CountDownLatch(1)
        val initialBytes = "data: {\"ok\":true}\n\n".toByteArray(Charsets.UTF_8)
        var offset = 0
        val input = object : InputStream() {
            override fun read(): Int {
                val single = ByteArray(1)
                val n = read(single, 0, 1)
                return if (n <= 0) n else (single[0].toInt() and 0xFF)
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (closed.get()) throw IOException("Stream closed")
                if (offset < initialBytes.size) {
                    val count = minOf(len, initialBytes.size - offset)
                    System.arraycopy(initialBytes, offset, b, off, count)
                    offset += count
                    return count
                }
                closedLatch.await(5, TimeUnit.SECONDS)
                if (closed.get()) throw IOException("Stream closed")
                return -1
            }

            override fun close() {
                if (closed.compareAndSet(false, true)) {
                    closedLatch.countDown()
                }
            }
        }

        val events = mutableListOf<String>()
        try {
            readProviderSse(
                stream = input,
                runController = AgentRunController(),
                stallTimeoutMs = 100L,
            ) { _, data ->
                events += data
                true
            }
            fail("Expected AgentModelFailure(SSE_STALLED)")
        } catch (failure: AgentModelFailure) {
            assertEquals("SSE_STALLED", failure.code)
            assertTrue(failure.retryable)
            assertEquals(listOf("{\"ok\":true}"), events)
        }
    }

    @Test
    fun readProviderSseStallsOnEndlessKeepaliveCommentsWithoutDataLines() {
        val closed = AtomicBoolean(false)
        val pingBytes = ": keepalive\n".toByteArray(Charsets.UTF_8)
        var pingPos = pingBytes.size
        val input = object : InputStream() {
            override fun read(): Int {
                val single = ByteArray(1)
                val n = read(single, 0, 1)
                return if (n <= 0) n else (single[0].toInt() and 0xFF)
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (closed.get()) throw IOException("Stream closed")
                if (pingPos >= pingBytes.size) {
                    Thread.sleep(25)
                    if (closed.get()) throw IOException("Stream closed")
                    pingPos = 0
                }
                val count = minOf(len, pingBytes.size - pingPos)
                System.arraycopy(pingBytes, pingPos, b, off, count)
                pingPos += count
                return count
            }

            override fun close() {
                closed.set(true)
            }
        }

        val events = mutableListOf<String>()
        try {
            readProviderSse(
                stream = input,
                runController = AgentRunController(),
                stallTimeoutMs = 100L,
            ) { _, data ->
                events += data
                true
            }
            fail("Expected AgentModelFailure(SSE_STALLED)")
        } catch (failure: AgentModelFailure) {
            assertEquals("SSE_STALLED", failure.code)
            assertTrue(failure.retryable)
            assertTrue(events.isEmpty())
        }
    }
}
