/*
 * Copyright 2026 wangzan101
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.icexxl.etax.enhance.tools

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Progressive tool group controller that starts each session with compact core tools
 * and expands `gui`, `browser`, or `terminal` groups on demand via `enable_tool_group`
 * or seamlessly upon direct tool calls / history pre-detection.
 *
 * Ported & adapted from wangzan101/mika ToolGroups.kt (Apache-2.0).
 */
internal class ToolGroupsController(
    private val enabled: Boolean = true,
) {
    private val activeGroups = CopyOnWriteArraySet<String>().apply { add(GROUP_CORE) }

    fun preExpandFromRunContext(
        history: List<AgentModelClient.ConversationMessage>,
        imagesCount: Int,
        assistantScreenContext: String,
    ) {
        if (!enabled) {
            activateAll()
            return
        }
        if (imagesCount > 0 || assistantScreenContext.isNotBlank()) {
            activeGroups.add(GROUP_GUI)
        }
        history.forEach { msg ->
            if (msg.toolCallsJson.isNotBlank()) {
                runCatching { JSONArray(msg.toolCallsJson) }.getOrNull()?.let { calls ->
                    for (i in 0 until calls.length()) {
                        val callObj = calls.optJSONObject(i) ?: continue
                        val name = callObj.optJSONObject("function")?.optString("name")
                            ?.takeIf { it.isNotBlank() }
                            ?: callObj.optString("name")
                        if (name.isNotBlank()) {
                            groupForTool(name)?.let(activeGroups::add)
                        }
                    }
                }
            }
        }
    }

    fun isGroupActive(group: String): Boolean =
        !enabled || normalizeGroup(group) in activeGroups

    fun activeGroupsOrdered(): List<String> =
        if (!enabled) ALL_GROUPS_ORDERED else ALL_GROUPS_ORDERED.filter { it in activeGroups }

    fun onDirectToolCall(toolName: String): Boolean {
        val group = groupForTool(toolName) ?: return false
        return activeGroups.add(group)
    }

    fun enableGroup(args: JSONObject): AgentModelClient.ToolResult {
        val requestedRaw = args.optString("group").trim().lowercase()
        if (requestedRaw.isEmpty()) {
            return AgentModelClient.ToolResult(
                JSONObject()
                    .put("ok", false)
                    .put("code", "INVALID_ARGUMENT")
                    .put("message", "缺少参数 group（可选：gui, browser, terminal, all）")
                    .toString(),
            )
        }
        if (requestedRaw == "all") {
            val newlyActivated = ALL_GROUPS_ORDERED.filter { activeGroups.add(it) }
            return AgentModelClient.ToolResult(
                JSONObject()
                    .put("ok", true)
                    .put("requested_group", "all")
                    .put("newly_activated", JSONArray(newlyActivated))
                    .put("active_groups", JSONArray(activeGroupsOrdered()))
                    .put("unlocked_tools", JSONArray(toolsInGroups(newlyActivated)))
                    .toString(),
            )
        }
        val normalized = normalizeGroup(requestedRaw)
        if (normalized == null || normalized !in OPTIONAL_GROUPS) {
            return AgentModelClient.ToolResult(
                JSONObject()
                    .put("ok", false)
                    .put("code", "UNKNOWN_TOOL_GROUP")
                    .put("message", "未知工具组：$requestedRaw（可选：gui, browser, terminal, all）")
                    .toString(),
            )
        }
        val newlyActivated = activeGroups.add(normalized)
        return AgentModelClient.ToolResult(
            JSONObject()
                .put("ok", true)
                .put("requested_group", normalized)
                .put("newly_activated", newlyActivated)
                .put("active_groups", JSONArray(activeGroupsOrdered()))
                .put("unlocked_tools", JSONArray(TOOL_GROUPS_MAP[normalized].orEmpty()))
                .put("note", "从下一轮对话起，上述工具定义将加入可用工具列表，现在即可按需调用。")
                .toString(),
        )
    }

    fun filterTools(allTools: JSONArray): JSONArray {
        if (!enabled) return allTools
        val active = activeGroups
        return JSONArray().also { filtered ->
            for (i in 0 until allTools.length()) {
                val obj = allTools.optJSONObject(i) ?: continue
                val name = obj.optJSONObject("function")?.optString("name").orEmpty()
                val ownerGroup = groupForTool(name)
                if (ownerGroup == null || ownerGroup in active) {
                    filtered.put(obj)
                }
            }
        }
    }

    private fun activateAll() {
        activeGroups.addAll(ALL_GROUPS_ORDERED)
    }

    private fun toolsInGroups(groups: Collection<String>): List<String> =
        groups.flatMap { TOOL_GROUPS_MAP[it].orEmpty() }

    companion object {
        const val TOOL_NAME = "enable_tool_group"
        const val GROUP_CORE = "core"
        const val GROUP_GUI = "gui"
        const val GROUP_BROWSER = "browser"
        const val GROUP_TERMINAL = "terminal"

        val ALL_GROUPS_ORDERED = listOf(GROUP_CORE, GROUP_GUI, GROUP_BROWSER, GROUP_TERMINAL)
        val OPTIONAL_GROUPS = setOf(GROUP_GUI, GROUP_BROWSER, GROUP_TERMINAL)

        private val GUI_TOOLS = listOf(
            "observe_screen", "present_to_user", "release_gui",
            "tap", "tap_area", "tap_element",
            "long_press", "long_press_element",
            "swipe", "scroll", "scroll_element", "set_wheel", "do_steps",
            "type_text", "input_text", "replace_text", "clear_text",
            "set_clipboard", "get_clipboard", "paste_text", "press_key",
            "wait_for_text", "wait_for_package", "open_system_panel",
            "search_apps", "launch_app", "open_uri",
        )

        private val BROWSER_TOOLS = listOf(
            "browser_use", "web_search", "fetch_url",
        )

        private val TERMINAL_TOOLS = listOf(
            "terminal", "terminal_job", "terminal_daemon", "run_command",
            "read_image", "read_file", "write_file", "edit_file", "stat_file",
            "list_directory", "glob_files", "grep_files",
        )

        private val TOOL_GROUPS_MAP: Map<String, List<String>> = mapOf(
            GROUP_GUI to GUI_TOOLS,
            GROUP_BROWSER to BROWSER_TOOLS,
            GROUP_TERMINAL to TERMINAL_TOOLS,
        )

        private val TOOL_TO_GROUP: Map<String, String> = buildMap {
            TOOL_GROUPS_MAP.forEach { (group, names) ->
                names.forEach { name -> put(name, group) }
            }
        }

        fun groupForTool(toolName: String): String? = TOOL_TO_GROUP[toolName]

        fun normalizeGroup(raw: String): String? = when (raw.trim().lowercase()) {
            "core", "base" -> GROUP_CORE
            "gui", "device", "ui", "screen" -> GROUP_GUI
            "browser", "web", "net" -> GROUP_BROWSER
            "terminal", "shell", "files", "fs", "linux" -> GROUP_TERMINAL
            else -> null
        }
    }
}
