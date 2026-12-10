package io.github.mangi.eta.data.repository

import android.content.Context
import androidx.room.withTransaction
import io.github.icexxl.etax.enhance.mcp.McpAuthLifecycle
import io.github.icexxl.etax.enhance.mcp.McpAuthMaterial
import io.github.icexxl.etax.enhance.mcp.McpAuthResolver
import io.github.icexxl.etax.enhance.mcp.StaticMcpAuthResolver
import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.toDomain
import io.github.mangi.eta.data.db.toEntity
import io.github.mangi.eta.data.model.McpAuthorizationType
import io.github.mangi.eta.data.model.McpServerSetting
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

internal object McpServerRepository {
    @Volatile
    private lateinit var applicationContext: Context

    fun init(context: Context) {
        if (!::applicationContext.isInitialized) {
            applicationContext = context.applicationContext
        }
    }

    fun serversFlow(): Flow<List<McpServerSetting>> = dao().serversFlowRows().map { rows ->
        val db = EtaDatabase.get(context())
        db.withTransaction {
            val serverDao = db.mcpServerDao()
            rows.map { serverDao.restoreServer(it).toDomain() }
        }
    }

    suspend fun servers(): List<McpServerSetting> = dao().servers().map { it.toDomain() }

    suspend fun enabledServers(): List<McpServerSetting> = servers().filter(McpServerSetting::enabled)

    suspend fun serverById(id: String): McpServerSetting? = dao().serverById(id)?.toDomain()

    suspend fun add(server: McpServerSetting, bearerToken: String): McpServerSetting {
        val added = server.copy(
            id = server.id.ifBlank { UUID.randomUUID().toString() },
            sortOrder = (servers().maxOfOrNull { it.sortOrder } ?: -1) + 1,
        )
        val secretStore = secrets()
        if (added.authorizationType != McpAuthorizationType.OAUTH2) {
            updateSecret(secretStore, added, bearerToken)
        }
        try {
            dao().insert(added.toEntity())
        } catch (failure: Throwable) {
            runCatching {
                McpAuthLifecycle.onServerAuthReset(added.id)
                secretStore.clear(added.id)
            }
            throw failure
        }
        return added
    }

    suspend fun update(server: McpServerSetting, bearerToken: String? = null) {
        val previous = requireNotNull(serverById(server.id)) {
            AppStrings.get(R.string.repo_err_mcp_server_not_found, "MCP 服务器不存在")
        }
        val authModeChanged = previous.authorizationType != server.authorizationType
        val changesSecret = bearerToken != null || authModeChanged ||
            (previous.authorizationType != McpAuthorizationType.NONE &&
                server.authorizationType == McpAuthorizationType.NONE)
        val secretStore = if (changesSecret) secrets() else null
        val previousSecret = secretStore?.secret(server.id)
        val previousOAuthJson = secretStore?.oauthStateJson(server.id)
        val updated = if (bearerToken != null || authModeChanged) {
            server.copy(lastProtocolVersion = null, toolsExpireAt = null)
        } else {
            server
        }
        if (changesSecret && secretStore != null) {
            updateSecret(secretStore, updated, bearerToken)
        }
        try {
            require(dao().update(updated.toEntity()) == 1) {
                AppStrings.get(R.string.repo_err_mcp_server_not_found, "MCP 服务器不存在")
            }
        } catch (failure: Throwable) {
            if (changesSecret && secretStore != null) runCatching {
                restoreSecret(secretStore, previous, previousSecret, previousOAuthJson)
            }
            throw failure
        }
    }

    suspend fun setToolApprovalOverride(
        serverId: String,
        toolName: String,
        override: Boolean?,
    ) {
        val server = requireNotNull(serverById(serverId)) {
            AppStrings.get(R.string.repo_err_mcp_server_not_found, "MCP 服务器不存在")
        }
        val nextOverrides = server.approvalOverrides.toMutableMap()
        if (override == null) {
            nextOverrides.remove(toolName)
        } else {
            nextOverrides[toolName] = override
        }
        update(server.copy(approvalOverrides = nextOverrides))
    }

    suspend fun setToolEnabled(serverId: String, toolName: String, enabled: Boolean) {
        val server = requireNotNull(serverById(serverId)) {
            AppStrings.get(R.string.repo_err_mcp_server_not_found, "MCP 服务器不存在")
        }
        val names = server.enabledToolNames.toMutableSet()
        if (enabled) names += toolName else names -= toolName
        update(server.copy(enabledToolNames = names))
    }

