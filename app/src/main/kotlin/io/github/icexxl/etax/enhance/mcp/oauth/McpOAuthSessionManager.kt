package io.github.icexxl.etax.enhance.mcp.oauth

import io.github.icexxl.etax.enhance.mcp.McpAuthLifecycle
import io.github.icexxl.etax.enhance.mcp.McpAuthMaterial
import io.github.icexxl.etax.enhance.mcp.McpAuthRequiredException
import io.github.icexxl.etax.enhance.mcp.McpAuthResolver
import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.repository.McpServerRepository
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json

internal interface McpOAuthStateStorage {
    fun read(serverId: String): McpOAuthState?
    fun write(serverId: String, state: McpOAuthState)
    fun delete(serverId: String)
}

internal object RepositoryMcpOAuthStateStorage : McpOAuthStateStorage {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override fun read(serverId: String): McpOAuthState? {
        val raw = McpServerRepository.oauthStateJson(serverId) ?: return null
        return runCatching { json.decodeFromString(McpOAuthState.serializer(), raw) }.getOrNull()
    }

    override fun write(serverId: String, state: McpOAuthState) {
        val encoded = json.encodeToString(McpOAuthState.serializer(), state)
        McpServerRepository.setOAuthStateJson(serverId, encoded)
    }

    override fun delete(serverId: String) {
        McpServerRepository.clearOAuthState(serverId)
    }
}

