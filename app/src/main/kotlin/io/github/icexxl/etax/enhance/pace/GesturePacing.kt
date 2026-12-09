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

import android.graphics.Path
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * 防风控手势节奏生成：落点微偏移、Bezier 微弧滑动与 Hermite 非匀速采样点。
 * Ported & adapted from wangzan101/mika GesturePacing.kt / Pace.kt (Apache-2.0).
 */
internal class GesturePacing(
    private val random: Random?,
    val limits: Limits = Limits(),
) {
    data class Limits(
        val approachMs: LongRange = 30L..120L,
        val pressMs: LongRange = 50L..120L,
        val jitterFraction: Double = 0.2,
        val maxJitterPx: Int = 12,
        val minJitterSpanPx: Int = 24,
        val pointJitterPx: Int = 3,
        val durationJitter: Double = 0.08,
        val holdStretch: Double = 0.12,
        val stillPx: Double = 3.0,
        val bowFraction: Double = 0.06,
        val maxBowPx: Double = 30.0,
        val sampleMs: LongRange = 8L..16L,
        val maxPoints: Int = 60,
        val dragMs: Long = 800L,
        val flingEndSpeed: ClosedFloatingPointRange<Double> = 0.9..1.0,
    )

    data class Point(val x: Double, val y: Double, val t: Long)

    data class Stroke(val points: List<Point>) {
        val durationMs: Long get() = points.last().t

        fun toAndroidPath(): Path = Path().apply {
            val first = points.first()
            moveTo(first.x.toFloat(), first.y.toFloat())
            for (i in 1 until points.size) {
                lineTo(points[i].x.toFloat(), points[i].y.toFloat())
            }
        }

        fun toFloatXs(): FloatArray = FloatArray(points.size) { points[it].x.toFloat() }

        fun toFloatYs(): FloatArray = FloatArray(points.size) { points[it].y.toFloat() }

        fun toCumulativeTimesMs(): LongArray = LongArray(points.size) { points[it].t }
    }

    val paced: Boolean get() = random != null

    fun approach(): Long = pick(limits.approachMs, 0L)
    fun press(): Long = pick(limits.pressMs, TAP_MS)

    private fun pick(r: LongRange, instant: Long): Long = random?.let { pickRange(it, r) } ?: instant

    fun within(left: Int, top: Int, right: Int, bottom: Int): Pair<Int, Int> {
        val cx = (left + right) shr 1
        val cy = (top + bottom) shr 1
        val r = random ?: return cx to cy
        fun reach(span: Int) = if (span < limits.minJitterSpanPx) 0 else minOf((span * limits.jitterFraction).toInt(), limits.maxJitterPx)
        return (cx + offset(r, reach(right - left))).coerceIn(left, maxOf(left, right - 1)) to
            (cy + offset(r, reach(bottom - top))).coerceIn(top, maxOf(top, bottom - 1))
    }

    fun near(x: Int, y: Int): Pair<Int, Int> {
        val r = random ?: return x to y
        return (x + offset(r, limits.pointJitterPx)).coerceAtLeast(0) to
            (y + offset(r, limits.pointJitterPx)).coerceAtLeast(0)
    }

    fun stroke(
        path: List<Pair<Double, Double>>,
        durationMs: Long,
        bow: Boolean = false,
        bounds: Pair<Int, Int>? = null,
    ): Stroke {
        require(path.size >= 2) { "a stroke needs at least two points" }
        val total = durationMs.coerceAtLeast(1)
        val r = random ?: return Stroke(uniform(path, total))
        val start = path.first()
        val end = path.last()
        val length = lengthOf(path)
        if (length < limits.stillPx) {
            val hold = (total * (1 + r.nextDouble(0.0, limits.holdStretch))).roundToLong()
            return Stroke(listOf(Point(start.first, start.second, 0), Point(end.first, end.second, hold)))
        }
        val t = (total * (1 + r.nextDouble(-limits.durationJitter, limits.durationJitter))).roundToLong().coerceAtLeast(1)
        val shape = if (bow && path.size == 2) {
            val offsetAmt = bowAmount(r, length, limits.bowFraction, limits.maxBowPx)
            val c = controlPoint(start, end, offsetAmt)
            (0..CURVE_SEGMENTS).map { bezierPoint(start, c, end, it.toDouble() / CURVE_SEGMENTS) }
        } else {
            path
        }
        val endSpeed = if (t >= limits.dragMs) {
            0.0
        } else {
            r.nextDouble(limits.flingEndSpeed.start, limits.flingEndSpeed.endInclusive)
        }
        val step = pickRange(r, limits.sampleMs).coerceAtLeast(1)
        val n = ceil(t.toDouble() / step).toInt().coerceIn(1, limits.maxPoints - 1)
        val cum = cumulative(shape)
        val points = (0..n).map { i ->
            val tm = if (i == n) t else (t * i.toDouble() / n).roundToLong()
            val (x, y) = when (i) {
                0 -> start
                n -> end
                else -> at(shape, cum, cum.last() * progress(i.toDouble() / n, endSpeed))
            }
            Point(x, y, tm)
        }
        return Stroke(
            if (bounds == null) {
                points
            } else {
                points.map {
                    it.copy(
                        x = it.x.coerceIn(0.0, (bounds.first - 1).coerceAtLeast(0).toDouble()),
                        y = it.y.coerceIn(0.0, (bounds.second - 1).coerceAtLeast(0).toDouble()),
                    )
                }
            },
        )
    }

    private fun offset(r: Random, reach: Int): Int =
        if (reach <= 0) 0 else ((r.nextDouble() + r.nextDouble() - 1.0) * reach).roundToInt().coerceIn(-reach, reach)

    companion object {
        const val TAP_MS = 50L
        private const val CURVE_SEGMENTS = 32

        val Instant = GesturePacing(null)

        fun standard(random: Random = Random.Default): GesturePacing = GesturePacing(
            random = random,
            limits = Limits(
                approachMs = 15L..45L,
                pressMs = 45L..85L,
                jitterFraction = 0.12,
                maxJitterPx = 6,
                pointJitterPx = 2,
                bowFraction = 0.03,
                maxBowPx = 14.0,
            ),
        )

        fun human(random: Random = Random.Default, limits: Limits = Limits()): GesturePacing =
            GesturePacing(random, limits)

        fun forPace(pace: OperationPace, random: Random = Random.Default): GesturePacing = when (pace) {
            OperationPace.FAST -> Instant
            OperationPace.STANDARD -> standard(random)
            OperationPace.HUMAN -> human(random)
        }

        internal fun progress(u: Double, endSpeed: Double): Double {
            val u2 = u * u
            val u3 = u2 * u
            return (-2 * u3 + 3 * u2) + endSpeed * (u3 - u2)
        }

        internal fun pickRange(r: Random, range: LongRange): Long =
            if (range.first >= range.last) range.first else r.nextLong(range.first, range.last + 1)

        private fun bowAmount(r: Random, length: Double, fraction: Double, maxPx: Double): Double {
            val mag = minOf(length * fraction, maxPx)
            val sign = if (r.nextBoolean()) 1.0 else -1.0
            return sign * r.nextDouble(mag * 0.25, mag.coerceAtLeast(1.0))
        }

        private fun controlPoint(
            a: Pair<Double, Double>,
            b: Pair<Double, Double>,
            offset: Double,
        ): Pair<Double, Double> {
            val mx = (a.first + b.first) / 2.0
            val my = (a.second + b.second) / 2.0
            val dx = b.first - a.first
            val dy = b.second - a.second
            val len = hypot(dx, dy).takeIf { it > 1e-6 } ?: return mx to my
            return (mx - dy / len * offset) to (my + dx / len * offset)
        }

        private fun bezierPoint(
            a: Pair<Double, Double>,
            c: Pair<Double, Double>,
            b: Pair<Double, Double>,
            t: Double,
        ): Pair<Double, Double> {
            val u = 1.0 - t
            val x = u * u * a.first + 2 * u * t * c.first + t * t * b.first
            val y = u * u * a.second + 2 * u * t * c.second + t * t * b.second
            return x to y
        }

        private fun lengthOf(path: List<Pair<Double, Double>>): Double = cumulative(path).last()

        private fun cumulative(path: List<Pair<Double, Double>>): DoubleArray {
            val out = DoubleArray(path.size)
            for (i in 1 until path.size) {
                out[i] = out[i - 1] + hypot(path[i].first - path[i - 1].first, path[i].second - path[i - 1].second)
            }
            return out
        }

        private fun at(path: List<Pair<Double, Double>>, cum: DoubleArray, s: Double): Pair<Double, Double> {
            var i = 1
            while (i < path.size - 1 && cum[i] < s) i++
            val seg = cum[i] - cum[i - 1]
            val f = if (seg <= 0) 1.0 else ((s - cum[i - 1]) / seg).coerceIn(0.0, 1.0)
            val (x0, y0) = path[i - 1]
            val (x1, y1) = path[i]
            return (x0 + (x1 - x0) * f) to (y0 + (y1 - y0) * f)
        }

        private fun uniform(path: List<Pair<Double, Double>>, total: Long): List<Point> {
            val cum = cumulative(path)
            val length = cum.last()
            return path.mapIndexed { i, (x, y) ->
                val t = when {
                    i == path.lastIndex -> total
                    length <= 0 -> 0L
                    else -> (total * cum[i] / length).roundToLong()
                }
                Point(x, y, t)
            }
        }
    }
}
