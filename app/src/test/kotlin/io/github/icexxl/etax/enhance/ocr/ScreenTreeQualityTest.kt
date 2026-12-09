package io.github.icexxl.etax.enhance.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTreeQualityTest {
    @Test
    fun protectedWindowAlwaysReturnsProtected() {
        val check = ScreenTreeQuality.assess(
            nodes = emptyList(),
            screenWidth = 1080,
            screenHeight = 2400,
            isProtected = true,
        )
        assertEquals(TreeQuality.PROTECTED, check.quality)
    }

    @Test
    fun emptyNodesReturnsUnusable() {
        val check = ScreenTreeQuality.assess(
            nodes = emptyList(),
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertEquals(TreeQuality.UNUSABLE, check.quality)
        assertTrue(check.needsOcr)
    }

    @Test
    fun mostlyUnlabeledControlsArePartialOrUnusable() {
        val nodes = listOf(
            TreeNodeMetrics("OK", "", "", clickable = true, editable = false, 0, 0, 100, 100),
            TreeNodeMetrics("", "", "", clickable = true, editable = false, 0, 120, 100, 220),
            TreeNodeMetrics("", "", "", clickable = true, editable = false, 0, 240, 100, 340),
            TreeNodeMetrics("", "", "", clickable = true, editable = false, 0, 360, 100, 460),
        )
        val check = ScreenTreeQuality.assess(nodes, 1080, 2400)
        assertEquals(TreeQuality.PARTIAL, check.quality)
    }

    @Test
    fun blindAreaTriggersUncertainAndOcrRefines() {
        val nodes = listOf(
            TreeNodeMetrics("Back", "", "", clickable = true, editable = false, 0, 0, 120, 120),
            TreeNodeMetrics("Title", "", "", clickable = false, editable = false, 200, 20, 500, 100),
            TreeNodeMetrics("", "", "", clickable = true, editable = false, 0, 200, 1080, 2200),
        )
        val initial = ScreenTreeQuality.assess(nodes, 1080, 2400)
        assertNull(initial.quality)
        assertTrue(initial.needsOcr)

        val fewLines = listOf(
            OcrTextLine("Line 1", 100, 300, 300, 350),
            OcrTextLine("Line 2", 100, 400, 300, 450),
        )
        assertEquals(TreeQuality.ADEQUATE, ScreenTreeQuality.refineWithOcr(initial, fewLines).quality)

        val manyLines = fewLines + OcrTextLine("Line 3", 100, 500, 300, 550)
        assertEquals(TreeQuality.PARTIAL, ScreenTreeQuality.refineWithOcr(initial, manyLines).quality)
    }

    @Test
    fun deduplicatesTreeAndDuplicateChineseLatinOcrLines() {
        val tree = listOf(
            TreeNodeMetrics("首页", "", "", clickable = true, editable = false, 10, 2000, 200, 2100),
        )
        val ocr = listOf(
            OcrTextLine("首页", 20, 900, 180, 940, confidence = 0.9f),
            OcrTextLine("立即抢购", 100, 400, 300, 450, confidence = 0.85f),
            OcrTextLine("立即抢购", 105, 402, 298, 448, confidence = 0.6f),
            OcrTextLine("Pay $9.9", 100, 600, 260, 650, confidence = 0.95f),
        )
        val filtered = ScreenTreeQuality.filterAndDeduplicateOcrLines(ocr, tree)
        assertEquals(listOf("立即抢购", "Pay $9.9"), filtered.map { it.text })
    }
}
