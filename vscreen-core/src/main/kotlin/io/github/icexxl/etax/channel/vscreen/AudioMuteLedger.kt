// Adapted from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache License 2.0.
package io.github.icexxl.etax.channel.vscreen

import java.io.File

/**
 * Tracks packages muted with `PLAY_AUDIO deny` by the shell virtual display service along with
 * their original AppOps mode so a crashed/restarted daemon cleanly restores audio on startup.
 */
internal class AudioMuteLedger(private val file: File?) {
    private val modes = LinkedHashMap<String, String>()

    init {
        val text = runCatching { file?.takeIf { it.isFile }?.readText() }.getOrNull().orEmpty()
        modes.putAll(parse(text))
    }

    fun contains(packageName: String): Boolean = packageName in modes
    operator fun get(packageName: String): String? = modes[packageName]
    fun packages(): List<String> = modes.keys.toList()

    fun put(packageName: String, mode: String) {
        modes[packageName] = mode
        save()
    }

    fun remove(packageName: String) {
        if (modes.remove(packageName) != null) save()
    }

    /** Restores each recorded entry via [write], keeping entries that failed so they can retry later. */
    fun restoreAll(write: (packageName: String, mode: String) -> Boolean): Boolean {
        packages().forEach { pkg ->
            if (write(pkg, restoreMode(modes.getValue(pkg)))) remove(pkg)
        }
        return modes.isEmpty()
    }

    private fun save() {
        val f = file ?: return
        runCatching {
            if (modes.isEmpty()) {
                f.delete()
            } else {
                f.parentFile?.mkdirs()
                val tmp = File(f.parentFile, "${f.name}.tmp")
                tmp.writeText(format(modes), Charsets.UTF_8)
                if (!tmp.renameTo(f)) {
                    f.delete()
                    if (!tmp.renameTo(f)) {
                        f.writeText(format(modes), Charsets.UTF_8)
                        tmp.delete()
                    }
                }
            }
        }
    }

    companion object {
        private val LINE = Regex("""([A-Za-z0-9_.]+(?:@[0-9]+)?) ([a-z_]+)""")

        /**
         * Write `deny` rather than `ignore`: `ignore` suppresses volume but allows the app to remain
         * in playback state and steal foreground audio focus; `deny` keeps background audio silent
         * without interrupting music on the main display.
         */
        const val MUTED_MODE = "deny"

        /** Restores explicit `allow`/`ignore`/`deny` as recorded; unset/`default` restores to `allow`. */
        fun restoreMode(prior: String?): String =
            if (prior.isNullOrEmpty() || prior == "default") "allow" else prior

        fun parseSetMode(output: String): String? =
            Regex("""PLAY_AUDIO:\s*([a-z_]+)""").find(output)?.groupValues?.get(1)

        fun readMode(output: String): String? = parseSetMode(output)
            ?: Regex("""(?m)^Default mode: ([a-z_]+)$""").find(output)?.groupValues?.get(1)
            ?: "allow".takeIf { output.trim() == "No operations." }

        fun parsePlayAudioMode(output: String): String = parseSetMode(output) ?: "default"

        internal fun format(modes: Map<String, String>): String =
            modes.entries.joinToString("") { "${it.key} ${it.value}\n" }

        internal fun parse(text: String): Map<String, String> =
            text.lineSequence()
                .mapNotNull { LINE.matchEntire(it.trim())?.destructured }
                .associate { (pkg, mode) -> pkg to mode }
    }
}

/** Key encoding `<pkg>` for host user or `<pkg>@<userId>` for clone/work profile copies. */
internal object AppAudioKey {
    private val KEY = Regex("""([A-Za-z0-9_.]+)(?:@([0-9]+))?""")

    fun of(packageName: String, user: Int?): String =
        if (user == null) packageName else "$packageName@$user"

    fun parse(key: String): Pair<String, Int?>? = KEY.matchEntire(key)?.destructured?.let { (pkg, user) ->
        pkg to user.takeIf { it.isNotEmpty() }?.toIntOrNull()
    }
}
