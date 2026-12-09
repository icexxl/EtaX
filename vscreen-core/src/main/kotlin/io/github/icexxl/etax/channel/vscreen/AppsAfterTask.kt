// Adapted from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache License 2.0.
package io.github.icexxl.etax.channel.vscreen

/**
 * Policy deciding whether virtual display tasks should be kept behind the main recents stack
 * or closed when finishing the virtual display session.
 */
internal object AppsAfterTask {
    enum class Why(val wire: String) {
        Marked("marked"),
        Playing("playing"),
        PlaybackUnknown("playback_unknown"),
        Default("default"),
        Own("own"),
        NotApp("not_app"),
        MoveUnsupported("move_not_supported"),
        StillInFront("still_in_front"),
    }

    data class Task(
        val id: Int,
        val keys: List<String>,
        val standard: Boolean,
        val own: Boolean,
        val playing: Boolean?,
        val muted: Boolean = false,
    )

    data class Fate(val task: Task, val keep: Boolean, val why: Why) {
        val key: String get() = task.keys.firstOrNull().orEmpty()
    }

    fun keyOf(packageName: String, userId: Int, myUser: Int): String =
        AppAudioKey.of(packageName, userId.takeIf { it != myUser && it >= 0 })

    fun normalize(keys: Array<String>?, myUser: Int): Set<String> = keys.orEmpty().mapNotNull { k ->
        AppAudioKey.parse(k)?.let { (pkg, user) -> AppAudioKey.of(pkg, user?.takeIf { it != myUser }) }
    }.toSet()

    fun decide(tasks: List<Task>, keep: Set<String>, close: Set<String>): List<Fate> = tasks.map { t ->
        when {
            t.own -> Fate(t, false, Why.Own)
            !t.standard -> Fate(t, false, Why.NotApp)
            t.keys.any { it in close } -> Fate(t, false, Why.Marked)
            t.keys.any { it in keep } -> Fate(t, true, Why.Marked)
            t.playing == true -> Fate(t, false, Why.Playing)
            t.playing == null && t.muted -> Fate(t, false, Why.PlaybackUnknown)
            else -> Fate(t, true, Why.Default)
        }
    }

    fun recheck(fate: Fate, playingNow: Boolean?): Fate =
        if (fate.keep && fate.why != Why.Marked && playingNow == true) fate.copy(keep = false, why = Why.Playing) else fate

    fun playingUids(dumpsys: String): Set<Int>? {
        if (!dumpsys.contains(PLAYBACK_SECTION)) return null
        return dumpsys.lineSequence()
            .filter { "AudioPlaybackConfiguration" in it }
            .mapNotNull { PLAYER.find(it) }
            .filter { it.groupValues[2] == "started" }
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .filter { it >= 0 }
            .toSet()
    }

    fun closedEntry(f: Fate): String = "${f.key}:${f.why.wire}"

    const val KEY_KEPT = "kept"
    const val KEY_CLOSED = "closed"
    const val KEY_NOTE = "note"

    const val NOTE_MOVE_UNSUPPORTED = "move not supported"
    const val NOTE_PLAYBACK_UNKNOWN = "playback unknown"
    const val NOTE_STILL_IN_FRONT = "still visible on main, closed"
    const val NOTE_LEFT_HIDDEN = "left hidden on main"
    const val NOTE_SETTLE_UNKNOWN = "behind check unavailable"

    const val PLAYER_STATE_STARTED = 2
    private const val PLAYBACK_SECTION = "PlaybackActivityMonitor"
    private val PLAYER = Regex("""u/pid:(-?\d+)/-?\d+\s+state:(\w+)""")
}

/** Tracks a backgrounded task kept behind main display until user brings it foreground themselves. */
internal data class KeptTask(val key: String, val keptAt: Long) {
    fun userTookOver(lastActiveTime: Long?): Boolean = lastActiveTime != null && lastActiveTime > keptAt
}
