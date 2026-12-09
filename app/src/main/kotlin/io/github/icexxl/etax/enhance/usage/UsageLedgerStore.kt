/*
 * Copyright 2026 wangzan101
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.icexxl.etax.enhance.usage

import android.content.Context
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@Serializable
internal data class DailyUsageEntry(
    val date: String,
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val cachedTokens: Long = 0L,
    val reasoningTokens: Long = 0L,
    val requests: Long = 0L,
) {
    val totalTokens: Long get() = inputTokens + outputTokens
}

@Serializable
internal data class ModelUsageEntry(
    val key: String,
    val providerName: String,
    val modelId: String,
    val source: String,
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val cachedTokens: Long = 0L,
    val reasoningTokens: Long = 0L,
    val requests: Long = 0L,
) {
    val totalTokens: Long get() = inputTokens + outputTokens
}

@Serializable
internal data class StepTimingAggregate(
    val operation: String,
    val count: Long = 0L,
    val totalMs: Long = 0L,
    val maxMs: Long = 0L,
) {
    val avgMs: Long get() = if (count > 0L) totalMs / count else 0L
}

@Serializable
internal data class UsageLedgerSnapshot(
    val daily: List<DailyUsageEntry> = emptyList(),
    val models: List<ModelUsageEntry> = emptyList(),
    val stepTimings: List<StepTimingAggregate> = emptyList(),
    val updatedAtEpochMs: Long = 0L,
)

/**
 * All-source token & latency ledger persisted atomically in `filesDir/etax_usage_ledger_v1.json`.
 * Tracks main chat, title generation, context compaction, speech refinement, subagents,
 * OpenClaw channel turns, and GUI step execution timings.
 *
 * Ported & adapted from wangzan101/mika UsageLedger.kt (Apache-2.0).
 */