    suspend fun setAllToolsEnabled(serverId: String, enabled: Boolean) {
        val server = requireNotNull(serverById(serverId)) {
            AppStrings.get(R.string.repo_err_mcp_server_not_found, "MCP 服务器不存在")
        }
        val names = if (enabled) server.tools.mapTo(linkedSetOf()) { it.name } else emptySet()
        update(server.copy(enabledToolNames = names))
    }

    suspend fun setAllServersToolsEnabled(enabled: Boolean) {
        servers().forEach { server ->
            val names = if (enabled) server.tools.mapTo(linkedSetOf()) { it.name } else emptySet()
            if (names != server.enabledToolNames) {
                update(server.copy(enabledToolNames = names))
            }
        }
    }

    suspend fun delete(serverId: String) {
        val previous = requireNotNull(serverById(serverId)) {
            AppStrings.get(R.string.repo_err_mcp_server_not_found, "MCP 服务器不存在")
        }
        McpAuthLifecycle.onServerAuthReset(serverId)
        val secretStore = secrets()
        val previousSecret = secretStore.secret(serverId)
        val previousOAuthJson = secretStore.oauthStateJson(serverId)
        secretStore.clear(serverId)
        try {
            require(dao().delete(serverId) == 1) {
                AppStrings.get(R.string.repo_err_mcp_server_not_found, "MCP 服务器不存在")
            }
        } catch (failure: Throwable) {
            runCatching { restoreSecret(secretStore, previous, previousSecret, previousOAuthJson) }
            throw failure
        }
    }

    fun bearerToken(serverId: String): String? = secrets().bearerToken(serverId)

    fun secret(serverId: String): String? = secrets().secret(serverId)

    fun oauthStateJson(serverId: String): String? = secrets().oauthStateJson(serverId)

    fun setOAuthStateJson(serverId: String, json: String) {
        secrets().setOAuthStateJson(serverId, json)
    }

    fun clearOAuthState(serverId: String) {
        secrets().clearOAuthState(serverId)
    }

    fun resolveAuthResolver(server: McpServerSetting): McpAuthResolver = when (server.authorizationType) {
        McpAuthorizationType.OAUTH2 ->
            McpAuthLifecycle.oauthResolverFactory?.invoke(server)
                ?: StaticMcpAuthResolver(McpAuthMaterial.None)
        McpAuthorizationType.API_KEY ->
            StaticMcpAuthResolver.from(server, secret(server.id))
        McpAuthorizationType.BEARER ->
            StaticMcpAuthResolver.from(server, secret(server.id))
        else -> StaticMcpAuthResolver(McpAuthMaterial.None)
    }

    private fun updateSecret(
        secretStore: McpSecretStore,
        server: McpServerSetting,
        secret: String?,
    ) {
        when (server.authorizationType) {
            McpAuthorizationType.BEARER -> {
                McpAuthLifecycle.onServerAuthReset(server.id)
                secretStore.setBearerToken(server.id, secret.orEmpty())
            }
            McpAuthorizationType.API_KEY -> {
                McpAuthLifecycle.onServerAuthReset(server.id)
                secretStore.setSecret(server.id, secret.orEmpty())
            }
            McpAuthorizationType.OAUTH2 -> {
                secretStore.clearStaticCredentials(server.id)
            }
            else -> {
                McpAuthLifecycle.onServerAuthReset(server.id)
                secretStore.clear(server.id)
            }
        }
    }

    private fun restoreSecret(
        secretStore: McpSecretStore,
        server: McpServerSetting,
        secret: String?,
        oauthJson: String?,
    ) {
        when (server.authorizationType) {
            McpAuthorizationType.OAUTH2 -> {
                if (!oauthJson.isNullOrBlank()) secretStore.setOAuthStateJson(server.id, oauthJson)
                else secretStore.clear(server.id)
            }
            McpAuthorizationType.BEARER -> secretStore.setBearerToken(server.id, secret.orEmpty())
            McpAuthorizationType.API_KEY -> secretStore.setSecret(server.id, secret.orEmpty())
            else -> secretStore.clear(server.id)
        }
    }

    private fun dao() = EtaDatabase.get(context()).mcpServerDao()

    private fun secrets() = McpSecretStore(context())

    private fun context(): Context {
        check(::applicationContext.isInitialized) {
            "McpServerRepository.init(context) must be called in Application.onCreate()"
        }
        return applicationContext
    }
}
