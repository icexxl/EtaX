// Adapted from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache License 2.0.
package io.github.icexxl.etax.channel.vscreen

/** Coalesces bursty signals into a single scheduled scan without postponing an already-queued pass. */
internal class CoalescedScan(
    private val schedule: (Runnable) -> Unit,
    private val cancel: (Runnable) -> Unit,
    private val scan: () -> Unit,
) {
    private val lock = Any()
    private var queued = false
    private var closed = false
    private val work = Runnable {
        synchronized(lock) {
            if (closed) return@Runnable
            queued = false
        }
        scan()
    }

    fun request() = synchronized(lock) {
        if (!closed && !queued) {
            queued = true
            schedule(work)
        }
    }

    fun close() = synchronized(lock) {
        closed = true
        cancel(work)
    }
}
