/*
 * Copyright 2026 wangzan101
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.icexxl.etax.enhance.splash

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import io.github.mangi.eta.agent.accessibility.AgentAccessibilityService
import io.github.mangi.eta.agent.accessibility.realText
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayController
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AndroidAgentLogger
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * 开屏广告自动跳过控制器：后台线程执行定向 findAccessibilityNodeInfos 查询，不阻塞无障碍主线程，
 * 按包名记忆已命中的 skip viewId，并在关闭开屏或到达正常页时停止。
 * Ported & adapted from wangzan101/mika SplashAd.kt & SplashScan.kt (Apache-2.0).
 */
internal object SplashSkipController {
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "etax-splash-skip").apply { isDaemon = true }
    }
    private val rememberedIds = ConcurrentHashMap<String, String>()
    private val lastScanByKey = ConcurrentHashMap<String, Long>()
    private val launchWindowByPkg = ConcurrentHashMap<String, Long>()
    private val scanEpoch = AtomicInteger(0)

    /** Phase 3 AppAccessGate 挂载点：命中受限包名时跳过任何自动扫描或点击。 */
    @Volatile
    var appAccessBlocked: (String) -> Boolean = { pkg ->
        io.github.icexxl.etax.enhance.safety.AppAccessStore.isBlocked(pkg)
    }

    fun markAppLaunched(packageName: String) {
        if (packageName.isBlank()) return
        launchWindowByPkg[packageName] = SystemClock.elapsedRealtime()
        lastScanByKey.keys.removeIf { it.startsWith("$packageName@") }
    }

    fun onWindowStateChanged(
        context: Context,
        service: AgentAccessibilityService,
        packageName: String?,
        displayId: Int,
    ) {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty() || pkg == context.packageName) return
        if (!Prefs.isEnabled(Prefs.Keys.AGENT_SPLASH_SKIP_ENABLED)) return
        if (appAccessBlocked(pkg)) return

        val launchedAt = launchWindowByPkg[pkg] ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - launchedAt > LAUNCH_WINDOW_MS) return

        val key = "$pkg@$displayId"
        val prevScan = lastScanByKey[key] ?: 0L
        if (now - prevScan < MIN_RESCAN_GAP_MS) return
        lastScanByKey[key] = now

        val token = scanEpoch.incrementAndGet()
        executor.execute {
            runCatching {
                performScanWindow(context, service, pkg, displayId, maxAttempts = 1, token = token)
            }
        }
    }

    /**
     * 在 `launch_app` 刚启动目标 App 后触发一次有界短扫描（最多 [MAX_TAPS] 次点击或 [MAX_SCAN_MS]），
     * 在后台线程运行；若检测到正常页面已满则提前退出。
     */
    fun triggerAfterLaunch(
        context: Context,
        packageName: String,
        displayId: Int,
    ) {
        if (packageName.isBlank() || packageName == context.packageName) return
        if (!Prefs.isEnabled(Prefs.Keys.AGENT_SPLASH_SKIP_ENABLED)) return
        if (appAccessBlocked(packageName)) return

        markAppLaunched(packageName)
        val service = AgentAccessibilityService.current() ?: return
        val token = scanEpoch.incrementAndGet()
        executor.execute {
            runCatching {
                performScanWindow(context, service, packageName, displayId, maxAttempts = 6, token = token)
            }
        }
    }

    private fun performScanWindow(
        context: Context,
        service: AgentAccessibilityService,
        packageName: String,
        displayId: Int,
        maxAttempts: Int,
        token: Int,
    ) {
        val startedAt = SystemClock.elapsedRealtime()
        var taps = 0
        for (attempt in 0 until maxAttempts) {
            if (!Prefs.isEnabled(Prefs.Keys.AGENT_SPLASH_SKIP_ENABLED)) return
            if (appAccessBlocked(packageName)) return
            if (scanEpoch.get() != token && attempt > 0) return
            if (SystemClock.elapsedRealtime() - startedAt > MAX_SCAN_MS) return
            if (taps >= MAX_TAPS) return

            val tapped = scanOnce(service, packageName, displayId, thorough = attempt % 2 == 1)
            if (tapped) {
                taps++
                SystemClock.sleep(AFTER_TAP_WAIT_MS)
            } else if (attempt < maxAttempts - 1) {
                if (looksLikeNormalPage(service, packageName, displayId)) return
                SystemClock.sleep(POLL_INTERVAL_MS)
            }
        }
    }

    private fun scanOnce(
        service: AgentAccessibilityService,
        packageName: String,
        displayId: Int,
        thorough: Boolean,
    ): Boolean {
        val roots = findAppRoots(service, packageName, displayId)
        if (roots.isEmpty()) return false
        val metrics = contextDisplaySize(service, displayId)
        val candidates = ArrayList<Pair<AccessibilityNodeInfo, SplashSkipMatcher.Candidate>>()
        val knownId = rememberedIds[packageName]
        val hits = LinkedHashSet<AccessibilityNodeInfo>()

        if (!knownId.isNullOrBlank()) {
            for (root in roots) {
                runCatching { root.findAccessibilityNodeInfosByViewId(knownId) }.getOrNull()?.let(hits::addAll)
            }
        }
        if (hits.none { it.isVisibleToUser }) {
            for (root in roots) {
                SplashSkipMatcher.SEARCH_TEXTS.forEach { kw ->
                    runCatching { root.findAccessibilityNodeInfosByText(kw) }.getOrNull()?.let(hits::addAll)
                }
                if (thorough) {
                    SplashSkipMatcher.EXTRA_TEXTS.forEach { kw ->
                        runCatching { root.findAccessibilityNodeInfosByText(kw) }.getOrNull()?.let(hits::addAll)
                    }
                    SplashSkipMatcher.COMMON_IDS.forEach { id ->
                        val fullId = "$packageName:id/$id"
                        if (fullId != knownId) {
                            runCatching { root.findAccessibilityNodeInfosByViewId(fullId) }.getOrNull()
                                ?.let(hits::addAll)
                        }
                    }
                }
            }
        }

        val rect = Rect()
        hits.asSequence()
            .filter { it.isVisibleToUser && it.isEnabled }
            .forEachIndexed { idx, node ->
                node.getBoundsInScreen(rect)
                if (!rect.isEmpty) {
                    val label = node.realText().ifBlank { node.contentDescription?.toString().orEmpty() }.trim()
                    candidates += node to SplashSkipMatcher.Candidate(
                        key = idx,
                        text = label,
                        viewId = node.viewIdResourceName,
                        left = rect.left,
                        top = rect.top,
                        right = rect.right,
                        bottom = rect.bottom,
                    )
                }
            }

        val picked = SplashSkipMatcher.pickCandidate(
            candidates = candidates.map { it.second },
            screenWidth = metrics.first,
            screenHeight = metrics.second,
        ) ?: return false

        val node = candidates.firstOrNull { it.second.key == picked.key }?.first ?: return false
        node.viewIdResourceName?.takeIf { it.isNotBlank() }?.let { rememberedIds[packageName] = it }

        val clicked = if (VirtualDisplayController.isShellDisplay(displayId)) {
            node.getBoundsInScreen(rect)
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK) ||
                VirtualDisplayController.injectBackendTap(displayId, rect.centerX(), rect.centerY())
        } else {
            if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                true
            } else {
                node.getBoundsInScreen(rect)
                service.gestureTap(
                    x = rect.centerX().toFloat(),
                    y = rect.centerY().toFloat(),
                    displayId = displayId,
                ).ok
            }
        }
        if (clicked) {
            AndroidAgentLogger.debug {
                "SplashSkipController clicked pkg=$packageName display=$displayId label=${picked.text} id=${picked.viewId}"
            }
        }
        return clicked
    }

    private fun findAppRoots(
        service: AgentAccessibilityService,
        packageName: String,
        displayId: Int,
    ): List<AccessibilityNodeInfo> {
        val windows = runCatching {
            service.windowsOnAllDisplays.get(displayId) ?: service.windows
        }.getOrNull().orEmpty()
        return windows.asSequence()
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.displayId == displayId }
            .mapNotNull { runCatching { it.root }.getOrNull() }
            .filter { it.packageName?.toString() == packageName }
            .toList()
    }

    private fun looksLikeNormalPage(
        service: AgentAccessibilityService,
        packageName: String,
        displayId: Int,
    ): Boolean {
        val roots = findAppRoots(service, packageName, displayId)
        if (roots.isEmpty()) return false
        var count = 0
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addAll(roots)
        var visited = 0
        while (queue.isNotEmpty() && visited < 180) {
            val node = queue.removeFirst()
            visited++
            if (!node.isVisibleToUser) continue
            if (node.isClickable || !node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank()) {
                count++
                if (count >= LOADED_ELEMENTS_THRESHOLD) return true
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let(queue::addLast)
            }
        }
        return false
    }

    private fun contextDisplaySize(
        service: AgentAccessibilityService,
        displayId: Int,
    ): Pair<Int, Int> {
        if (displayId != Display.DEFAULT_DISPLAY) {
            val dm = service.getSystemService(Context.DISPLAY_SERVICE) as? android.hardware.display.DisplayManager
            val d = dm?.getDisplay(displayId)
            if (d != null) {
                val p = android.graphics.Point()
                @Suppress("DEPRECATION")
                d.getRealSize(p)
                if (p.x > 0 && p.y > 0) return p.x to p.y
            }
        }
        val metrics = service.resources.displayMetrics
        return metrics.widthPixels.coerceAtLeast(1) to metrics.heightPixels.coerceAtLeast(1)
    }

    private const val LAUNCH_WINDOW_MS = 6_000L
    private const val MIN_RESCAN_GAP_MS = 250L
    private const val MAX_SCAN_MS = 4_000L
    private const val POLL_INTERVAL_MS = 180L
    private const val AFTER_TAP_WAIT_MS = 450L
    private const val MAX_TAPS = 3
    private const val LOADED_ELEMENTS_THRESHOLD = 28
}
