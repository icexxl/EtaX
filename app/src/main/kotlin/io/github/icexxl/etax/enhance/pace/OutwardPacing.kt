/*
 * Copyright 2026 wangzan101
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.icexxl.etax.enhance.pace

import io.github.icexxl.etax.enhance.knowledge.BuiltinKnowledgeStore
import kotlin.random.Random

/**
 * 连续向外动作（如连续点击提交/发送/支付/跳转或连续页操作）之间的随机安全节律，避免触发反作弊风控；
 * 所有等待均可被取消或用户插话（steering）立即中断。
 * Ported & adapted from wangzan101/mika OutwardPacing.kt (Apache-2.0).
 */
internal class OutwardPacing(
    private val random: Random?,
    val limits: Limits = Limits(),
) {
    data class Limits(
        val firstGapMs: LongRange = 8_000L..20_000L,
        val perActionMs: Pair<Long, Long> = 500L to 1_000L,
        val maxGapMs: Long = 30_000L,
        val windowMs: Long = 30 * 60_000L,
    )

    private class Done(val site: String, val atMs: Long, val gapMs: Long)

    private val done = ArrayDeque<Done>()

    val paced: Boolean get() = random != null

    @Synchronized
    fun waitBefore(site: String, nowMs: Long): Long {
        if (random == null) return 0L
        prune(nowMs)
        val last = done.lastOrNull { it.site == site } ?: return 0L
        return (last.gapMs - (nowMs - last.atMs)).coerceIn(0L, limits.maxGapMs)
    }

    @Synchronized
    fun noteDone(site: String, nowMs: Long) {
        if (random == null) return
        prune(nowMs)
        val count = done.count { it.site == site } + 1
        done.addLast(Done(site, nowMs, gapAfter(count)))
    }

    /**
     * 按分片休眠等待剩余间隔；若 [interrupted] 返回 true 则提前返回 false 以便立即响应取消/steering。
     */
    fun awaitGap(
        site: String,
        nowMs: () -> Long = System::currentTimeMillis,
        sleep: (Long) -> Unit = { Thread.sleep(it) },
        interrupted: () -> Boolean = { false },
    ): Boolean {
        val remain = waitBefore(site, nowMs())
        if (remain <= 0L) return true
        var waited = 0L
        while (waited < remain) {
            if (interrupted()) return false
            val slice = (remain - waited).coerceAtMost(SLICE_MS)
            sleep(slice)
            waited += slice
        }
        return !interrupted()
    }

    private fun gapAfter(n: Int): Long {
        val r = random ?: return 0L
        val extra = (n - 1).toLong()
        val lo = (limits.firstGapMs.first + extra * limits.perActionMs.first).coerceAtMost(limits.maxGapMs)
        val hi = (limits.firstGapMs.last + extra * limits.perActionMs.second).coerceAtMost(limits.maxGapMs)
        return if (lo >= hi) hi else r.nextLong(lo, hi + 1)
    }

    private fun prune(nowMs: Long) {
        while (done.isNotEmpty() && nowMs - done.first().atMs > limits.windowMs) {
            done.removeFirst()
        }
    }

    companion object {
        private const val SLICE_MS = 100L

        val Off = OutwardPacing(null)

        fun standard(random: Random = Random.Default): OutwardPacing = OutwardPacing(
            random = random,
            limits = Limits(
                firstGapMs = 1_500L..4_000L,
                perActionMs = 200L to 400L,
                maxGapMs = 8_000L,
            ),
        )

        fun human(random: Random = Random.Default, limits: Limits = Limits()): OutwardPacing =
            OutwardPacing(random, limits)

        fun forPace(pace: OperationPace, random: Random = Random.Default): OutwardPacing = when (pace) {
            OperationPace.FAST -> Off
            OperationPace.STANDARD -> standard(random)
            OperationPace.HUMAN -> human(random)
        }

        private val MULTI_PART_PUBLIC_SUFFIXES = setOf(
            "com.cn", "net.cn", "org.cn", "gov.cn", "edu.cn",
            "co.uk", "org.uk", "co.jp", "ne.jp", "or.jp",
            "com.hk", "com.tw", "com.au", "co.kr", "com.sg",
        )

        private val IP_V4_HOST = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

        fun registrableDomain(host: String): String {
            val clean = BuiltinKnowledgeStore.normalizeHost(host)
            if (clean.isEmpty() || ':' in clean || IP_V4_HOST.matches(clean)) return clean
            val parts = clean.split('.').filter { it.isNotEmpty() }
            if (parts.size <= 2) return clean
            val tailTwo = "${parts[parts.size - 2]}.${parts.last()}"
            val takeParts = if (tailTwo in MULTI_PART_PUBLIC_SUFFIXES && parts.size >= 3) 3 else 2
            return parts.takeLast(takeParts).joinToString(".")
        }

        fun siteOf(target: String?, isWeb: Boolean): String? {
            val raw = target?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            if (!isWeb) return raw
            val host = BuiltinKnowledgeStore.extractHost(raw)
            return registrableDomain(host).takeIf { it.isNotEmpty() }
        }
    }
}