internal class McpOAuthSessionManager(
    private val storage: McpOAuthStateStorage = RepositoryMcpOAuthStateStorage,
    private val oauthClient: McpOAuthClient = McpOAuthClient(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private class Session {
        val stateLock = ReentrantLock()
        val refreshLock = ReentrantLock()
        var generation = 0L
    }

    private val sessions = ConcurrentHashMap<String, Session>()
    private val _reauthChallenges = MutableStateFlow<Map<String, McpReauthChallenge>>(emptyMap())
    val reauthChallengesFlow: StateFlow<Map<String, McpReauthChallenge>> = _reauthChallenges.asStateFlow()

    fun isAuthorized(serverId: String): Boolean {
        if (serverId.isBlank()) return false
        val session = session(serverId)
        val hasState = session.stateLock.withLock {
            storage.read(serverId)?.accessToken?.isNotBlank() == true
        }
        return hasState && !_reauthChallenges.value.containsKey(serverId)
    }

    fun reauthChallenge(serverId: String): McpReauthChallenge? = _reauthChallenges.value[serverId]

    fun saveAuthorization(serverId: String, state: McpOAuthState) {
        if (serverId.isBlank()) return
        val session = session(serverId)
        session.stateLock.withLock {
            ++session.generation
            storage.write(serverId, state)
        }
        clearReauthChallenge(serverId)
    }

    fun resolveAccessToken(
        serverId: String,
        rejectedAccessToken: String? = null,
    ): String {
        val session = session(serverId)
        return session.refreshLock.withLock {
            val (generation, state) = session.stateLock.withLock {
                session.generation to (storage.read(serverId)
                    ?: throw McpAuthRequiredException(
                        serverId = serverId,
                        requiredScope = null,
                        message = "尚未授权该 MCP 服务，请先完成 OAuth 登录",
                    ))
            }
            if (state.accessToken.isBlank()) {
                throw McpAuthRequiredException(
                    serverId = serverId,
                    requiredScope = null,
                    message = "OAuth Access Token 缺失，请重新授权",
                )
            }
            val rejected = rejectedAccessToken != null && rejectedAccessToken == state.accessToken
            val currentNow = now()
            val expiresSoon = state.expiresAt > 0L && state.expiresAt <= currentNow + REFRESH_MARGIN_MS
            if (!rejected && !expiresSoon) {
                return@withLock state.accessToken
            }
            if (state.refreshToken.isBlank()) {
                invalidate(serverId, session, generation, "登录已过期，缺少 refresh_token", null)
                throw McpAuthRequiredException(serverId, null, "OAuth 会话已过期，请重新授权")
            }
            val refreshed = try {
                oauthClient.refreshAccessToken(state, nowMs = currentNow)
            } catch (error: McpOAuthException) {
                if (error.code == "oauth_session_expired") {
                    invalidate(serverId, session, generation, error.message, null)
                }
                throw McpAuthRequiredException(serverId, null, error.message)
            }
            val accepted = session.stateLock.withLock {
                if (session.generation != generation) {
                    false
                } else {
                    storage.write(serverId, refreshed)
                    true
                }
            }
            if (!accepted) {
                throw McpAuthRequiredException(serverId, null, "OAuth 会话已注销或变更，请重新授权")
            }
            clearReauthChallenge(serverId)
            refreshed.accessToken
        }
    }

    fun markReauthRequired(
        serverId: String,
        reason: String,
        requiredScope: String? = null,
    ) {
        if (serverId.isBlank()) return
        val challenge = McpReauthChallenge(
            serverId = serverId,
            reason = reason,
            requiredScope = requiredScope?.takeIf { it.isNotBlank() },
            timestampMs = now(),
        )
        _reauthChallenges.value = _reauthChallenges.value + (serverId to challenge)
    }

    fun clearReauthChallenge(serverId: String) {
        if (serverId.isBlank()) return
        if (_reauthChallenges.value.containsKey(serverId)) {
            _reauthChallenges.value = _reauthChallenges.value - serverId
        }
    }

    fun forget(serverId: String) {
        if (serverId.isBlank()) return
        val session = session(serverId)
        session.stateLock.withLock {
            ++session.generation
            storage.delete(serverId)
        }
        clearReauthChallenge(serverId)
    }

    fun resolverFor(server: McpServerSetting): McpAuthResolver = OAuthMcpAuthResolver(server.id, this)

    private fun invalidate(
        serverId: String,
        session: Session,
        expectedGeneration: Long,
        reason: String,
        requiredScope: String?,
    ) {
        session.stateLock.withLock {
            if (session.generation != expectedGeneration) return
            val existing = storage.read(serverId)
            if (existing != null) {
                storage.write(serverId, existing.copy(accessToken = "", refreshToken = "", expiresAt = 0L))
            }
            ++session.generation
        }
        markReauthRequired(serverId, reason, requiredScope)
    }

    private fun session(serverId: String): Session {
        require(serverId.isNotBlank()) { "serverId is blank" }
        return sessions.computeIfAbsent(serverId) { Session() }
    }

    internal class OAuthMcpAuthResolver(
        private val serverId: String,
        private val manager: McpOAuthSessionManager,
    ) : McpAuthResolver {
        override fun resolve(): McpAuthMaterial {
            val token = manager.resolveAccessToken(serverId)
            return McpAuthMaterial.Header("Authorization", "Bearer $token")
        }

        override fun onUnauthorized(
            rejectedMaterial: McpAuthMaterial,
            wwwAuthenticate: String?,
        ): Boolean {
            val rejectedToken = (rejectedMaterial as? McpAuthMaterial.Header)
                ?.value
                ?.removePrefix("Bearer ")
                ?.trim()
                ?.takeIf { it.isNotBlank() }
            val challenge = WwwAuthenticateParser.parse(wwwAuthenticate)
            return runCatching {
                manager.resolveAccessToken(serverId, rejectedAccessToken = rejectedToken)
            }.onFailure { err ->
                manager.markReauthRequired(
                    serverId = serverId,
                    reason = err.message ?: "HTTP 401 授权失效",
                    requiredScope = challenge?.scope,
                )
            }.isSuccess
        }

        override fun onForbidden(wwwAuthenticate: String?) {
            val challenge = WwwAuthenticateParser.parse(wwwAuthenticate) ?: return
            if (challenge.error == "insufficient_scope" || !challenge.scope.isNullOrBlank()) {
                manager.markReauthRequired(
                    serverId = serverId,
                    reason = challenge.errorDescription?.ifBlank { null } ?: "权限范围不足（insufficient_scope）",
                    requiredScope = challenge.scope,
                )
            }
        }
    }

    companion object {
        private const val REFRESH_MARGIN_MS = 60_000L

        val shared: McpOAuthSessionManager by lazy {
            McpOAuthSessionManager().also { manager ->
                McpAuthLifecycle.onServerAuthReset = { serverId -> manager.forget(serverId) }
                McpAuthLifecycle.oauthResolverFactory = { server -> manager.resolverFor(server) }
                McpAuthLifecycle.isOAuthReadyForRun = { serverId -> manager.isAuthorized(serverId) }
            }
        }

        fun ensureInitialized() {
            shared
        }
    }
}
