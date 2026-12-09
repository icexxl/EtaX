// Adapted from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache License 2.0.
package io.github.icexxl.etax.enhance.vscreen

import android.accounts.AccountManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.SystemClock
import android.view.Display
import io.github.icexxl.etax.channel.vscreen.VScreenBackend
import io.github.mangi.eta.agent.accessibility.AgentAccessibilityService
import io.github.mangi.eta.core.AndroidAgentLogger
import org.json.JSONObject

/**
 * Detects unexpected app launches spilling onto the main display while operating the shell virtual
 * display, pulling non-sensitive cross-app jumps back to the virtual display or reporting
 * user-interactive popups (password, FLAG_SECURE, authenticators, choosers) to the model.
 */
internal object MainScreenSpillPolicy {
    const val MAIN = 0
    const val NEW = -1
    const val SPILL_WINDOW_MS = 6_000L

    data class Arrival(
        val taskId: Int,
        val packageName: String?,
        val userId: Int,
        val at: Long,
        val from: Int,
        val sameTask: Boolean,
        val standard: Boolean,
        val now: Int,
        val topActivity: String? = null,
    )

    sealed interface Verdict {
        val arrival: Arrival
    }

    data class PullBack(override val arrival: Arrival) : Verdict
    data class InUse(override val arrival: Arrival) : Verdict

    data class LastStart(val packageName: String, val launchedFrom: String?)

    fun lastStart(dump: String): LastStart? {
        val block = dump.substringAfter("mLastStarter:", "").substringAfter("mStartActivity:", "")
        if (block.isEmpty()) return null
        val pkg = Regex("""\bpackageName=(\S+)""").find(block)?.groupValues?.get(1) ?: return null
        val from = Regex("""\blaunchedFromPackage=(\S+)""").find(block)?.groupValues?.get(1)?.takeIf { it != "null" }
        return LastStart(pkg, from)
    }

    fun userLaunched(pkg: String, last: LastStart?, launchSurfaces: Set<String>): Boolean =
        last != null && last.packageName == pkg && last.launchedFrom in launchSurfaces

    fun authenticatorUi(pkg: String, authenticators: Set<String>, hasLauncher: Boolean): Boolean =
        pkg in authenticators && !hasLauncher

    fun needsUser(passwordField: Boolean, isNarrowDialog: Boolean, isAuthenticator: Boolean, excludeFromRecents: Boolean, isPicker: Boolean): Boolean =
        passwordField || isNarrowDialog || isAuthenticator || excludeFromRecents || isPicker

    fun decide(
        arrivals: List<Arrival>,
        since: Long,
        windowMs: Long,
        topBefore: Int,
        excluded: Set<String>,
        homePackages: Set<String> = emptySet(),
    ): List<Verdict> {
        val ordered = arrivals.sortedBy { it.at }
        val navReturns = ordered
            .filter { (it.packageName in homePackages || !it.standard) && (it.from == NEW || it.from == MAIN) }
            .map { it.at }
        val out = LinkedHashMap<Int, Verdict>()
        for (a in ordered) {
            val v = verdict(a, since, windowMs, topBefore, excluded, navReturns) ?: continue
            out.remove(a.taskId)
            out[a.taskId] = v
        }
        return out.values.toList()
    }

    private fun verdict(
        a: Arrival,
        since: Long,
        windowMs: Long,
        topBefore: Int,
        excluded: Set<String>,
        homeReturns: List<Long>,
    ): Verdict? {
        if (a.at < since || a.at > since + windowMs) return null
        val pkg = a.packageName ?: return null
        if (!a.standard || pkg in excluded) return null
        if (a.from != NEW && a.from != MAIN) return null
        if (a.now != MAIN) return null
        if (homeReturns.any { it in since..a.at }) return null
        if (a.taskId == topBefore) return if (a.sameTask) InUse(a) else null
        return PullBack(a)
    }
}

internal object MainScreenSpillWatcher {
    data class WatchToken(val sinceUptimeMs: Long, val topBeforeTaskId: Int)

    sealed interface SpillOutcome {
        data class PulledBack(val packageName: String) : SpillOutcome
        data class NeedsUser(val packageName: String, val reason: String) : SpillOutcome
        data class InUseOnMain(val packageName: String) : SpillOutcome

        fun applyToJson(json: JSONObject) {
            when (this) {
                is PulledBack -> json.put("spilled_pulled_back", packageName)
                is NeedsUser -> json.put(
                    "spilled_to_main",
                    JSONObject()
                        .put("package", packageName)
                        .put("needs_user", true)
                        .put("reason", reason),
                )
                is InUseOnMain -> json.put(
                    "spilled_to_main",
                    JSONObject()
                        .put("package", packageName)
                        .put("needs_user", true)
                        .put("reason", "in_use_on_main"),
                )
            }
        }
    }

    fun arm(displayId: Int): WatchToken? {
        if (displayId <= Display.DEFAULT_DISPLAY || !VScreenBackend.isReady()) return null
        val since = SystemClock.uptimeMillis()
        val topBefore = VScreenBackend.watchMainScreen(MainScreenSpillPolicy.SPILL_WINDOW_MS.toInt()).getOrNull()
            ?: return null
        return WatchToken(since, topBefore)
    }

