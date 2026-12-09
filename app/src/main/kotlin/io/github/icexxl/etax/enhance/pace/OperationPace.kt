package io.github.icexxl.etax.enhance.pace

import android.content.Context
import io.github.icexxl.etax.enhance.knowledge.BuiltinKnowledgeStore
import io.github.mangi.eta.config.Prefs
import java.util.Locale

/**
 * 3 档防风控操作节奏，支持按内置 App/站点知识自动升档。
 */
internal enum class OperationPace(val wire: String) {
    FAST("fast"),
    STANDARD("standard"),
    HUMAN("human"),
    ;

    fun upgradeForCarefulTarget(): OperationPace = when (this) {
        FAST -> STANDARD
        STANDARD -> HUMAN
        HUMAN -> HUMAN
    }

    companion object {
        const val PREF_KEY = "agent_operation_pace"

        @Volatile
        private var cached: OperationPace? = null

        fun fromWire(raw: String?): OperationPace =
            entries.firstOrNull { it.wire == raw?.trim()?.lowercase(Locale.ROOT) } ?: FAST

        fun current(context: Context? = null): OperationPace {
            cached?.let { return it }
            val prefs = Prefs.localAgentPreferences()
                ?: context?.applicationContext?.let {
                    runCatching { it.getSharedPreferences(PREFS_FALLBACK_NAME, Context.MODE_PRIVATE) }.getOrNull()
                }
            val raw = prefs?.getString(PREF_KEY, null)
            return fromWire(raw).also { cached = it }
        }

        fun setCurrent(pace: OperationPace, context: Context? = null) {
            cached = pace
            val prefs = Prefs.localAgentPreferences()
                ?: context?.applicationContext?.let {
                    runCatching { it.getSharedPreferences(PREFS_FALLBACK_NAME, Context.MODE_PRIVATE) }.getOrNull()
                }
            prefs?.edit()?.putString(PREF_KEY, pace.wire)?.apply()
        }

        fun effectiveForPackage(
            base: OperationPace,
            packageName: String?,
            knowledge: BuiltinKnowledgeStore? = BuiltinKnowledgeStore.cachedOrNull(),
        ): OperationPace {
            if (packageName.isNullOrBlank() || knowledge == null) return base
            return if (knowledge.isCarefulPackage(packageName)) base.upgradeForCarefulTarget() else base
        }

        fun effectiveForHost(
            base: OperationPace,
            hostOrUrl: String?,
            knowledge: BuiltinKnowledgeStore? = BuiltinKnowledgeStore.cachedOrNull(),
        ): OperationPace {
            if (hostOrUrl.isNullOrBlank() || knowledge == null) return base
            val careful = if (hostOrUrl.contains("://") || hostOrUrl.contains('/')) {
                knowledge.isCarefulUrl(hostOrUrl)
            } else {
                knowledge.isCarefulHost(hostOrUrl)
            }
            return if (careful) base.upgradeForCarefulTarget() else base
        }

        internal fun resetCacheForTest() {
            cached = null
        }

        private const val PREFS_FALLBACK_NAME = "eta_local_agent"
    }
}
