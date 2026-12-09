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

import kotlin.math.ceil
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * 防风控分步打字节奏规划器：支持密码框/网页粘贴框自动退化为一次性写入、CJK 分词组上屏、可中断分段前导输入。
 * Ported & adapted from wangzan101/mika TypingPacing.kt (Apache-2.0).
 */
internal class TypingPacing(
    private val random: Random?,
    val limits: Limits = Limits(),
) {
    data class Limits(
        val latinMs: LongRange = 60L..170L,
        val cjkMs: LongRange = 160L..380L,
        val cjkGroup: IntRange = 1..3,
        val pauseChance: Double = 0.05,
        val pauseMs: LongRange = 300L..900L,
        val maxSteps: Int = 24,
        val maxTotalMs: Long = 5_000L,
    ) {
        companion object {
            val CAREFUL = Limits(
                latinMs = 90L..230L,
                cjkMs = 220L..520L,
                pauseChance = 0.1,
                pauseMs = 450L..1_200L,
                maxSteps = 36,
                maxTotalMs = 9_000L,
            )
        }
    }

    data class Step(val end: Int, val delayMs: Long)

    val paced: Boolean get() = random != null

    fun forField(isWeb: Boolean, isPassword: Boolean): TypingPacing =
        if (isWeb || isPassword) Instant else this

    fun plan(text: String): List<Step> {
        val r = random ?: return listOf(Step(text.length, 0L))
        val units = units(text)
        if (units.size <= 1) {
            return listOf(Step(text.length, GesturePacing.pickRange(r, limits.latinMs)))
        }
        val per = ceil(units.size.toDouble() / limits.maxSteps).toInt().coerceAtLeast(1)
        val steps = mutableListOf<Step>()
        var i = 0
        while (i < units.size) {
            val group = if (isCjk(text, units[i])) {
                val want = r.nextInt(limits.cjkGroup.first, limits.cjkGroup.last + 1)
                var k = 1
                while (k < want && i + k < units.size && isCjk(text, units[i + k])) k++
                k
            } else {
                1
            }
            val upto = minOf(i + maxOf(group, per), units.size)
            var wait = 0L
            for (j in i until upto) {
                wait += GesturePacing.pickRange(
                    r,
                    if (isCjk(text, units[j])) limits.cjkMs else limits.latinMs,
                )
            }
            val end = if (upto == units.size) text.length else units[upto]
            val last = text.codePointBefore(end)
            val boundary = Character.isWhitespace(last) || isPunctuation(last)
            if (r.nextDouble() < limits.pauseChance * (if (boundary) 2 else 1)) {
                wait += GesturePacing.pickRange(r, limits.pauseMs)
            }
            steps += Step(end, wait)
            i = upto
        }
        val total = steps.sumOf { it.delayMs }
        if (total <= limits.maxTotalMs || total <= 0L) return steps
        val scale = limits.maxTotalMs.toDouble() / total
        return steps.map { it.copy(delayMs = (it.delayMs * scale).roundToLong()) }
    }

    /**
     * 先按节奏写入除最后全文外的所有前缀；若输入框拒绝或读回不一致则立刻退回整段直写，
     * 等待期间可响应 [interrupted] 提前结束。
     */
    fun leadIn(
        text: String,
        writePrefix: (String) -> Boolean,
        readBack: () -> String?,
        sleep: (Long) -> Unit = { Thread.sleep(it) },
        interrupted: () -> Boolean = { false },
    ): Boolean {
        val steps = plan(text)
        if (steps.size < 2) return false
        for ((idx, step) in steps.dropLast(1).withIndex()) {
            if (!sleepCancellable(step.delayMs, sleep, interrupted)) return false
            val prefix = text.substring(0, step.end)
            if (!writePrefix(prefix)) return false
            if (idx == 0) {
                val back = readBack() ?: return false
                if (back.filterNot(Char::isWhitespace) != prefix.filterNot(Char::isWhitespace)) {
                    return false
                }
            }
        }
        return sleepCancellable(steps.last().delayMs, sleep, interrupted)
    }

    private fun sleepCancellable(
        durationMs: Long,
        sleep: (Long) -> Unit,
        interrupted: () -> Boolean,
    ): Boolean {
        if (durationMs <= 0L) return !interrupted()
        var left = durationMs
        while (left > 0L) {
            if (interrupted()) return false
            val slice = left.coerceAtMost(80L)
            sleep(slice)
            left -= slice
        }
        return !interrupted()
    }

    companion object {
        val Instant = TypingPacing(null)

        fun standard(random: Random = Random.Default): TypingPacing = TypingPacing(
            random = random,
            limits = Limits(
                latinMs = 35L..90L,
                cjkMs = 80L..180L,
                pauseChance = 0.03,
                pauseMs = 150L..450L,
                maxSteps = 14,
                maxTotalMs = 2_400L,
            ),
        )

        fun human(random: Random = Random.Default, limits: Limits = Limits.CAREFUL): TypingPacing =
            TypingPacing(random, limits)

        fun forPace(pace: OperationPace, random: Random = Random.Default): TypingPacing = when (pace) {
            OperationPace.FAST -> Instant
            OperationPace.STANDARD -> standard(random)
            OperationPace.HUMAN -> human(random)
        }

        internal fun units(text: String): List<Int> {
            val out = mutableListOf<Int>()
            var i = 0
            var joinNext = false
            while (i < text.length) {
                val cp = text.codePointAt(i)
                val attach = out.isNotEmpty() && (joinNext || attaches(cp))
                if (!attach) out += i
                joinNext = cp == ZWJ
                i += Character.charCount(cp)
            }
            return out
        }

        private const val ZWJ = 0x200D

        private fun attaches(cp: Int): Boolean = when (Character.getType(cp)) {
            Character.NON_SPACING_MARK.toInt(),
            Character.ENCLOSING_MARK.toInt(),
            Character.COMBINING_SPACING_MARK.toInt(),
            -> true
            else -> cp == ZWJ || cp in 0xFE00..0xFE0F || cp in 0x1F3FB..0x1F3FF
        }

        private fun isCjk(text: String, at: Int): Boolean =
            when (Character.UnicodeScript.of(text.codePointAt(at))) {
                Character.UnicodeScript.HAN,
                Character.UnicodeScript.HIRAGANA,
                Character.UnicodeScript.KATAKANA,
                Character.UnicodeScript.HANGUL,
                -> true
                else -> false
            }

        private fun isPunctuation(cp: Int): Boolean = when (Character.getType(cp)) {
            Character.CONNECTOR_PUNCTUATION.toInt(),
            Character.DASH_PUNCTUATION.toInt(),
            Character.START_PUNCTUATION.toInt(),
            Character.END_PUNCTUATION.toInt(),
            Character.INITIAL_QUOTE_PUNCTUATION.toInt(),
            Character.FINAL_QUOTE_PUNCTUATION.toInt(),
            Character.OTHER_PUNCTUATION.toInt(),
            -> true
            else -> false
        }
    }
}
