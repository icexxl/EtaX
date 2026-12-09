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

import org.json.JSONObject

/**
 * 在每次 run 内通过工具结果增量注入内置 App / 站点知识，保持首轮 System Prompt 字节稳定以保护前缀缓存。
 */
internal class RunKnowledgeInjector(
    private val store: BuiltinKnowledgeStore,
    private val maxEntriesPerRun: Int = DEFAULT_MAX_ENTRIES_PER_RUN,
    private val maxCharsPerEntry: Int = BuiltinKnowledgeStore.DEFAULT_MAX_BODY_CHARS,
) {
    private val lock = Any()
    private val injectedKeys = LinkedHashSet<String>()

    fun injectAppIfNeeded(packageName: String?, targetJson: JSONObject): Boolean {
        val entry = store.findByPackage(packageName) ?: return false
        return injectEntryIfNeeded(entry, "app_knowledge", targetJson)
    }

    fun injectSiteIfNeeded(url: String?, targetJson: JSONObject): Boolean {
        val entry = store.findByUrl(url) ?: return false
        return injectEntryIfNeeded(entry, "site_knowledge", targetJson)
    }

    fun injectIntoAppToolJson(rawJson: String, fallbackPackage: String? = null): String {
        val json = runCatching { JSONObject(rawJson) }.getOrNull() ?: return rawJson
        if (!json.optBoolean("ok", true)) return rawJson
        val pkg = json.optString("package_name")
            .ifBlank { json.optJSONObject("focus")?.optString("package").orEmpty() }
            .ifBlank { json.optJSONObject("after")?.optString("package").orEmpty() }
            .ifBlank { fallbackPackage.orEmpty() }
        return if (injectAppIfNeeded(pkg, json)) json.toString() else rawJson
    }

    fun injectIntoSiteToolJson(rawJson: String, fallbackUrl: String? = null): String {
        val json = runCatching { JSONObject(rawJson) }.getOrNull() ?: return rawJson
        if (!json.optBoolean("ok", true)) return rawJson
        val url = json.optString("final_url")
            .ifBlank { json.optString("requested_url") }
            .ifBlank { json.optString("url") }
            .ifBlank { fallbackUrl.orEmpty() }
        return if (injectSiteIfNeeded(url, json)) json.toString() else rawJson
    }

    private fun injectEntryIfNeeded(
        entry: KnowledgeEntry,
        fieldName: String,
        targetJson: JSONObject,
    ): Boolean {
        val reserved = synchronized(lock) {
            if (injectedKeys.size >= maxEntriesPerRun || entry.uniqueKey in injectedKeys) {
                false
            } else {
                injectedKeys.add(entry.uniqueKey)
                true
            }
        }
        if (!reserved) return false
        val body = store.readBody(entry, maxCharsPerEntry)
        if (body == null) {
            synchronized(lock) { injectedKeys.remove(entry.uniqueKey) }
            return false
        }
        targetJson.put(
            fieldName,
            JSONObject()
                .put("name", entry.name)
                .put("display", entry.display)
                .apply {
                    if (entry.pace.isNotBlank()) put("pace", entry.pace)
                    if (entry.description.isNotBlank()) put("summary", entry.description)
                }
                .put("guide", body),
        )
        return true
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES_PER_RUN = 3
    }
}
