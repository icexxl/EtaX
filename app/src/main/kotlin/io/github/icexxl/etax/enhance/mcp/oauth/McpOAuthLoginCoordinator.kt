package io.github.icexxl.etax.enhance.mcp.oauth

import io.github.mangi.eta.agent.auth.LoopbackAuthorizationReceiver
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.data.model.McpAuthConfig
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class McpActiveOAuthLogin(
    val key: String,
    val displayName: String,
    val setup: McpOAuthSetup,
    val reauthReason: String? = null,
)

internal object McpOAuthLoginCoordinator {
    private val _activeLogin = MutableStateFlow<McpActiveOAuthLogin?>(null)
    val activeLoginFlow: StateFlow<McpActiveOAuthLogin?> = _activeLogin.asStateFlow()

    private class InFlightSession(
        val key: String,
        val setup: McpOAuthSetup,
        val codeDeferred: CompletableDeferred<String>,
        val controller: AgentRunController,
        val receiver: LoopbackAuthorizationReceiver,
    )

    private val activeSessions = ConcurrentHashMap<String, InFlightSession>()

    suspend fun authorize(
        key: String,
        displayName: String,
        serverUrl: String,
        authConfig: McpAuthConfig,
        targetServerId: String?,
        sessionManager: McpOAuthSessionManager = McpOAuthSessionManager.shared,
        oauthClient: McpOAuthClient = McpOAuthClient(),
        onOpenBrowser: (String) -> Unit,
    ): Result<McpOAuthState> = coroutineScope {
        cancel(key)
        runCatching {
            val existingChallenge = targetServerId?.let { sessionManager.reauthChallenge(it) }
            val prepared = withContext(Dispatchers.IO) {
                val cleanUrl = serverUrl.trim().toHttpUrlOrNull()
                    ?: throw McpOAuthException("oauth_invalid_url", "MCP 服务器地址格式无效")
                if (cleanUrl.scheme != "https" && cleanUrl.host != "127.0.0.1" && cleanUrl.host != "localhost") {
                    throw McpOAuthException("oauth_insecure_url", "MCP OAuth 服务器地址必须使用 HTTPS")
                }
                val probeChallenge = oauthClient.probeResourceChallenge(cleanUrl)
                val prm = oauthClient.discoverProtectedResourceMetadata(
                    mcpUrl = cleanUrl,
                    explicitMetadataUrl = probeChallenge?.resourceMetadata,
                )
                val asBaseUrl = prm?.authorizationServers?.firstOrNull()
                    ?: "${cleanUrl.scheme}://${cleanUrl.host}" +
                        if ((cleanUrl.scheme == "https" && cleanUrl.port == 443) ||
                            (cleanUrl.scheme == "http" && cleanUrl.port == 80)
                        ) "" else ":${cleanUrl.port}"
                val normalizedResourceUrl = cleanUrl.newBuilder().query(null).fragment(null).build().toString()
                val resource = prm?.resource?.ifBlank { normalizedResourceUrl } ?: normalizedResourceUrl
                val asMeta = oauthClient.discoverAuthorizationServerMetadata(
                    asBaseUrl = asBaseUrl,
                    overrideMetadataUrl = authConfig.oauthAuthServerMetadataUrl,
                )
                val receiver = LoopbackAuthorizationReceiver(
                    port = authConfig.oauthCallbackPort.coerceIn(0, 65535),
                    rawCallbackPath = "/oauth/callback",
                    expectedIssuer = asMeta.issuer.takeIf { it.isNotBlank() },
                )
                try {
                    val redirectUri = receiver.redirectUri
                    val registration = if (authConfig.oauthClientId.isNotBlank()) {
                        DynamicClientRegistration(clientId = authConfig.oauthClientId.trim())
                    } else {
                        oauthClient.registerClient(asMeta, redirectUri)
                    }
                    val scope = linkedSetOf<String>().apply {
                        authConfig.oauthScope.split(' ', ',').map(String::trim).filter(String::isNotEmpty).forEach(::add)
                        existingChallenge?.requiredScope.orEmpty().split(' ', ',').map(String::trim).filter(String::isNotEmpty).forEach(::add)
                        probeChallenge?.scope.orEmpty().split(' ', ',').map(String::trim).filter(String::isNotEmpty).forEach(::add)
                        if (isEmpty()) {
                            val supported = prm?.scopesSupported?.takeIf { it.isNotEmpty() } ?: asMeta.scopesSupported
                            supported.filter(String::isNotBlank).forEach(::add)
                        }
                    }.joinToString(" ")
                    val verifier = oauthClient.generateCodeVerifier()
                    val state = oauthClient.generateState()
                    val authUrl = oauthClient.buildAuthorizationUrl(
                        authorizationEndpoint = asMeta.authorizationEndpoint,
                        clientId = registration.clientId,
                        redirectUri = redirectUri,
                        codeChallenge = oauthClient.computeS256Challenge(verifier),
                        state = state,
                        scope = scope,
                        resource = resource,
                    )
                    val setup = McpOAuthSetup(
                        serverUrl = normalizedResourceUrl,
                        resource = resource,
                        asMetadata = asMeta,
                        clientId = registration.clientId,
                        clientSecret = registration.clientSecret,
                        scope = scope,
                        redirectUri = redirectUri,
                        codeVerifier = verifier,
                        state = state,
                        authorizationUrl = authUrl,
                    )
                    setup to receiver
                } catch (failure: Throwable) {
                    runCatching { receiver.close() }
                    throw failure
                }
            }

            val (setup, receiver) = prepared
            val controller = AgentRunController()
            val codeDeferred = CompletableDeferred<String>()
            val inFlight = InFlightSession(
                key = key,
                setup = setup,
                codeDeferred = codeDeferred,
                controller = controller,
                receiver = receiver,
            )
            activeSessions[key] = inFlight
            _activeLogin.value = McpActiveOAuthLogin(
                key = key,
                displayName = displayName,
                setup = setup,
                reauthReason = existingChallenge?.reason,
            )

            val loopbackJob = launch(Dispatchers.IO) {
                runCatching {
                    receiver.awaitCode(setup.state, controller)
                }.onSuccess { code ->
                    codeDeferred.complete(code)
                }.onFailure { err ->
                    if (!codeDeferred.isCompleted && activeSessions[key] === inFlight) {
                        codeDeferred.completeExceptionally(err)
                    }
                }
            }

            try {
                onOpenBrowser(setup.authorizationUrl)
                val code = codeDeferred.await()
                val tokenState = withContext(Dispatchers.IO) {
                    oauthClient.exchangeAuthorizationCode(setup, code)
                }
                if (!targetServerId.isNullOrBlank()) {
                    sessionManager.saveAuthorization(targetServerId, tokenState)
                }
                tokenState
            } finally {
                if (activeSessions[key] === inFlight) {
                    activeSessions.remove(key)
                }
                if (_activeLogin.value?.key == key) {
                    _activeLogin.value = null
                }
                controller.cancel()
                runCatching { receiver.close() }
                loopbackJob.cancel()
            }
        }
    }

    fun submitManualCallbackUrl(
        key: String,
        rawUrl: String,
        oauthClient: McpOAuthClient = McpOAuthClient(),
    ): Result<Unit> = runCatching {
        val inFlight = activeSessions[key]
            ?: throw McpOAuthException("oauth_session_missing", "当前没有等待中的 OAuth 授权会话")
        val code = oauthClient.parseCallbackUrl(
            rawUrl = rawUrl,
            expectedRedirectUri = inFlight.setup.redirectUri,
            expectedState = inFlight.setup.state,
            expectedIssuer = inFlight.setup.asMetadata.issuer.ifBlank { null },
        )
        inFlight.codeDeferred.complete(code)
    }

    fun cancel(key: String) {
        activeSessions.remove(key)?.let { session ->
            session.controller.cancel()
            runCatching { session.receiver.close() }
            session.codeDeferred.cancel()
        }
        if (_activeLogin.value?.key == key) {
            _activeLogin.value = null
        }
    }
}
