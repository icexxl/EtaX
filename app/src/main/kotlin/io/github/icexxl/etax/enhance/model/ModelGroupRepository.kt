/*
 * Copyright 2026 wangzan101
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.icexxl.etax.enhance.model

import android.content.Context
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.model.enabledModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
internal data class ModelGroupMember(
    val providerId: String,
    val modelId: String,
)

@Serializable
internal data class ModelGroup(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val members: List<ModelGroupMember> = emptyList(),
    val enabled: Boolean = true,
)

@Serializable
internal data class LightweightRoutingConfig(
    val enabled: Boolean = false,
    val titleModelId: String? = null,
    val compactionModelId: String? = null,
    val subagentModelId: String? = null,
)

@Serializable
internal data class ModelGroupsState(
    val groups: List<ModelGroup> = emptyList(),
    val activeGroupId: String? = null,
    val lightweightRouting: LightweightRoutingConfig = LightweightRoutingConfig(),
)

/**
 * Atomic file-backed registry for failover [ModelGroup]s and [LightweightRoutingConfig].
 * Stored outside Room in `filesDir/etax_model_groups.json` to keep schema v30 untouched.
 *
 * Ported & adapted from wangzan101/mika ModelGroup.kt (Apache-2.0).
 */
internal class ModelGroupStore(
    private val fileProvider: () -> File?,
) {
    private val lock = Any()
    @Volatile
    private var loaded = false
    private val _state = MutableStateFlow(ModelGroupsState())
    val stateFlow: StateFlow<ModelGroupsState> = _state.asStateFlow()

    fun current(): ModelGroupsState {
        ensureLoaded()
        return _state.value
    }

    fun reload() {
        synchronized(lock) {
            loaded = false
            ensureLoadedLocked()
        }
    }

    fun upsertGroup(group: ModelGroup) {
        update { state ->
            val cleanMembers = group.members
                .filter { it.providerId.isNotBlank() && it.modelId.isNotBlank() }
                .distinctBy { it.providerId to it.modelId }
            val normalized = group.copy(name = group.name.trim().ifBlank { "Model Group" }, members = cleanMembers)
            val existingIndex = state.groups.indexOfFirst { it.id == normalized.id }
            val nextGroups = if (existingIndex >= 0) {
                state.groups.toMutableList().apply { set(existingIndex, normalized) }
            } else {
                state.groups + normalized
            }
            state.copy(groups = nextGroups)
        }
    }

    fun deleteGroup(groupId: String) {
        update { state ->
            state.copy(
                groups = state.groups.filterNot { it.id == groupId },
                activeGroupId = state.activeGroupId.takeUnless { it == groupId },
            )
        }
    }

    fun setActiveGroupId(groupId: String?) {
        update { state ->
            val valid = groupId?.takeIf { id -> state.groups.any { it.id == id } }
            state.copy(activeGroupId = valid)
        }
    }

    fun setLightweightRouting(routing: LightweightRoutingConfig) {
        update { state ->
            state.copy(
                lightweightRouting = routing.copy(
                    titleModelId = routing.titleModelId?.takeIf { it.isNotBlank() },
                    compactionModelId = routing.compactionModelId?.takeIf { it.isNotBlank() },
                    subagentModelId = routing.subagentModelId?.takeIf { it.isNotBlank() },
                ),
            )
        }
    }

    fun replaceAll(
        groups: List<ModelGroup>,
        activeGroupId: String? = null,
        lightweightRouting: LightweightRoutingConfig? = null,
    ) {
        update { state ->
            val cleanGroups = groups.mapNotNull { group ->
                val members = group.members.filter { it.providerId.isNotBlank() && it.modelId.isNotBlank() }
                    .distinctBy { it.providerId to it.modelId }
                group.copy(name = group.name.trim().ifBlank { "Model Group" }, members = members)
            }
            val nextActive = activeGroupId?.takeIf { id -> cleanGroups.any { it.id == id } }
            state.copy(
                groups = cleanGroups,
                activeGroupId = nextActive,
                lightweightRouting = lightweightRouting ?: state.lightweightRouting,
            )
        }
    }

    fun pruneDeletedProvider(providerId: String) {
        if (providerId.isBlank()) return
        update { state ->
            val nextGroups = state.groups.map { group ->
                group.copy(members = group.members.filterNot { it.providerId == providerId })
            }
            state.copy(groups = nextGroups)
        }
    }

    fun pruneDeletedModels(providerId: String, deletedModelIds: Set<String>) {
        if (deletedModelIds.isEmpty()) return
        update { state ->
            val nextGroups = state.groups.map { group ->
                group.copy(
                    members = group.members.filterNot {
                        (providerId.isBlank() || it.providerId == providerId) && it.modelId in deletedModelIds
                    },
                )
            }
            val lr = state.lightweightRouting
            state.copy(
                groups = nextGroups,
                lightweightRouting = lr.copy(
                    titleModelId = lr.titleModelId?.takeUnless { it in deletedModelIds },
                    compactionModelId = lr.compactionModelId?.takeUnless { it in deletedModelIds },
                    subagentModelId = lr.subagentModelId?.takeUnless { it in deletedModelIds },
                ),
            )
        }
    }

    fun resolveFailoverCandidates(
        primaryConfig: AgentModelClient.ModelConfig,
        providers: List<ProviderSetting>,
        buildConfig: (ProviderSetting, Model) -> AgentModelClient.ModelConfig,
    ): List<AgentModelClient.ModelConfig> {
        val state = current()
        val activeGroup = state.activeGroupId
            ?.let { id -> state.groups.firstOrNull { it.id == id && it.enabled } }
            ?: state.groups.firstOrNull { group ->
                group.enabled && group.members.any { member ->
                    val resolved = providers.enabledModel(member.modelId)
                    resolved != null &&
                        resolved.provider.id == primaryConfig.providerId &&
                        resolved.model.modelId == primaryConfig.model
                }
            }
            ?: return listOf(primaryConfig)

        val result = ArrayList<AgentModelClient.ModelConfig>(activeGroup.members.size + 1)
        val seen = LinkedHashSet<Pair<String, String>>()
        result += primaryConfig
        seen += primaryConfig.providerId to primaryConfig.model

        activeGroup.members.forEach { member ->
            val resolved = providers.enabledModel(member.modelId) ?: return@forEach
            if (resolved.provider.id != member.providerId) return@forEach
            val key = resolved.provider.id to resolved.model.modelId
            if (seen.add(key)) {
                result += buildConfig(resolved.provider, resolved.model).copy(
                    systemPrompt = primaryConfig.systemPrompt,
                    terminalTools = primaryConfig.terminalTools,
                    browserTools = primaryConfig.browserTools,
                    deviceDirectTools = primaryConfig.deviceDirectTools,
                    deviceSensitiveReadTools = primaryConfig.deviceSensitiveReadTools,
                    deviceSensitiveActionTools = primaryConfig.deviceSensitiveActionTools,
                    thinkingEnabled = primaryConfig.thinkingEnabled,
                    reasoningEffort = primaryConfig.reasoningEffort,
                    autoCompactionEnabled = primaryConfig.autoCompactionEnabled,
                    subagentTools = primaryConfig.subagentTools,
                    supportsSearchSuggestions = primaryConfig.supportsSearchSuggestions,
                    hostedWebSearchEnabled = primaryConfig.hostedWebSearchEnabled,
                )
            }
        }
        return result
    }

    private fun update(transform: (ModelGroupsState) -> ModelGroupsState) {
        synchronized(lock) {
            ensureLoadedLocked()
            val updated = transform(_state.value)
            if (updated == _state.value) return
            _state.value = updated
            persistLocked(updated)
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
                json.decodeFromString<ModelGroupsState>(file.readText(Charsets.UTF_8))
            }.onFailure { err ->
                AndroidAgentLogger.warnThrottled("model_groups_load_failed") {
                    "Failed to load model groups: type=${err.safeLogType()}"
                }
            }.getOrNull()
        } else {
            null
        }
        _state.value = parsed ?: ModelGroupsState()
        loaded = true
    }

    private fun persistLocked(state: ModelGroupsState) {
        val file = runCatching { fileProvider() }.getOrNull() ?: return
        runCatching {
            val parent = file.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            val payload = json.encodeToString(state)
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(payload, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(payload, Charsets.UTF_8)
                tmp.delete()
            }
        }.onFailure { err ->
            AndroidAgentLogger.warnThrottled("model_groups_save_failed") {
                "Failed to persist model groups: type=${err.safeLogType()}"
            }
        }
    }

    companion object {
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}

