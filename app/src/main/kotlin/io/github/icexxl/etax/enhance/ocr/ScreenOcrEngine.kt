/*
 * Copyright 2026 wangzan101
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.icexxl.etax.enhance.ocr

import android.graphics.Bitmap
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import io.github.mangi.eta.core.AndroidAgentLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 离线 ML Kit 中英并行 OCR 引擎（运行在 Dispatchers.IO，负责回收传入的位图副本）。
 * Ported from wangzan101/mika PhoneOcr.kt (Apache-2.0).
 */
internal object ScreenOcrEngine {
    private const val OCR_TIMEOUT_MS = 6_000L

    private val chinese: TextRecognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }
    private val latin: TextRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    fun readBlocking(
        bitmap: Bitmap,
        timeoutMs: Long = OCR_TIMEOUT_MS,
    ): List<OcrTextLine> {
        return try {
            runBlocking(Dispatchers.IO) {
                withTimeoutOrNull(timeoutMs) {
                    read(bitmap)
                } ?: emptyList()
            }
        } catch (throwable: Throwable) {
            AndroidAgentLogger.warn("ScreenOcrEngine failed: type=${throwable.javaClass.simpleName}")
            emptyList()
        } finally {
            if (!bitmap.isRecycled) {
                runCatching { bitmap.recycle() }
            }
        }
    }

    suspend fun read(bitmap: Bitmap): List<OcrTextLine> = withContext(Dispatchers.IO) {
        val width = bitmap.width
        val height = bitmap.height
        val recognizers = try {
            listOf(chinese, latin)
        } catch (throwable: Throwable) {
            if (!bitmap.isRecycled) runCatching { bitmap.recycle() }
            throw throwable
        }
        val image = try {
            InputImage.fromBitmap(bitmap, 0)
        } catch (throwable: Throwable) {
            if (!bitmap.isRecycled) runCatching { bitmap.recycle() }
            throw throwable
        }
        suspendCancellableCoroutine { continuation ->
            val remaining = AtomicInteger(recognizers.size)
            val succeeded = AtomicInteger(0)
            val lines = Collections.synchronizedList(mutableListOf<OcrTextLine>())

            fun finish(result: Text?) {
                if (result != null) succeeded.incrementAndGet()
                result?.textBlocks?.forEach { block ->
                    block.lines.forEach { line ->
                        val box = line.boundingBox ?: return@forEach
                        val value = line.text.trim()
                        if (value.isNotEmpty()) {
                            lines += OcrTextLine(
                                text = value,
                                left = ScreenTreeQuality.normalizeCoord(box.left, width),
                                top = ScreenTreeQuality.normalizeCoord(box.top, height),
                                right = ScreenTreeQuality.normalizeCoord(box.right, width),
                                bottom = ScreenTreeQuality.normalizeCoord(box.bottom, height),
                                confidence = line.confidence.takeIf { it > 0f },
                            )
                        }
                    }
                }
                if (remaining.decrementAndGet() == 0) {
                    val complete = lines.toList()
                    if (!bitmap.isRecycled) runCatching { bitmap.recycle() }
                    if (continuation.isActive) {
                        if (succeeded.get() == 0) {
                            continuation.resumeWithException(IllegalStateException("text recognition failed"))
                        } else {
                            continuation.resume(complete)
                        }
                    }
                }
            }

            for (recognizer in recognizers) {
                try {
                    val task: Task<Text> = recognizer.process(image)
                    task.addOnCompleteListener { done ->
                        if (!done.isSuccessful) {
                            AndroidAgentLogger.debug {
                                "ScreenOcrEngine recognizer failed: ${done.exception?.javaClass?.simpleName}"
                            }
                        }
                        finish(if (done.isSuccessful) done.result else null)
                    }
                } catch (throwable: Throwable) {
                    AndroidAgentLogger.debug {
                        "ScreenOcrEngine invoke failed: ${throwable.javaClass.simpleName}"
                    }
                    finish(null)
                }
            }
        }
    }
}
