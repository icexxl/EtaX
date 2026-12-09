package io.github.icexxl.etax.enhance.wheel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WheelMathTest {
    @Test
    fun detectsCyclicModulusAndShortestDistance() {
        val visible = listOf("58", "59", "00", "01", "02")
        assertEquals(60, WheelMath.modulus(visible))
        // 59 -> 01 最短距离是 +2，而不是 -58
        assertEquals(2, WheelMath.distance(59, 1, 60))
        // 01 -> 58 最短距离是 -3
        assertEquals(-3, WheelMath.distance(1, 58, 60))
        assertEquals("12时", WheelMath.between("11时", "1时"))
    }

    @Test
    fun matchesCleanedLabelsAndRecognizesWheelGeometry() {
        assertTrue(WheelMath.matches("已选中，09分", "9"))
        assertTrue(WheelMath.matches("北京市", "北京"))
        assertEquals("21", WheelMath.clean("已选中，21"))

        val items = listOf(
            WheelMath.Item("10", 540, 800),
            WheelMath.Item("11", 540, 920, selected = true),
            WheelMath.Item("12", 540, 1040),
            WheelMath.Item("13", 540, 1160),
        )
        assertTrue(WheelMath.looksLikeWheel(items, 420, 660))
        val nonWheelLeftAligned = listOf(
            WheelMath.Item("Item 1", 120, 800),
            WheelMath.Item("Item 2", 120, 920),
            WheelMath.Item("Item 3", 120, 1040),
        )
        assertFalse(WheelMath.looksLikeWheel(nonWheelLeftAligned, 50, 900))
        assertNull(WheelMath.modulus(listOf("10", "11", "12")))
    }

    @Test
    fun wheelStepsCalibratesDirectionAndStopsAtBoundary() {
        val steps = WheelSteps(target = "25", cap = 30, burst = 5)
        val first = steps.next("30", listOf("29", "30", "31"))
        assertTrue(first is WheelSteps.Step.Act)
        val s1 = first as WheelSteps.Step.Act
        assertEquals(false, s1.forward)
        // 如果点击后退后数值反而从 30 涨到 35，则自动反转方向校验并调头
        val second = steps.next("35", listOf("34", "35", "36"))
        assertTrue(second is WheelSteps.Step.Act)
        assertEquals(true, (second as WheelSteps.Step.Act).forward)
        // 到达目标立即 Done
        assertEquals(WheelSteps.Step.Done, steps.next("25"))
    }
}