internal object ModelGroupRepository {
    private const val FILE_NAME = "etax_model_groups.json"

    @Volatile
    private var appFilesDir: File? = null

    private val store = ModelGroupStore { appFilesDir?.let { File(it, FILE_NAME) } }

    val stateFlow: StateFlow<ModelGroupsState>
        get() = store.stateFlow

    fun init(context: Context) {
        val dir = context.applicationContext.filesDir
        if (dir != null && dir != appFilesDir) {
            appFilesDir = dir
            store.reload()
        }
    }

    fun current(): ModelGroupsState = store.current()

    fun upsertGroup(group: ModelGroup) = store.upsertGroup(group)

    fun deleteGroup(groupId: String) = store.deleteGroup(groupId)

    fun setActiveGroupId(groupId: String?) = store.setActiveGroupId(groupId)

    fun setLightweightRouting(routing: LightweightRoutingConfig) = store.setLightweightRouting(routing)

    fun replaceAll(
        groups: List<ModelGroup>,
        activeGroupId: String? = null,
        lightweightRouting: LightweightRoutingConfig? = null,
    ) = store.replaceAll(groups, activeGroupId, lightweightRouting)

    fun pruneDeletedProvider(providerId: String) = store.pruneDeletedProvider(providerId)

    fun pruneDeletedModels(providerId: String, deletedModelIds: Set<String>) =
        store.pruneDeletedModels(providerId, deletedModelIds)

    fun resolveFailoverCandidates(
        primaryConfig: AgentModelClient.ModelConfig,
        providers: List<ProviderSetting>,
        buildConfig: (ProviderSetting, Model) -> AgentModelClient.ModelConfig,
    ): List<AgentModelClient.ModelConfig> =
        store.resolveFailoverCandidates(primaryConfig, providers, buildConfig)

    fun lightweightTitleModelId(): String? =
        store.current().lightweightRouting.takeIf { it.enabled }?.titleModelId

    fun lightweightCompactionModelId(): String? =
        store.current().lightweightRouting.takeIf { it.enabled }?.compactionModelId

    fun lightweightSubagentModelId(): String? =
        store.current().lightweightRouting.takeIf { it.enabled }?.subagentModelId
}
