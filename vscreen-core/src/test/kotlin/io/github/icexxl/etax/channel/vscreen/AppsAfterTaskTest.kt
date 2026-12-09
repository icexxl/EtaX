// Adapted from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache License 2.0.
package io.github.icexxl.etax.channel.vscreen

import io.github.icexxl.etax.channel.vscreen.AppsAfterTask.Why
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppsAfterTaskTest {
    private val me = 0

    private fun task(id: Int, key: String, playing: Boolean? = false, standard: Boolean = true, own: Boolean = false) =
        AppsAfterTask.Task(id, listOf(key), standard, own, playing)

    private fun fates(vararg t: AppsAfterTask.Task, keep: Set<String> = emptySet(), close: Set<String> = emptySet()) =
        AppsAfterTask.decide(t.toList(), keep, close).associate { it.task.id to (it.keep to it.why) }

    @Test fun keepsQuietAppsAndClosesPlayingOnesByDefault() {
        val f = fates(task(1, "a.quiet"), task(2, "a.music", playing = true))
        assertEquals(true to Why.Default, f[1])
        assertEquals(false to Why.Playing, f[2])
    }

    @Test fun unknownPlaybackKeepsUnlessMuted() {
        assertEquals(true to Why.Default, fates(task(1, "a.app", playing = null))[1])
        val muted = AppsAfterTask.Task(2, listOf("a.music"), standard = true, own = false, playing = null, muted = true)
        assertEquals(false to Why.PlaybackUnknown, fates(muted)[2])
        assertEquals(true to Why.Marked, fates(muted, keep = setOf("a.music"))[2])
        assertEquals(true to Why.Default, fates(muted.copy(playing = false))[2])
    }

    @Test fun marksOverrideDefaultAndOwnPagesAlwaysClose() {
        val f = fates(
            task(1, "a.music", playing = true),
            task(2, "a.login"),
            task(3, "io.github.icexxl.etax", own = true),
            task(4, "a.home", standard = false),
            keep = setOf("a.music", "io.github.icexxl.etax", "a.home"),
            close = setOf("a.login"),
        )
        assertEquals(true to Why.Marked, f[1])
        assertEquals(false to Why.Marked, f[2])
        assertEquals(false to Why.Own, f[3])
        assertEquals(false to Why.NotApp, f[4])
    }

    @Test fun keysUseMuteLedgerSpelling() {
        assertEquals("a.chat", AppsAfterTask.keyOf("a.chat", me, me))
        assertEquals("a.chat@10", AppsAfterTask.keyOf("a.chat", 10, me))
        assertEquals(setOf("a.chat", "a.chat@10"), AppsAfterTask.normalize(arrayOf("a.chat@0", "a.chat@10", "bad key!"), me))
        assertEquals(emptySet<String>(), AppsAfterTask.normalize(null, me))
    }

    @Test fun readsStartedPlayersFromAudioDump() {
        val dump = """
            PlaybackActivityMonitor dump time: 10:00:00.000
              AudioPlaybackConfiguration piid:15 deviceId:2 type:android.media.AudioTrack u/pid:10123/4567 state:started attr:AudioAttributes
              AudioPlaybackConfiguration piid:23 deviceIds:[2] type:android.media.MediaPlayer u/pid:1010200/890 state:paused attr:AudioAttributes
              AudioPlaybackConfiguration piid:31 deviceId:0 type:android.media.SoundPool u/pid:1010201/891 state:started attr:AudioAttributes
        """.trimIndent()
        assertEquals(setOf(10123, 1010201), AppsAfterTask.playingUids(dump))
        assertEquals(emptySet<Int>(), AppsAfterTask.playingUids("PlaybackActivityMonitor dump time: x\n  players:\n"))
        assertNull(AppsAfterTask.playingUids("Can't find service: audio"))
    }

    @Test fun keptTaskTheUserBroughtForwardSinceIsTheUsers() {
        val k = KeptTask("a", keptAt = 1_000)
        assertEquals(true, k.userTookOver(1_500))
        assertEquals(false, k.userTookOver(900))
        assertEquals(false, k.userTookOver(null))
    }
}