internal class UsageLedgerEngine(
    private val fileProvider: () -> File?,
    private val todayProvider: () -> String = { LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE) },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    @Volatile
    private var loaded = false
    private val _snapshot = MutableStateFlow(UsageLedgerSnapshot())
    val snapshotFlow: StateFlow<UsageLedgerSnapshot> = _snapshot.asStateFlow()

    fun current(): UsageLedgerSnapshot {
        ensureLoaded()
        return _snapshot.value
    }

    fun reload() {
        synchronized(lock) {
            loaded = false
            ensureLoadedLocked()
        }
    }

    fun recordUsage(
        providerName: String,
        modelId: String,
        source: String,
        inputTokens: Int,
        outputTokens: Int,
        cachedTokens: Int = 0,
        reasoningTokens: Int = 0,
        requestIncrement: Long = 1L,
    ) {
        val cleanIn = inputTokens.coerceAtLeast(0).toLong()
        val cleanOut = outputTokens.coerceAtLeast(0).toLong()
        val cleanCache = cachedTokens.coerceAtLeast(0).toLong()
        val cleanReason = reasoningTokens.coerceAtLeast(0).toLong()
        if (cleanIn == 0L && cleanOut == 0L && cleanCache == 0L && cleanReason == 0L && requestIncrement <= 0L) {
            return
        }
        val date = todayProvider()
        val safeProvider = providerName.trim().ifBlank { "Unknown" }
        val safeModel = modelId.trim().ifBlank { "unknown" }
        val safeSource = source.trim().ifBlank { "chat" }
        val modelKey = "$safeSource|$safeProvider|$safeModel"

        update { prev ->
            val dailyMap = prev.daily.associateByTo(linkedMapOf()) { it.date }
            val existingDay = dailyMap[date] ?: DailyUsageEntry(date = date)
            dailyMap[date] = existingDay.copy(
                inputTokens = existingDay.inputTokens + cleanIn,
                outputTokens = existingDay.outputTokens + cleanOut,
                cachedTokens = existingDay.cachedTokens + cleanCache,
                reasoningTokens = existingDay.reasoningTokens + cleanReason,
                requests = existingDay.requests + requestIncrement.coerceAtLeast(0L),
            )
            val trimmedDaily = dailyMap.values
                .sortedBy { it.date }
                .takeLast(MAX_DAILY_RETENTION)

            val modelMap = prev.models.associateByTo(linkedMapOf()) { it.key }
            val existingModel = modelMap[modelKey] ?: ModelUsageEntry(
                key = modelKey,
                providerName = safeProvider,
                modelId = safeModel,
                source = safeSource,
            )
            modelMap[modelKey] = existingModel.copy(
                inputTokens = existingModel.inputTokens + cleanIn,
                outputTokens = existingModel.outputTokens + cleanOut,
                cachedTokens = existingModel.cachedTokens + cleanCache,
                reasoningTokens = existingModel.reasoningTokens + cleanReason,
                requests = existingModel.requests + requestIncrement.coerceAtLeast(0L),
            )
            val sortedModels = modelMap.values
                .sortedByDescending { it.totalTokens }

            prev.copy(
                daily = trimmedDaily,
                models = sortedModels,
                updatedAtEpochMs = clock(),
            )
        }
    }

    fun recordStepTiming(operation: String, elapsedMs: Long) {
        val op = operation.trim()
        if (op.isEmpty()) return
        val duration = elapsedMs.coerceAtLeast(0L)
        update { prev ->
            val map = prev.stepTimings.associateByTo(linkedMapOf()) { it.operation }
            val existing = map[op] ?: StepTimingAggregate(operation = op)
            map[op] = existing.copy(
                count = existing.count + 1L,
                totalMs = existing.totalMs + duration,
                maxMs = maxOf(existing.maxMs, duration),
            )
            prev.copy(
                stepTimings = map.values.sortedByDescending { it.totalMs },
                updatedAtEpochMs = clock(),
            )
        }
    }

    fun clear() {
        update {
            UsageLedgerSnapshot(updatedAtEpochMs = clock())
        }
    }

    private fun update(transform: (UsageLedgerSnapshot) -> UsageLedgerSnapshot) {
        synchronized(lock) {
            ensureLoadedLocked()
            val next = transform(_snapshot.value)
            _snapshot.value = next
            persistLocked(next)
        }
    }

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(lock) { ensureLoadedLocked() }
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        val file = runCatching { fileProvider() }.getOrNull()
        if (file == null) {
            loaded = true
            return
        }
        val parsed = if (file.isFile) {
            runCatching {
                json.decodeFromString<UsageLedgerSnapshot>(file.readText(Charsets.UTF_8))
            }.onFailure { err ->
                AndroidAgentLogger.warnThrottled("usage_ledger_load_failed") {
                    "Failed to load usage ledger: type=${err.safeLogType()}"
                }
            }.getOrNull()
        } else {
            null
        }
        _snapshot.value = parsed ?: UsageLedgerSnapshot()
        loaded = true
    }

    private fun persistLocked(snapshot: UsageLedgerSnapshot) {
        val file = runCatching { fileProvider() }.getOrNull() ?: return
        runCatching {
            val parent = file.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            val payload = json.encodeToString(snapshot)
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(payload, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(payload, Charsets.UTF_8)
                tmp.delete()
            }
        }.onFailure { err ->
            AndroidAgentLogger.warnThrottled("usage_ledger_save_failed") {
                "Failed to persist usage ledger: type=${err.safeLogType()}"
            }
        }
    }

    companion object {
        private const val MAX_DAILY_RETENTION = 90
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}

internal object UsageLedgerStore {
    private const val FILE_NAME = "etax_usage_ledger_v1.json"

    @Volatile
    private var appFilesDir: File? = null

    private val engine = UsageLedgerEngine({ appFilesDir?.let { File(it, FILE_NAME) } })

    val snapshotFlow: StateFlow<UsageLedgerSnapshot>
        get() = engine.snapshotFlow

    fun init(context: Context) {
        val dir = context.applicationContext.filesDir
        if (dir != null && dir != appFilesDir) {
            appFilesDir = dir
            engine.reload()
        }
    }

    fun current(): UsageLedgerSnapshot = engine.current()

    fun recordUsage(
        providerName: String,
        modelId: String,
        source: String,
        inputTokens: Int,
        outputTokens: Int,
        cachedTokens: Int = 0,
        reasoningTokens: Int = 0,
        requestIncrement: Long = 1L,
    ) = engine.recordUsage(
        providerName = providerName,
        modelId = modelId,
        source = source,
        inputTokens = inputTokens,
        outputTokens = outputTokens,
        cachedTokens = cachedTokens,
        reasoningTokens = reasoningTokens,
        requestIncrement = requestIncrement,
    )

    fun recordStepTiming(operation: String, elapsedMs: Long) =
        engine.recordStepTiming(operation, elapsedMs)

    fun clear() = engine.clear()
}
