/*
 * Copyright 2026 wangzan101
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.icexxl.etax.enhance.knowledge

import android.content.Context
import io.github.mangi.eta.core.AndroidAgentLogger
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Locale

internal data class KnowledgeEntry(
    val kind: String,
    val name: String,
    val display: String,
    val packages: List<String>,
    val domains: List<String>,
    val aliases: List<String>,
    val pace: String,
    val description: String,
    val path: String,
) {
    val isCareful: Boolean get() = pace.equals("careful", ignoreCase = true)
    val uniqueKey: String get() = "$kind:$name"
}

/**
 * 78 份内置 App/站点使用指南索引与按需正文读取器。
 * Ported & adapted from wangzan101/mika KnowledgeIndex.kt (Apache-2.0).
 */
internal class BuiltinKnowledgeStore(
    private val readAsset: (String) -> String?,
) {
    private val entries: List<KnowledgeEntry> by lazy { loadIndex() }
    private val packageMap: Map<String, KnowledgeEntry> by lazy {
        buildMap {
            for (entry in this@BuiltinKnowledgeStore.entries) {
                for (pkg in entry.packages) {
                    val trimmed = pkg.trim()
                    if (trimmed.isNotEmpty() && !containsKey(trimmed)) {
                        put(trimmed, entry)
                    }
                }
            }
        }
    }
    private val domainMap: Map<String, KnowledgeEntry> by lazy {
        buildMap {
            for (entry in this@BuiltinKnowledgeStore.entries) {
                for (domain in entry.domains) {
                    val normalized = normalizeHost(domain)
                    if (normalized.isNotEmpty() && !containsKey(normalized)) {
                        put(normalized, entry)
                    }
                }
            }
        }
    }

    fun allEntries(): List<KnowledgeEntry> = entries

    fun findByPackage(packageName: String?): KnowledgeEntry? {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty()) return null
        return packageMap[pkg]
    }

    fun findByHost(host: String?): KnowledgeEntry? {
        val normalized = normalizeHost(host.orEmpty())
        if (normalized.isEmpty()) return null
        domainMap[normalized]?.let { return it }
        var candidate = normalized
        while (true) {
            val dot = candidate.indexOf('.')
            if (dot < 0 || dot >= candidate.lastIndex) break
            candidate = candidate.substring(dot + 1)
            domainMap[candidate]?.let { return it }
        }
        return null
    }

    fun findByUrl(url: String?): KnowledgeEntry? {
        val host = extractHost(url.orEmpty())
        return findByHost(host)
    }

    fun isCarefulPackage(packageName: String?): Boolean =
        findByPackage(packageName)?.isCareful == true

    fun isCarefulHost(host: String?): Boolean =
        findByHost(host)?.isCareful == true

    fun isCarefulUrl(url: String?): Boolean =
        findByUrl(url)?.isCareful == true

    fun readBody(entry: KnowledgeEntry, maxChars: Int = DEFAULT_MAX_BODY_CHARS): String? {
        val raw = readAsset("$ASSET_ROOT/${entry.path}") ?: return null
        val body = stripFrontmatter(raw).trim()
        if (body.isEmpty()) return null
        return if (body.length <= maxChars) {
            body
        } else {
            body.take(maxChars) + "\n…(已截断)"
        }
    }

    private fun loadIndex(): List<KnowledgeEntry> {
        val raw = readAsset("$ASSET_ROOT/index.json") ?: return emptyList()
        return runCatching {
            val root = JSONObject(raw)
            val array = root.optJSONArray("entries") ?: return emptyList()
            buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    add(
                        KnowledgeEntry(
                            kind = obj.optString("kind"),
                            name = obj.optString("name"),
                            display = obj.optString("display"),
                            packages = obj.optJSONArray("packages").toStringList(),
                            domains = obj.optJSONArray("domains").toStringList(),
                            aliases = obj.optJSONArray("aliases").toStringList(),
                            pace = obj.optString("pace"),
                            description = obj.optString("description"),
                            path = obj.optString("path"),
                        ),
                    )
                }
            }
        }.onFailure { throwable ->
            AndroidAgentLogger.warn("BuiltinKnowledgeStore loadIndex failed: ${throwable.javaClass.simpleName}")
        }.getOrDefault(emptyList())
    }

    companion object {
        const val ASSET_ROOT = "etax-knowledge"
        const val DEFAULT_MAX_BODY_CHARS = 2_000

        @Volatile
        private var cachedInstance: BuiltinKnowledgeStore? = null

        fun fromAssets(context: Context): BuiltinKnowledgeStore {
            cachedInstance?.let { return it }
            val appContext = context.applicationContext
            return synchronized(this) {
                cachedInstance ?: BuiltinKnowledgeStore { assetPath ->
                    runCatching {
                        appContext.assets.open(assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
                    }.getOrNull()
                }.also { cachedInstance = it }
            }
        }

        internal fun cachedOrNull(): BuiltinKnowledgeStore? = cachedInstance

        internal fun extractHost(url: String): String {
            val trimmed = url.trim()
            if (trimmed.isEmpty()) return ""
            val uriHost = runCatching { URI(trimmed).host }.getOrNull()
            if (!uriHost.isNullOrBlank()) return normalizeHost(uriHost)
            val afterScheme = trimmed.substringAfter("://", trimmed)
            val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
            val hostPort = authority.substringAfterLast('@')
            return normalizeHost(hostPort.substringBefore(':'))
        }

        internal fun normalizeHost(host: String): String =
            host.trim().lowercase(Locale.ROOT).trimEnd('.')

        internal fun stripFrontmatter(markdown: String): String {
            val normalized = markdown.replace("\r\n", "\n")
            if (!normalized.startsWith("---\n") && normalized != "---") return markdown
            val closeIndex = normalized.indexOf("\n---", startIndex = 3)
            if (closeIndex < 0) return markdown
            val afterDash = closeIndex + 4
            val bodyStart = when {
                afterDash < normalized.length && normalized[afterDash] == '\n' -> afterDash + 1
                else -> afterDash
            }
            return if (bodyStart <= normalized.length) normalized.substring(bodyStart) else ""
        }

        private fun JSONArray?.toStringList(): List<String> {
            if (this == null) return emptyList()
            return buildList(length()) {
                for (i in 0 until length()) {
                    val value = optString(i).trim()
                    if (value.isNotEmpty()) add(value)
                }
            }
        }
    }
}
