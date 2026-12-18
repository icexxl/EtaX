package io.github.mangi.eta.agent.voice.ui

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Shader
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.RoundedCorner
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.isActive
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

internal const val ASSISTANT_EDGE_ARRIVAL_MS = 220L
private const val BOTTOM_REVEAL_SECONDS = 0.20f
private const val WAKE_BLOOM_FADE_END_SECONDS = 0.64f

private val edgeArrivalSeconds = ASSISTANT_EDGE_ARRIVAL_MS / 1000f
private val bottomRevealEndSeconds = edgeArrivalSeconds + BOTTOM_REVEAL_SECONDS
private val wakeHandoffSeconds = bottomRevealEndSeconds
private val entranceDurationSeconds = WAKE_BLOOM_FADE_END_SECONDS

private val streamerEasing = CubicBezierEasing(0.20f, 0f, 0.12f, 1f)
private val bottomRevealEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

private val wakeCenterAuroraCore = GeminiBlue.copy(alpha = 0.42f)
private val wakeCenterAuroraMid = GeminiViolet.copy(alpha = 0.24f)
private val wakeCenterAuroraOuter = GeminiRose.copy(alpha = 0.12f)

private val geminiHalfTrackGradientArgb = intArrayOf(
    GeminiBlue.copy(alpha = 0.92f).toArgb(),
    GeminiSky.copy(alpha = 0.92f).toArgb(),
    GeminiViolet.copy(alpha = 0.94f).toArgb(),
    GeminiRose.copy(alpha = 0.90f).toArgb(),
    GeminiWarm.copy(alpha = 0.65f).toArgb(),
)

private val bottomRimGradientArgb = intArrayOf(
    GeminiBlue.copy(alpha = 0f).toArgb(),
    GeminiBlue.copy(alpha = 0.86f).toArgb(),
    GeminiViolet.copy(alpha = 0.92f).toArgb(),
    GeminiRose.copy(alpha = 0.90f).toArgb(),
    GeminiWarm.copy(alpha = 0.80f).toArgb(),
    GeminiSky.copy(alpha = 0f).toArgb(),
)

private val bottomLobePalettes = listOf(
    listOf(GeminiBlue.copy(alpha = 0.62f), Color.Transparent),
    listOf(GeminiViolet.copy(alpha = 0.54f), Color.Transparent),
    listOf(GeminiRose.copy(alpha = 0.56f), Color.Transparent),
    listOf(GeminiSky.copy(alpha = 0.50f), Color.Transparent),
)

@Composable
private fun rememberBottomCornerRadiiPx(): Pair<Float, Float> {
    val context = LocalContext.current
    val fallbackPx = with(LocalDensity.current) { 36.dp.toPx() }
    return remember(context, fallbackPx) {
        val display = (context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
            ?.getDisplay(Display.DEFAULT_DISPLAY)
        val bottomLeft = display?.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)
            ?.radius?.takeIf { it > 0 }?.toFloat() ?: fallbackPx
        val bottomRight = display?.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT)
            ?.radius?.takeIf { it > 0 }?.toFloat() ?: fallbackPx
        bottomLeft to bottomRight
    }
}

/**
 * Pixel Gemini 风格的底部对称极光唤醒与实时声场边光：
 * 唤醒瞬间从底部中央向左右两侧屏幕真实圆角同步展开四色极光流光，
 * 在文本态轻盈退场并把视觉焦点交给发光悬浮输入胶囊，在语音态持续随麦克风电平柔和呼吸。
 */
