package io.github.icexxl.etax.enhance.splash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SplashSkipMatcherTest {
    @Test
    fun matchesSkipTextsAndRejectsBodySentences() {
        assertTrue(SplashSkipMatcher.isSkipText("跳过"))
        assertTrue(SplashSkipMatcher.isSkipText("3s 跳过广告"))
        assertTrue(SplashSkipMatcher.isSkipText("Skip Ad"))
        assertTrue(SplashSkipMatcher.isSkipText("关闭广告 5"))
        assertFalse(SplashSkipMatcher.isSkipText("点击跳过这一步操作指南"))
        assertFalse(SplashSkipMatcher.isSkipText("确认购买"))
    }

    @Test
    fun rejectsOversizedContainersEvenWithSkipText() {
        val smallBtn = SplashSkipMatcher.Candidate(
            key = 1,
            text = "3s 跳过",
            viewId = "com.demo:id/btn_skip",
            left = 860,
            top = 80,
            right = 1040,
            bottom = 160,
        )
        val fullCard = SplashSkipMatcher.Candidate(
            key = 2,
            text = "跳过",
            viewId = "com.demo:id/skip",
            left = 0,
            top = 0,
            right = 900,
            bottom = 800,
        )
        assertNull(SplashSkipMatcher.pickCandidate(listOf(fullCard), 1080, 2400))
        val picked = SplashSkipMatcher.pickCandidate(listOf(fullCard, smallBtn), 1080, 2400)
        assertEquals(1, picked?.key)

        val iconOnly = SplashSkipMatcher.Candidate(
            key = 3,
            text = "",
            viewId = "com.demo:id/tt_splash_skip_btn",
            left = 900,
            top = 90,
            right = 1000,
            bottom = 170,
        )
        assertEquals(3, SplashSkipMatcher.pickCandidate(listOf(iconOnly), 1080, 2400)?.key)
    }
}
