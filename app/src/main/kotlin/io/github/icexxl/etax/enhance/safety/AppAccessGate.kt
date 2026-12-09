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

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import org.json.JSONObject

/**
 * Enforces per-package blacklist across app launch, screen observation, and GUI gestures.
 */
internal object AppAccessGate {
    const val CODE_APP_ACCESS_DENIED = "APP_ACCESS_DENIED"

    fun checkPackageJson(
        packageName: String?,
        action: String,
        isBlocked: (String) -> Boolean = AppAccessStore::isBlocked,
    ): String? {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty() || !isBlocked(pkg)) return null
        return deniedJson(pkg, action)
    }

    fun checkPackageToolResult(
        packageName: String?,
        action: String,
        isBlocked: (String) -> Boolean = AppAccessStore::isBlocked,
    ): AgentModelClient.ToolResult? {
        val json = checkPackageJson(packageName, action, isBlocked) ?: return null
        return AgentModelClient.ToolResult(content = json)
    }

    fun deniedJson(packageName: String, action: String = ""): String =
        JSONObject()
            .put("ok", false)
            .put("code", CODE_APP_ACCESS_DENIED)
            .put("access_denied", true)
            .put("package_name", packageName)
            .apply {
                if (action.isNotBlank()) put("action", action)
            }
            .put(
                "message",
                "应用 $packageName 已被用户在「应用访问控制」中限制访问，禁止读取界面、截图或执行操作。",
            )
            .toString()
}
