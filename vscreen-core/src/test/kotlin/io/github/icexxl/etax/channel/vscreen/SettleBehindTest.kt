// Adapted from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache License 2.0.
package io.github.icexxl.etax.channel.vscreen

import io.github.icexxl.etax.channel.vscreen.SettleBehind.Plan
import io.github.icexxl.etax.channel.vscreen.SettleBehind.Seen
import org.junit.Assert.assertEquals
import org.junit.Test

class SettleBehindTest {
    private fun behind(id: Int) = Seen(id, onMain = true, visible = false)
    private fun front(id: Int) = Seen(id, onMain = true, visible = true)

    @Test fun allBehindIsKept() {
        assertEquals(
            Plan.Done(setOf(1, 2), emptySet(), emptySet()),
            SettleBehind.plan(setOf(1, 2), listOf(behind(1), behind(2)), 0, null),
        )
    }

    @Test fun visibleDuringTransitionWaitsAndFallsBackOnTimeout() {
        assertEquals(
            Plan.Wait(setOf(1), emptySet()),
            SettleBehind.plan(setOf(1, 2), listOf(front(1), behind(2)), 0, null),
        )
        assertEquals(
            Plan.Wait(emptySet(), emptySet()),
            SettleBehind.plan(setOf(1, 2), listOf(front(1), behind(2)), 300, 300),
        )
        assertEquals(
            Plan.Done(setOf(2), setOf(1), emptySet()),
            SettleBehind.plan(setOf(1, 2), listOf(front(1), behind(2)), SettleBehind.TIMEOUT_MS, 100),
        )
    }

    @Test fun closeOutRechecksUnderLock() {
        assertEquals(
            Plan.Done(setOf(2), setOf(1), emptySet()),
            SettleBehind.closeOut(setOf(1, 2), setOf(1), listOf(front(1), behind(2))),
        )
        assertEquals(
            Plan.Done(setOf(1, 2), emptySet(), emptySet()),
            SettleBehind.closeOut(setOf(1, 2), setOf(1), listOf(behind(1), behind(2))),
        )
    }
}