@Composable
internal fun EtaAssistantEdgeGlow(
    active: Boolean,
    onEntranceFinished: () -> Unit,
    modifier: Modifier = Modifier,
    level: () -> Float = { 0f },
) {
    var entranceNotified by remember { mutableStateOf(false) }
    var firstWakeComplete by remember { mutableStateOf(false) }
    val entranceFinished by rememberUpdatedState(onEntranceFinished)
    val currentLevel by rememberUpdatedState(level)
    val (bottomLeftRadiusPx, bottomRightRadiusPx) = rememberBottomCornerRadiiPx()

    val opacity by animateFloatAsState(
        targetValue = if (active || !firstWakeComplete) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (active || !firstWakeComplete) 140 else 260,
            easing = FastOutSlowInEasing,
        ),
        label = "assistant_edge_glow",
    )
    var seconds by remember { mutableFloatStateOf(0f) }
    var voiceEnvelope by remember { mutableFloatStateOf(0f) }
    val clock = remember { longArrayOf(0L) }

    val fullTrackPath = remember { Path() }
    val segmentPath = remember { Path() }
    val cradleRimPath = remember { Path() }
    val pathMeasure = remember { PathMeasure() }
    val haloStrokePaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
    }
    val coreStrokePaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
    }

    LaunchedEffect(active) {
        if (!active && firstWakeComplete) return@LaunchedEffect
        while (isActive) {
            withFrameNanos { now ->
                if (clock[0] == 0L) clock[0] = now
                seconds = (now - clock[0]) / 1_000_000_000f
                val targetEnergy = if (active) currentLevel().coerceIn(0f, 1f) else 0f
                val smoothing = if (targetEnergy > voiceEnvelope) 0.26f else 0.08f
                voiceEnvelope += (targetEnergy - voiceEnvelope) * smoothing
                if (!entranceNotified && seconds >= wakeHandoffSeconds) {
                    entranceNotified = true
                    entranceFinished()
                }
                if (!firstWakeComplete && seconds >= entranceDurationSeconds) {
                    firstWakeComplete = true
                }
            }
            if (!active && firstWakeComplete && opacity <= 0.01f) break
        }
    }

    Canvas(modifier.fillMaxSize()) {
        val alpha = opacity
        if (alpha <= 0f || size.width <= 0f || size.height <= 0f) return@Canvas
        val width = size.width
        val height = size.height
        val hardware = drawContext.canvas.nativeCanvas.isHardwareAccelerated
        val wakeEntry = !firstWakeComplete && height > width
        val inset = 1.5f * density
        val cornerR = (bottomRightRadiusPx - inset).coerceIn(12f * density, minOf(width, height) * 0.22f)
        val cornerL = (bottomLeftRadiusPx - inset).coerceIn(12f * density, minOf(width, height) * 0.22f)

        // 1. 底部中央 Gemini 四色对称极光唤醒绽放：向两侧底角与弧形边框同步舒展。
        if (wakeEntry && seconds < entranceDurationSeconds) {
            val bloom = streamerEasing.transform((seconds / wakeHandoffSeconds).coerceIn(0f, 1f))
            val fadeOut = 1f - ((seconds - wakeHandoffSeconds) /
                (entranceDurationSeconds - wakeHandoffSeconds)).coerceIn(0f, 1f)
            val bloomCenter = Offset(width * 0.5f, height + 18f * density)
            val bloomRadius = (width * (0.28f + 0.52f * bloom)).coerceAtLeast(1f)

            withTransform({ scale(scaleX = 1.25f, scaleY = 0.72f, pivot = bloomCenter) }) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colorStops = arrayOf(
                            0f to wakeCenterAuroraCore,
                            0.42f to wakeCenterAuroraMid,
                            0.76f to wakeCenterAuroraOuter,
                            1f to Color.Transparent,
                        ),
                        center = bloomCenter,
                        radius = bloomRadius,
                    ),
                    center = bloomCenter,
                    radius = bloomRadius,
                    alpha = alpha * fadeOut * (0.45f + 0.55f * bloom),
                )
            }

            val sideClimb = 64f * density
            val headPos = FloatArray(2)
            for (isRight in booleanArrayOf(false, true)) {
                fullTrackPath.reset()
                fullTrackPath.moveTo(width * 0.5f, height - inset)
                if (isRight) {
                    fullTrackPath.lineTo(width - inset - cornerR, height - inset)
                    fullTrackPath.arcTo(
                        width - inset - cornerR * 2f,
                        height - inset - cornerR * 2f,
                        width - inset,
                        height - inset,
                        90f,
                        -90f,
                        false,
                    )
                    fullTrackPath.lineTo(width - inset, height - inset - cornerR - sideClimb)
                } else {
                    fullTrackPath.lineTo(inset + cornerL, height - inset)
                    fullTrackPath.arcTo(
                        inset,
                        height - inset - cornerL * 2f,
                        inset + cornerL * 2f,
                        height - inset,
                        90f,
                        90f,
                        false,
                    )
                    fullTrackPath.lineTo(inset, height - inset - cornerL - sideClimb)
                }

                pathMeasure.setPath(fullTrackPath, false)
                val totalLength = pathMeasure.length
                val headDist = (totalLength * bloom).coerceAtMost(totalLength)
                segmentPath.reset()
                if (headDist > 1f && pathMeasure.getSegment(0f, headDist, segmentPath, true)) {
                    pathMeasure.getPosTan(headDist, headPos, null)
                    val ribbonShader = LinearGradient(
                        width * 0.5f,
                        height - inset,
                        if (isRight) width - inset else inset,
                        height - inset - sideClimb,
                        geminiHalfTrackGradientArgb,
                        floatArrayOf(0f, 0.28f, 0.58f, 0.84f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                    drawIntoCanvas { canvas ->
                        val native = canvas.nativeCanvas
                        haloStrokePaint.shader = ribbonShader
                        haloStrokePaint.strokeWidth = 14f * density
                        haloStrokePaint.maskFilter = if (hardware) {
                            BlurMaskFilter(10f * density, BlurMaskFilter.Blur.NORMAL)
                        } else {
                            null
                        }
                        haloStrokePaint.alpha = (alpha * fadeOut * (if (hardware) 0.58f else 0.22f) * 255f)
                            .toInt().coerceIn(0, 255)
                        native.drawPath(segmentPath, haloStrokePaint)

                        coreStrokePaint.shader = ribbonShader
                        coreStrokePaint.strokeWidth = 3.0f * density
                        coreStrokePaint.alpha = (alpha * fadeOut * 0.90f * 255f)
                            .toInt().coerceIn(0, 255)
                        native.drawPath(segmentPath, coreStrokePaint)
                    }
                }
            }
        }

        // 2. 底部 Gemini 四色流光温床与双侧圆角柔光托底。
        val bottomEntry = if (wakeEntry) {
            bottomRevealEasing.transform(
                ((seconds - edgeArrivalSeconds * 0.55f) / (BOTTOM_REVEAL_SECONDS * 1.15f)).coerceIn(0f, 1f),
            )
        } else {
            1f
        }
        if (bottomEntry <= 0f) return@Canvas

        val slowDrift = sin(seconds * 0.95f) * 0.045f
        val secondaryDrift = cos(seconds * 0.68f) * 0.03f
        val voiceLift = voiceEnvelope * 0.38f
        val glowHeight = (88f + 34f * voiceEnvelope) * density * (0.72f + 0.28f * bottomEntry)

        val centersX = floatArrayOf(
            (0.14f + slowDrift) * width,
            (0.39f - secondaryDrift) * width,
            (0.64f + secondaryDrift) * width,
            (0.86f - slowDrift * 0.8f) * width,
        )
        val radiiRatio = floatArrayOf(0.32f, 0.38f, 0.36f, 0.30f)

        for (index in bottomLobePalettes.indices) {
            val center = Offset(centersX[index], height + glowHeight * 0.12f)
            val horizontalRadius = (width * radiiRatio[index]).coerceAtLeast(glowHeight)
            val lobeAlpha = (alpha * bottomEntry * (0.76f + voiceLift)).coerceIn(0f, 1f)
            withTransform({ scale(horizontalRadius / glowHeight.coerceAtLeast(1f), 1f, pivot = center) }) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = bottomLobePalettes[index],
                        center = center,
                        radius = glowHeight.coerceAtLeast(1f),
                    ),
                    center = center,
                    radius = glowHeight.coerceAtLeast(1f),
                    alpha = lobeAlpha,
                )
            }
        }

        // 贴合底部与左右圆角的 Gemini 呼吸边光。
        val rimClimb = (22f + 26f * voiceEnvelope) * density * bottomEntry
        cradleRimPath.reset()
        cradleRimPath.moveTo(inset, height - inset - cornerL - rimClimb)
        cradleRimPath.lineTo(inset, height - inset - cornerL)
        cradleRimPath.arcTo(
            inset,
            height - inset - cornerL * 2f,
            inset + cornerL * 2f,
            height - inset,
            180f,
            -90f,
            false,
        )
        cradleRimPath.lineTo(width - inset - cornerR, height - inset)
        cradleRimPath.arcTo(
            width - inset - cornerR * 2f,
            height - inset - cornerR * 2f,
            width - inset,
            height - inset,
            90f,
            -90f,
            false,
        )
        cradleRimPath.lineTo(width - inset, height - inset - cornerR - rimClimb)

        val shimmerShift = sin(seconds * 1.35f) * width * 0.12f
        val rimShader = LinearGradient(
            shimmerShift,
            height,
            width + shimmerShift,
            height,
            bottomRimGradientArgb,
            floatArrayOf(0f, 0.18f, 0.42f, 0.64f, 0.84f, 1f),
            Shader.TileMode.CLAMP,
        )
        val rimBreath = 0.46f + 0.12f * sin(seconds * 2.1f) + 0.34f * voiceEnvelope
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            if (hardware) {
                haloStrokePaint.shader = rimShader
                haloStrokePaint.strokeWidth = (8.5f + 4.5f * voiceEnvelope) * density
                haloStrokePaint.maskFilter = BlurMaskFilter(8f * density, BlurMaskFilter.Blur.NORMAL)
                haloStrokePaint.alpha = (alpha * bottomEntry * rimBreath * 0.65f * 255f).toInt().coerceIn(0, 255)
                native.drawPath(cradleRimPath, haloStrokePaint)
            }
            coreStrokePaint.shader = rimShader
            coreStrokePaint.strokeWidth = (2.2f + 0.9f * voiceEnvelope) * density
            coreStrokePaint.alpha = (alpha * bottomEntry * rimBreath * 0.88f * 255f).toInt().coerceIn(0, 255)
            native.drawPath(cradleRimPath, coreStrokePaint)
        }
    }
}
