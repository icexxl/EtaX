package io.github.icexxl.etax.enhance.pace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class GesturePacingTest {
    @Test
    fun instantProducesLinearZeroDelayStroke() {
        val stroke = GesturePacing.Instant.stroke(
            path = listOf(100.0 to 200.0, 100.0 to 1000.0),
            durationMs = 500L,
            bow = true,
        )
        assertEquals(2, stroke.points.size)
        assertEquals(0L, stroke.points.first().t)
        assertEquals(500L, stroke.points.last().t)
        assertEquals(0L, GesturePacing.Instant.approach())
        assertEquals(150 to 250, GesturePacing.Instant.within(100, 200, 200, 300))
    }

    @Test
    fun humanStrokeGeneratesMonotonicTimesAndBoundedCurvePoints() {
        val pacing = GesturePacing.human(Random(42))
        val stroke = pacing.stroke(
            path = listOf(500.0 to 1800.0, 500.0 to 400.0),
            durationMs = 450L,
            bow = true,
            bounds = 1080 to 2400,
        )
        assertTrue(stroke.points.size in 10..60)
        assertEquals(0L, stroke.points.first().t)
        val times = stroke.toCumulativeTimesMs()
        for (i in 1 until times.size) {
            assertTrue("timestamps must be monotonic", times[i] >= times[i - 1])
        }
        assertTrue(stroke.points.all { it.x in 0.0..1079.0 && it.y in 0.0..2399.0 })

        repeat(20) {
            val (px, py) = pacing.within(100, 200, 300, 400)
            assertTrue(px in 100..299 && py in 200..399)
        }
    }

    @Test
    fun operationPaceUpgradesOnCarefulTier() {
        assertEquals(OperationPace.STANDARD, OperationPace.FAST.upgradeForCarefulTarget())
        assertEquals(OperationPace.HUMAN, OperationPace.STANDARD.upgradeForCarefulTarget())
        assertEquals(OperationPace.HUMAN, OperationPace.HUMAN.upgradeForCarefulTarget())
    }
}