    fun inspectAndResolve(
        context: Context,
        virtualDisplayId: Int,
        token: WatchToken?,
        isBlockedPackage: (String) -> Boolean = { false },
    ): SpillOutcome? {
        token ?: return null
        val result = VScreenBackend.mainArrivals(token.sinceUptimeMs).getOrNull() ?: return null
        if (result.arrivals.isEmpty()) return null
        val arrivals = result.arrivals.map {
            MainScreenSpillPolicy.Arrival(
                taskId = it.taskId,
                packageName = it.packageName,
                userId = it.userId,
                at = it.at,
                from = it.fromDisplayId,
                sameTask = it.sameTask,
                standard = it.standard,
                now = it.currentDisplayId,
                topActivity = it.topActivity,
            )
        }
        val homePkgs = queryHomePackages(context)
        val excluded = homePkgs + context.packageName + "com.android.systemui" + "android"
        val launchSurfaces = homePkgs + "com.android.systemui"
        val verdicts = MainScreenSpillPolicy.decide(
            arrivals = arrivals,
            since = token.sinceUptimeMs,
            windowMs = MainScreenSpillPolicy.SPILL_WINDOW_MS,
            topBefore = token.topBeforeTaskId,
            excluded = excluded,
            homePackages = homePkgs,
        )
        var outcome: SpillOutcome? = null
        for (v in verdicts) {
            val a = v.arrival
            val pkg = a.packageName ?: continue
            if (isBlockedPackage(pkg)) {
                outcome = SpillOutcome.NeedsUser(pkg, "app_access_blocked")
                continue
            }
            when (v) {
                is MainScreenSpillPolicy.InUse -> {
                    outcome = SpillOutcome.InUseOnMain(pkg)
                }
                is MainScreenSpillPolicy.PullBack -> {
                    val starterDump = VScreenBackend.activityStarterDump().getOrNull().orEmpty()
                    val lastStart = MainScreenSpillPolicy.lastStart(starterDump)
                    if (MainScreenSpillPolicy.userLaunched(pkg, lastStart, launchSurfaces)) {
                        AndroidAgentLogger.info("MainScreenSpill skipped user-launched task=${a.taskId} pkg=$pkg")
                        continue
                    }
                    val reason = userInteractiveReason(context, a, pkg)
                    if (reason != null) {
                        outcome = SpillOutcome.NeedsUser(pkg, reason)
                    } else if (VScreenBackend.moveTask(a.taskId, virtualDisplayId).getOrDefault(false)) {
                        AndroidAgentLogger.info("MainScreenSpill pulled back task=${a.taskId} pkg=$pkg display=$virtualDisplayId")
                        outcome = SpillOutcome.PulledBack(pkg)
                    }
                }
            }
        }
        return outcome
    }

    private fun queryHomePackages(context: Context): Set<String> {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return runCatching {
            context.packageManager.queryIntentActivities(home, 0).mapNotNull { it.activityInfo?.packageName }
        }.getOrDefault(emptyList()).toSet()
    }

    private fun userInteractiveReason(context: Context, a: MainScreenSpillPolicy.Arrival, pkg: String): String? {
        val authenticators = runCatching {
            AccountManager.get(context).authenticatorTypes.mapNotNull { it.packageName }.toSet()
        }.getOrDefault(emptySet())
        val hasLauncher = runCatching {
            context.packageManager.getLaunchIntentForPackage(pkg) != null
        }.getOrDefault(true)
        if (MainScreenSpillPolicy.authenticatorUi(pkg, authenticators, hasLauncher)) {
            return "authenticator_ui"
        }
        val actInfo = a.topActivity?.let { cls ->
            runCatching { context.packageManager.getActivityInfo(ComponentName(pkg, cls), 0) }.getOrNull()
        }
        if (actInfo != null && (actInfo.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS) != 0) {
            return "excluded_dialog"
        }
        val isSystem = runCatching {
            val flags = context.packageManager.getApplicationInfo(pkg, 0).flags
            flags and (android.content.pm.ApplicationInfo.FLAG_SYSTEM or android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        }.getOrDefault(false)
        val topActLower = a.topActivity.orEmpty().lowercase()
        val isPicker = isSystem && (topActLower.contains("resolver") || topActLower.contains("chooser") || pkg.contains("intentresolver"))
        if (isPicker) {
            return "system_chooser"
        }
        val a11y = AgentAccessibilityService.current() ?: return null
        val obs = a11y.observeNodeSnapshot(maxNodes = 40, displayId = Display.DEFAULT_DISPLAY, includeNodes = true, timeoutMillis = 400L)
        if (obs.window?.packageName == pkg) {
            val metrics = context.resources.displayMetrics
            obs.window.boundsInScreen.let { wb ->
                if (!wb.isEmpty && (wb.width() < metrics.widthPixels * 0.8f || wb.height() < metrics.heightPixels * 0.8f)) {
                    return "non_fullscreen_dialog"
                }
            }
            val nodes = obs.snapshot?.nodes.orEmpty()
            if (nodes.any { it.password }) {
                return "password_field"
            }
            if (nodes.isEmpty()) {
                val shot = runCatching { a11y.captureDisplayScreenshot(Display.DEFAULT_DISPLAY) }.getOrNull()
                shot?.bitmap?.let { bmp -> if (!bmp.isRecycled) bmp.recycle() }
                if (shot != null && !shot.complete) {
                    return "protected_window"
                }
            }
        }
        return null
    }
}
