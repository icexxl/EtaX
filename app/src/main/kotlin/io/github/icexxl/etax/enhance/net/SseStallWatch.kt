/*
 * Copyright 2026 wangzan101
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.icexxl.etax.enhance.net

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Watchdog that cancels/closes a stalled SSE stream if no line or frame arrives within
 * [stallTimeoutMs], even if the underlying TCP socket remains open without closing.
 *
 * Ported & adapted from wangzan101/mika SseStallWatch.kt (Apache-2.0).
 */
internal class SseStallWatch(
    private val stallTimeoutMs: Long,
    private val onStall: () -> Unit,
    private val nanoTime: () -> Long = System::nanoTime,
    checkIntervalMs: Long = (stallTimeoutMs / 4L).coerceIn(50L, 1_000L),
) : AutoCloseable {
    private val lastActivityNs = AtomicLong(nanoTime())
    private val stalledFlag = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val timeoutNs = TimeUnit.MILLISECONDS.toNanos(stallTimeoutMs.coerceAtLeast(1L))
    @Volatile
    private var future: ScheduledFuture<*>? = null

    init {
        future = scheduler.scheduleWithFixedDelay(
            {
                if (closed.get() || stalledFlag.get()) {
                    future?.cancel(false)
                    return@scheduleWithFixedDelay
                }
                val idleNs = nanoTime() - lastActivityNs.get()
                if (idleNs >= timeoutNs && stalledFlag.compareAndSet(false, true)) {
                    future?.cancel(false)
                    runCatching(onStall)
                }
            },
            checkIntervalMs,
            checkIntervalMs,
            TimeUnit.MILLISECONDS,
        )
    }

    val didStall: Boolean
        get() = stalledFlag.get()

    fun touch() {
        lastActivityNs.set(nanoTime())
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            future?.cancel(false)
        }
    }

    companion object {
        private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "etax-sse-stall-watch").apply { isDaemon = true }
        }
    }
}
