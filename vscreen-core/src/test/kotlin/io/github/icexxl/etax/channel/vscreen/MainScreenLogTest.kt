// Adapted from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache License 2.0.
package io.github.icexxl.etax.channel.vscreen

import io.github.icexxl.etax.channel.vscreen.MainScreenLog.Task
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MainScreenLogTest {
    private fun t(id: Int, display: Int, pkg: String = "p$id", top: String = "A", user: Int = 0, standard: Boolean = true) =
        Task(id, display, pkg, user, top, standard)

    @Test fun baselineScanRecordsNothing() {
        val log = MainScreenLog()
        log.scan(listOf(t(1, 0)), now = 100, record = false)
        log.scan(listOf(t(2, 0), t(1, 0)), now = 200, record = false)
        assertTrue(log.since(0).isEmpty())
        assertEquals(2, log.topTaskId)
    }

    @Test fun newTopTaskIsRecordedWithPreviousDisplay() {
        val log = MainScreenLog()
        log.scan(listOf(t(1, 0), t(5, 0), t(9, 4)), now = 100, record = false)
        log.scan(listOf(t(2, 0, user = 10), t(1, 0), t(5, 0), t(9, 4)), now = 200, record = true)
        log.scan(listOf(t(9, 0), t(2, 0), t(1, 0)), now = 400, record = true)
        val a = log.since(0)
        assertEquals(listOf(2, 9), a.map { it.taskId })
        assertEquals(listOf(MainScreenLog.NEW, 4), a.map { it.from })
        assertEquals(10, a[0].userId)
        assertEquals(0, log.displayOf(9))
    }

    @Test fun newPageInSameTaskSetsSameTaskFlag() {
        val log = MainScreenLog()
        log.scan(listOf(t(1, 0, top = "A")), now = 100, record = false)
        log.scan(listOf(t(1, 0, top = "B")), now = 200, record = true)
        val a = log.since(0)
        assertEquals(1, a.size)
        assertTrue(a[0].sameTask)
        assertEquals(0, a[0].from)
    }
}
