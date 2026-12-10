package io.github.mangi.eta.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import io.github.mangi.eta.data.model.McpAuthConfig
import io.github.mangi.eta.data.model.McpDiscoveryTruncation
import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.model.McpToolDefinition
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

@Entity(tableName = "mcp_servers")
internal data class McpServerEntity(
    @PrimaryKey val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean,
    @ColumnInfo(name = "protocol_mode") val protocolMode: String,
    @ColumnInfo(name = "authorization_type") val authorizationType: String,
    @ColumnInfo(name = "tools_json") val toolsJson: String,
    @ColumnInfo(name = "enabled_tool_names_json") val enabledToolNamesJson: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "sort_order") val sortOrder: Int,
    @ColumnInfo(name = "last_refreshed_at") val lastRefreshedAt: Long?,
    @ColumnInfo(name = "last_protocol_version") val lastProtocolVersion: String?,
    @ColumnInfo(name = "tools_expire_at") val toolsExpireAt: Long?,
    @ColumnInfo(name = "tools_truncation_reason") val toolsTruncationReason: String? = null,
    @ColumnInfo(name = "preset_id") val presetId: String = "",
    @ColumnInfo(name = "auth_config_json") val authConfigJson: String = "",
    @ColumnInfo(name = "approval_overrides_json") val approvalOverridesJson: String = "",
)

private val mcpJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

internal fun McpServerSetting.toEntity(): McpServerEntity = McpServerEntity(
    id = id,
    name = name,
    url = url,
    enabled = enabled,
    protocolMode = protocolMode,
    authorizationType = authorizationType,
    toolsJson = mcpJson.encodeToString(ListSerializer(McpToolDefinition.serializer()), tools),
    enabledToolNamesJson = mcpJson.encodeToString(SetSerializer(String.serializer()), enabledToolNames),
    createdAt = createdAt,
    sortOrder = sortOrder,
    lastRefreshedAt = lastRefreshedAt,
    lastProtocolVersion = lastProtocolVersion,
    toolsExpireAt = toolsExpireAt,
    toolsTruncationReason = toolsTruncationReason?.wireValue,
    presetId = presetId,
    authConfigJson = if (authConfig == McpAuthConfig()) {
        ""
    } else {
        mcpJson.encodeToString(McpAuthConfig.serializer(), authConfig)
    },
    approvalOverridesJson = if (approvalOverrides.isEmpty()) {
        ""
    } else {
        mcpJson.encodeToString(MapSerializer(String.serializer(), Boolean.serializer()), approvalOverrides)
    },
)

internal fun McpServerEntity.toDomain(): McpServerSetting = McpServerSetting(
    id = id,
    name = name,
    url = url,
    enabled = enabled,
    protocolMode = protocolMode,
    authorizationType = authorizationType,
    tools = runCatching {
        mcpJson.decodeFromString(ListSerializer(McpToolDefinition.serializer()), toolsJson)
    }.getOrDefault(emptyList()),
    enabledToolNames = runCatching {
        mcpJson.decodeFromString(SetSerializer(String.serializer()), enabledToolNamesJson)
    }.getOrDefault(emptySet()),
    createdAt = createdAt,
    sortOrder = sortOrder,
    lastRefreshedAt = lastRefreshedAt,
    lastProtocolVersion = lastProtocolVersion,
    toolsExpireAt = toolsExpireAt,
    toolsTruncationReason = McpDiscoveryTruncation.fromWireValue(toolsTruncationReason),
    presetId = presetId,
    authConfig = authConfigJson.takeIf { it.isNotBlank() }?.let { raw ->
        runCatching { mcpJson.decodeFromString(McpAuthConfig.serializer(), raw) }.getOrNull()
    } ?: McpAuthConfig(),
    approvalOverrides = approvalOverridesJson.takeIf { it.isNotBlank() }?.let { raw ->
        runCatching {
            mcpJson.decodeFromString(MapSerializer(String.serializer(), Boolean.serializer()), raw)
        }.getOrNull()
    } ?: emptyMap(),
)
