/*
 * Copyright 2026 wangzan101
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.icexxl.etax.enhance.safety

import android.content.Context
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Per-package access control blacklist persisted atomically to `filesDir/etax_app_access.json`.
 * Ported & adapted from wangzan101/mika AppAccess.kt (Apache-2.0).
 */
internal class AppAccessRegistry(
    private val fileProvider: () -> File?,
) {
    private val lock = Any()
    @Volatile
    private var loaded = false
    private val _blockedPackages = MutableStateFlow<Set<String>>(emptySet())
    val blockedPackagesFlow: StateFlow<Set<String>> = _blockedPackages.asStateFlow()

    fun isBlocked(packageName: String?): Boolean {
        val normalized = normalize(packageName) ?: return false
        ensureLoaded()
        return normalized in _blockedPackages.value
    }

    fun blockedPackages(): Set<String> {
        ensureLoaded()
        return _blockedPackages.value
    }

    fun setBlocked(packageName: String, blocked: Boolean) {
        val normalized = normalize(packageName) ?: return
        synchronized(lock) {
            ensureLoadedLocked()
            val updated = _blockedPackages.value.toMutableSet()
            val changed = if (blocked) updated.add(normalized) else updated.remove(normalized)
            if (!changed) return
            val snapshot = updated.toSortedSet()
            _blockedPackages.value = snapshot
            persistLocked(snapshot)
        }
    }

    fun replaceAll(packages: Collection<String>) {
        synchronized(lock) {
            loaded = true
            val snapshot = packages.mapNotNull(::normalize).toSortedSet()
            _blockedPackages.value = snapshot
            persistLocked(snapshot)
        }
    }

    fun reload() {
        synchronized(lock) {
            loaded = false
            ensureLoadedLocked()
        }
    }

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(lock) {
            ensureLoadedLocked()
        }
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
                val root = JSONObject(file.readText(Charsets.UTF_8))
                val arr = root.optJSONArray(KEY_BLOCKED) ?: JSONArray()
                buildSet {
                    for (i in 0 until arr.length()) {
                        normalize(arr.optString(i))?.let(::add)
                    }
                }
            }.onFailure { err ->
                AndroidAgentLogger.warnThrottled("app_access_load_failed") {
                    "Failed to load app access store: type=${err.safeLogType()}"
                }
            }.getOrDefault(emptySet())
        } else {
            emptySet()
        }
        _blockedPackages.value = parsed.toSortedSet()
        loaded = true
    }

    private fun persistLocked(packages: Set<String>) {
        val file = runCatching { fileProvider() }.getOrNull() ?: return
        runCatching {
            val parent = file.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            val payload = JSONObject()
                .put(KEY_BLOCKED, JSONArray(packages.toList()))
                .toString()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(payload, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(payload, Charsets.UTF_8)
                tmp.delete()
            }
        }.onFailure { err ->
            AndroidAgentLogger.warnThrottled("app_access_save_failed") {
                "Failed to persist app access store: type=${err.safeLogType()}"
            }
        }
    }

    private fun normalize(packageName: String?): String? =
        packageName?.trim()?.takeIf { it.isNotEmpty() }

    private companion object {
        const val KEY_BLOCKED = "blocked"
    }
}

internal object AppAccessStore {
    private const val FILE_NAME = "etax_app_access.json"

    @Volatile
    private var appFilesDir: File? = null

    private val registry = AppAccessRegistry { resolveStorageFile() }

    val blockedPackagesFlow: StateFlow<Set<String>>
        get() = registry.blockedPackagesFlow

    fun init(context: Context) {
        val dir = context.applicationContext.filesDir
        if (dir != null && dir != appFilesDir) {
            appFilesDir = dir
            registry.reload()
        }
    }

    fun isBlocked(packageName: String?): Boolean = registry.isBlocked(packageName)

    fun blockedPackages(): Set<String> = registry.blockedPackages()

    fun setBlocked(packageName: String, blocked: Boolean) = registry.setBlocked(packageName, blocked)

    internal fun setBlockedForTest(packages: Set<String>) = registry.replaceAll(packages)

    private fun resolveStorageFile(): File? =
        appFilesDir?.let { File(it, FILE_NAME) }
}
