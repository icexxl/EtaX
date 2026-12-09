// Adapted from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache License 2.0.
package io.github.icexxl.etax.enhance.vscreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MainScreenSpillPolicyTest {
    private val since = 10_000L
    private val window = 6_000L
    private val launchers = setOf("com.home")
    private val excluded = launchers + "io.github.icexxl.etax" + "com.android.systemui"

    private fun arrival(
        task: Int = 7,
        pkg: String? = "com.chat",
        at: Long = since + 500,
        from: Int = MainScreenSpillPolicy.NEW,
        sameTask: Boolean = false,
        standard: Boolean = true,
        now: Int = MainScreenSpillPolicy.MAIN,
        user: Int = 0,
    ) = MainScreenSpillPolicy.Arrival(task, pkg, user, at, from, sameTask, standard, now)

    @Test fun pullsBackUnexpectedNewMainTask() {
        val v = MainScreenSpillPolicy.decide(listOf(arrival()), since, window, topBefore = 3, excluded = excluded, homePackages = launchers)
        assertEquals(listOf(MainScreenSpillPolicy.PullBack(arrival())), v)
    }

    @Test fun ignoresTasksFromOtherDisplayOrHomeNav() {
        assertTrue(
            MainScreenSpillPolicy.decide(listOf(arrival(from = 5)), since, window, 3, excluded, launchers).isEmpty(),
        )
        val homeTap = arrival(task = 2, pkg = "com.home", at = since + 200, from = MainScreenSpillPolicy.MAIN)
        val opened = arrival(at = since + 900)
        assertTrue(
            MainScreenSpillPolicy.decide(listOf(homeTap, opened), since, window, 3, excluded, launchers).isEmpty(),
        )
    }

    @Test fun detectsInUseSameTaskAndSkipsExcludedPackages() {
        val same = arrival(task = 3, sameTask = true, from = MainScreenSpillPolicy.MAIN)
        assertEquals(
            listOf(MainScreenSpillPolicy.InUse(same)),
            MainScreenSpillPolicy.decide(listOf(same), since, window, 3, excluded, launchers),
        )
        assertTrue(
            MainScreenSpillPolicy.decide(listOf(arrival(pkg = "io.github.icexxl.etax")), since, window, 3, excluded, launchers).isEmpty(),
        )
    }

    @Test fun parsesLastStarterFromDumpsysAndDistinguishesLauncher() {
        val dump = """
            mLastStarter:
              mStartActivity:
              packageName=com.target processName=com.target
              launchedFromUid=10010 launchedFromPackage=com.home userId=0
        """.trimIndent()
        val parsed = MainScreenSpillPolicy.lastStart(dump)
        assertEquals("com.target", parsed?.packageName)
        assertEquals("com.home", parsed?.launchedFrom)
        assertTrue(MainScreenSpillPolicy.userLaunched("com.target", parsed, launchers))
        assertFalse(MainScreenSpillPolicy.userLaunched("com.other", parsed, launchers))
        assertNull(MainScreenSpillPolicy.lastStart("unrelated output"))
    }

    @Test fun authenticatorWithoutLauncherNeedsUser() {
        val auth = setOf("com.example.auth", "com.example.mail")
        assertTrue(MainScreenSpillPolicy.authenticatorUi("com.example.auth", auth, hasLauncher = false))
        assertFalse(MainScreenSpillPolicy.authenticatorUi("com.example.mail", auth, hasLauncher = true))
    }
}
