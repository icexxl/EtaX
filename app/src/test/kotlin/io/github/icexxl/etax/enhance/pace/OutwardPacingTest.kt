package io.github.icexxl.etax.enhance.pace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class OutwardPacingTest {
    @Test
    fun outwardPacingTracksPerSiteGapsAndInterruptsCleanly() {
        val pacing = OutwardPacing.human(Random(7))
        assertEquals(0L, pacing.waitBefore("com.tencent.mm", 1_000L))
        pacing.noteDone("com.tencent.mm", 1_000L)

        val waitSameApp = pacing.waitBefore("com.tencent.mm", 2_000L)
        assertTrue(waitSameApp > 0L)
        assertEquals(0L, pacing.waitBefore("com.eg.android.AlipayGphone", 2_000L))

        var interrupted = true
        assertFalse(
            pacing.awaitGap(
                site = "com.tencent.mm",
                nowMs = { 2_000L },
                sleep = {},
                interrupted = { interrupted },
            ),
        )
        assertEquals("zhipin.com", OutwardPacing.siteOf("https://www.zhipin.com/jobs", isWeb = true))
    }
}
