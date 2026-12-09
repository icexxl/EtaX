/*
 * Copyright 2026 wangzan101
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.icexxl.etax.enhance.usage

import io.github.mangi.eta.core.AndroidAgentLogger

/**
 * Lightweight monotonic phase timer for GUI steps and observations.
 * Ported & adapted from wangzan101/mika StepTimer.kt (Apache-2.0).
 */
internal class StepTimer private constructor(
    private val operation: String,
    private val nanoTime: () -> Long,
) {
    private val startedNs = nanoTime()
    private var lastNs = startedNs
    private val phases = ArrayList<Pair<String, Long>>(4)

    fun mark(phase: String) {
        val now = nanoTime()
        val elapsedMs = ((now - lastNs) / 1_000_000L).coerceAtLeast(0L)
        phases += phase to elapsedMs
        lastNs = now
    }

    fun finish(): Long {
        val totalMs = ((nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
        UsageLedgerStore.recordStepTiming(operation, totalMs)
        AndroidAgentLogger.debug {
            val detail = phases.joinToString(",") { (k, v) -> "$k=${v}ms" }
            if (detail.isEmpty()) {
                "StepTimer[$operation] total=${totalMs}ms"
            } else {
                "StepTimer[$operation] total=${totalMs}ms ($detail)"
            }
        }
        return totalMs
    }

    companion object {
        fun start(
            operation: String,
            nanoTime: () -> Long = System::nanoTime,
        ): StepTimer = StepTimer(operation, nanoTime)
    }
}
