package io.github.icexxl.etax.enhance.mcp.oauth

import io.github.mangi.eta.agent.model.provider.AgentHttpClient
import io.github.mangi.eta.data.model.McpAuthConfig
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal data class McpOAuthSetup(
    val serverUrl: String,
    val resource: String,
    val asMetadata: AuthorizationServerMetadata,
    val clientId: String,
    val clientSecret: String,
    val scope: String,
    val redirectUri: String,
    val codeVerifier: String,
    val state: String,
    val authorizationUrl: String,
)

internal class McpOAuthClient(
    private val httpClient: OkHttpClient = AgentHttpClient.client,
    private val allowInsecureLoopback: Boolean = true,
) {
    private val random = SecureRandom()

    fun prepareAuthorization(
        serverUrl: String,
        authConfig: McpAuthConfig,
        redirectUri: String,
        extraRequiredScope: String? = null,
    ): McpOAuthSetup {
        val cleanUrl = validateSecureEndpoint(serverUrl, "MCP 服务器地址")
        val normalizedResourceUrl = cleanUrl.newBuilder().query(null).fragment(null).build().toString()

        val probeChallenge = probeResourceChallenge(cleanUrl)
        val prm = discoverProtectedResourceMetadata(
            mcpUrl = cleanUrl,
            explicitMetadataUrl = probeChallenge?.resourceMetadata,
        )
        val asBaseUrl = prm?.authorizationServers?.firstOrNull()
            ?: cleanUrl.originString()
        val resource = prm?.resource?.ifBlank { normalizedResourceUrl } ?: normalizedResourceUrl
        val asMeta = discoverAuthorizationServerMetadata(
            asBaseUrl = asBaseUrl,
            overrideMetadataUrl = authConfig.oauthAuthServerMetadataUrl,
        )
        val registration = if (authConfig.oauthClientId.isNotBlank()) {
            DynamicClientRegistration(clientId = authConfig.oauthClientId.trim())
        } else {
            registerClient(asMeta, redirectUri)
        }

        val scope = mergeScopes(
            userScope = authConfig.oauthScope,
            challengeScope = extraRequiredScope ?: probeChallenge?.scope,
            supportedScopes = prm?.scopesSupported?.takeIf { it.isNotEmpty() } ?: asMeta.scopesSupported,
        )
        val codeVerifier = generateCodeVerifier()
        val state = generateState()
        val authUrl = buildAuthorizationUrl(
            authorizationEndpoint = asMeta.authorizationEndpoint,
            clientId = registration.clientId,
            redirectUri = redirectUri,
            codeChallenge = computeS256Challenge(codeVerifier),
            state = state,
            scope = scope,
            resource = resource,
        )
        return McpOAuthSetup(
            serverUrl = normalizedResourceUrl,
            resource = resource,
            asMetadata = asMeta,
            clientId = registration.clientId,
            clientSecret = registration.clientSecret,
            scope = scope,
            redirectUri = redirectUri,
            codeVerifier = codeVerifier,
            state = state,
            authorizationUrl = authUrl,
        )
    }

    fun probeResourceChallenge(mcpUrl: HttpUrl): WwwAuthenticateChallenge? {
        val body = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", 1)
            .put("method", "initialize")
            .put(
                "params",
                JSONObject()
                    .put("protocolVersion", "2025-11-25")
                    .put("capabilities", JSONObject())
                    .put("clientInfo", JSONObject().put("name", "EtaX").put("version", "2.0")),
            )
            .toString()
        val req = Request.Builder()
            .url(mcpUrl)
            .post(body.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json, text/event-stream")
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (resp.code == 401 || resp.code == 403) {
                    WwwAuthenticateParser.parse(resp.header("WWW-Authenticate"))
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    fun discoverProtectedResourceMetadata(
        mcpUrl: HttpUrl,
        explicitMetadataUrl: String? = null,
    ): ProtectedResourceMetadata? {
        val candidates = buildList {
            explicitMetadataUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                raw.toHttpUrlOrNull()?.let { add(it) }
            }
            val pathSuffix = mcpUrl.encodedPath.takeIf { it.isNotBlank() && it != "/" }.orEmpty()
            val origin = mcpUrl.originHttpUrl()
            if (pathSuffix.isNotEmpty()) {
                origin.resolve("/.well-known/oauth-protected-resource$pathSuffix")?.let(::add)
            }
            origin.resolve("/.well-known/oauth-protected-resource")?.let(::add)
        }
        for (url in candidates) {
            if (!isAllowedEndpoint(url)) continue
            val json = fetchJsonObject(url) ?: continue
            val serversArray = json.optJSONArray("authorization_servers") ?: continue
            val servers = (0 until serversArray.length()).mapNotNull { idx ->
                serversArray.optString(idx).trim().takeIf { it.isNotEmpty() }
            }.filter { isAllowedEndpoint(it) }
            if (servers.isEmpty()) continue
            val scopes = jsonArrayStrings(json.optJSONArray("scopes_supported"))
            return ProtectedResourceMetadata(
                resource = json.optString("resource").trim(),
                authorizationServers = servers,
                scopesSupported = scopes,
            )
        }
        return null
    }

    fun discoverAuthorizationServerMetadata(
        asBaseUrl: String,
        overrideMetadataUrl: String = "",
    ): AuthorizationServerMetadata {
        val candidates = if (overrideMetadataUrl.isNotBlank()) {
            listOf(validateSecureEndpoint(overrideMetadataUrl, "AS Metadata URL"))
        } else {
            val base = validateSecureEndpoint(asBaseUrl, "Authorization Server 地址")
            val origin = base.originHttpUrl()
            val pathSuffix = base.encodedPath.trimEnd('/').takeIf { it.isNotEmpty() && it != "/" }.orEmpty()
            buildList {
                if (pathSuffix.isNotEmpty()) {
                    origin.resolve("/.well-known/oauth-authorization-server$pathSuffix")?.let(::add)
                    origin.resolve("/.well-known/openid-configuration$pathSuffix")?.let(::add)
                    origin.resolve("$pathSuffix/.well-known/openid-configuration")?.let(::add)
                }
                origin.resolve("/.well-known/oauth-authorization-server")?.let(::add)
                origin.resolve("/.well-known/openid-configuration")?.let(::add)
            }
        }

        for (candidate in candidates) {
            if (!isAllowedEndpoint(candidate)) continue
            val json = fetchJsonObject(candidate) ?: continue
            val authEndpoint = json.optString("authorization_endpoint").trim()
            val tokenEndpoint = json.optString("token_endpoint").trim()
            if (authEndpoint.isBlank() || tokenEndpoint.isBlank()) continue
            validateSecureEndpoint(authEndpoint, "authorization_endpoint")
            validateSecureEndpoint(tokenEndpoint, "token_endpoint")
            val regEndpoint = json.optString("registration_endpoint").trim().also { reg ->
                if (reg.isNotEmpty()) validateSecureEndpoint(reg, "registration_endpoint")
            }
            val challengeMethods = jsonArrayStrings(json.optJSONArray("code_challenge_methods_supported"))
            if (challengeMethods.isNotEmpty() && "S256" !in challengeMethods) {
                throw McpOAuthException(
                    code = "pkce_s256_unsupported",
                    message = "授权服务不支持 PKCE S256 安全校验",
                )
            }
            return AuthorizationServerMetadata(
                issuer = json.optString("issuer").trim(),
                authorizationEndpoint = authEndpoint,
                tokenEndpoint = tokenEndpoint,
                registrationEndpoint = regEndpoint,
                scopesSupported = jsonArrayStrings(json.optJSONArray("scopes_supported")),
                codeChallengeMethodsSupported = challengeMethods,
            )
        }
        throw McpOAuthException(
            code = "as_metadata_not_found",
            message = "未发现该 MCP 服务的 OAuth 2.1 授权服务器元数据，请在高级 OAuth 选项中检查 Metadata URL",
        )
    }

    fun registerClient(
        asMeta: AuthorizationServerMetadata,
        redirectUri: String,
    ): DynamicClientRegistration {
        if (asMeta.registrationEndpoint.isBlank()) {
            throw McpOAuthException(
                code = "dcr_not_supported",
                requiresDcrFallback = true,
                message = "该服务未开放动态客户端注册（DCR），请在高级 OAuth 选项中填写预注册 Client ID 或改用官方 Token",
            )
        }
        val payload = JSONObject()
            .put("client_name", "EtaX")
            .put("redirect_uris", JSONArray().put(redirectUri))
            .put("grant_types", JSONArray().put("authorization_code").put("refresh_token"))
            .put("response_types", JSONArray().put("code"))
            .put("token_endpoint_auth_method", "none")
            .toString()
        val request = Request.Builder()
            .url(validateSecureEndpoint(asMeta.registrationEndpoint, "registration_endpoint"))
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
            .build()
        httpClient.newCall(request).execute().use { resp ->
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                if (resp.code == 401 || resp.code == 403 || resp.code == 404 || resp.code == 405) {
                    throw McpOAuthException(
                        code = "dcr_rejected",
                        httpStatus = resp.code,
                        requiresDcrFallback = true,
                        message = "该服务未开放动态客户端注册（DCR，HTTP ${resp.code}），请在高级 OAuth 选项中填写预注册 Client ID 或改用官方 Token",
                    )
                }
                throw McpOAuthException(
                    code = "dcr_failed",
                    httpStatus = resp.code,
                    message = "OAuth 动态注册失败（HTTP ${resp.code}）",
                )
            }
            val json = runCatching { JSONObject(raw) }.getOrElse {
                throw McpOAuthException("dcr_invalid_json", "OAuth 动态注册响应无效")
            }
            val clientId = json.optString("client_id").trim()
            if (clientId.isBlank()) {
                throw McpOAuthException("dcr_missing_client_id", "OAuth 动态注册未返回 client_id")
            }
            return DynamicClientRegistration(
                clientId = clientId,
                clientSecret = json.optString("client_secret").trim(),
            )
        }
    }

    fun buildAuthorizationUrl(
        authorizationEndpoint: String,
        clientId: String,
        redirectUri: String,
        codeChallenge: String,
        state: String,
        scope: String,
        resource: String,
    ): String {
        val base = validateSecureEndpoint(authorizationEndpoint, "authorization_endpoint")
        val builder = base.newBuilder()
            .setQueryParameter("response_type", "code")
            .setQueryParameter("client_id", clientId)
            .setQueryParameter("redirect_uri", redirectUri)
            .setQueryParameter("code_challenge", codeChallenge)
            .setQueryParameter("code_challenge_method", "S256")
            .setQueryParameter("state", state)
        if (scope.isNotBlank()) builder.setQueryParameter("scope", scope)
        if (resource.isNotBlank()) builder.setQueryParameter("resource", resource)
        return builder.build().toString()
    }

    fun parseCallbackUrl(
        rawUrl: String,
        expectedRedirectUri: String,
        expectedState: String,
        expectedIssuer: String?,
    ): String {
        val parsed = rawUrl.trim().toHttpUrlOrNull()
            ?: throw McpOAuthException("oauth_callback_invalid", "回调链接格式无效")
        val expected = expectedRedirectUri.toHttpUrlOrNull()
        if (expected != null && parsed.encodedPath != expected.encodedPath) {
            throw McpOAuthException("oauth_callback_invalid", "回调链接路径不匹配")
        }
        val stateValues = parsed.queryParameterValues("state")
        if (stateValues.size != 1 || stateValues.single() != expectedState) {
            throw McpOAuthException("oauth_callback_invalid", "回调 state 校验失败")
        }
        parsed.queryParameter("iss")?.let { iss ->
            if (!expectedIssuer.isNullOrBlank() && iss != expectedIssuer) {
                throw McpOAuthException("oauth_callback_invalid", "回调签发方 iss 不匹配")
            }
        }
        parsed.queryParameter("error")?.let { err ->
            val desc = parsed.queryParameter("error_description").orEmpty()
            throw McpOAuthException("oauth_access_denied", "授权未通过：$err $desc".trim())
        }
        return parsed.queryParameter("code")?.takeIf { it.isNotBlank() }
            ?: throw McpOAuthException("oauth_callback_invalid", "回调链接缺少 authorization code")
    }

    fun exchangeAuthorizationCode(
        setup: McpOAuthSetup,
        code: String,
        nowMs: Long = System.currentTimeMillis(),
    ): McpOAuthState {
        val form = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("client_id", setup.clientId)
            .add("code", code)
            .add("code_verifier", setup.codeVerifier)
            .add("redirect_uri", setup.redirectUri)
            .apply {
                if (setup.resource.isNotBlank()) add("resource", setup.resource)
                if (setup.clientSecret.isNotBlank()) add("client_secret", setup.clientSecret)
            }
            .build()
        val json = postTokenForm(setup.asMetadata.tokenEndpoint, form)
        val accessToken = json.optString("access_token").trim()
        if (accessToken.isBlank()) {
            throw McpOAuthException("oauth_token_missing", "Token 接口未返回 access_token")
        }
        val expiresIn = json.optLong("expires_in", 3600L).coerceAtLeast(30L)
        return McpOAuthState(
            serverUrl = setup.serverUrl,
            resource = setup.resource,
            issuer = setup.asMetadata.issuer,
            authorizationEndpoint = setup.asMetadata.authorizationEndpoint,
            tokenEndpoint = setup.asMetadata.tokenEndpoint,
            registrationEndpoint = setup.asMetadata.registrationEndpoint,
            clientId = setup.clientId,
            clientSecret = setup.clientSecret,
            accessToken = accessToken,
            refreshToken = json.optString("refresh_token").trim(),
            expiresAt = nowMs + expiresIn * 1000L,
            grantedScopes = json.optString("scope").trim().ifBlank { setup.scope },
            redirectUri = setup.redirectUri,
        )
    }

    fun refreshAccessToken(
        current: McpOAuthState,
        nowMs: Long = System.currentTimeMillis(),
    ): McpOAuthState {
        if (current.refreshToken.isBlank()) {
            throw McpOAuthException("oauth_session_expired", "缺少 refresh_token，需要重新授权")
        }
        val form = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("client_id", current.clientId)
            .add("refresh_token", current.refreshToken)
            .apply {
                if (current.resource.isNotBlank()) add("resource", current.resource)
                if (current.clientSecret.isNotBlank()) add("client_secret", current.clientSecret)
            }
            .build()
        val json = postTokenForm(current.tokenEndpoint, form)
        val accessToken = json.optString("access_token").trim()
        if (accessToken.isBlank()) {
            throw McpOAuthException("oauth_session_expired", "刷新响应缺少 access_token，请重新授权")
        }
        val expiresIn = json.optLong("expires_in", 3600L).coerceAtLeast(30L)
        return current.copy(
            accessToken = accessToken,
            refreshToken = json.optString("refresh_token").trim().ifBlank { current.refreshToken },
            expiresAt = nowMs + expiresIn * 1000L,
            grantedScopes = json.optString("scope").trim().ifBlank { current.grantedScopes },
        )
    }

    fun generateCodeVerifier(): String {
        val bytes = ByteArray(32).also(random::nextBytes)
        return base64UrlNoPadding(bytes)
    }

    fun computeS256Challenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return base64UrlNoPadding(digest)
    }

    fun generateState(): String {
        val bytes = ByteArray(24).also(random::nextBytes)
        return base64UrlNoPadding(bytes)
    }

    private fun base64UrlNoPadding(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun postTokenForm(tokenEndpoint: String, body: FormBody): JSONObject {
        val req = Request.Builder()
            .url(validateSecureEndpoint(tokenEndpoint, "token_endpoint"))
            .post(body)
            .header("Accept", "application/json")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body.string()
            val json = runCatching { JSONObject(raw) }.getOrNull()
            if (!resp.isSuccessful) {
                val errCode = json?.optString("error").orEmpty()
                val mappedCode = if (errCode == "invalid_grant" || resp.code == 400 || resp.code == 401) {
                    "oauth_session_expired"
                } else {
                    "oauth_token_failed"
                }
                throw McpOAuthException(
                    code = mappedCode,
                    httpStatus = resp.code,
                    message = "OAuth Token 请求失败（HTTP ${resp.code}${if (errCode.isNotBlank()) " / $errCode" else ""}）",
                )
            }
            return json ?: throw McpOAuthException("oauth_invalid_response", "Token 接口响应不是有效 JSON")
        }
    }

    private fun fetchJsonObject(url: HttpUrl): JSONObject? {
        val req = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                JSONObject(resp.body.string())
            }
        }.getOrNull()
    }

    private fun mergeScopes(
        userScope: String,
        challengeScope: String?,
        supportedScopes: List<String>,
    ): String = linkedSetOf<String>().apply {
        userScope.split(' ', ',').map(String::trim).filter(String::isNotEmpty).forEach(::add)
        challengeScope.orEmpty().split(' ', ',').map(String::trim).filter(String::isNotEmpty).forEach(::add)
        if (isEmpty() && supportedScopes.isNotEmpty()) {
            supportedScopes.filter { it.isNotBlank() }.forEach(::add)
        }
    }.joinToString(" ")

    private fun validateSecureEndpoint(raw: String, label: String): HttpUrl {
        val parsed = raw.trim().toHttpUrlOrNull()
            ?: throw McpOAuthException("oauth_invalid_url", "$label 地址格式无效")
        if (!isAllowedEndpoint(parsed)) {
            throw McpOAuthException("oauth_insecure_url", "$label 必须使用 HTTPS")
        }
        return parsed
    }

    private fun isAllowedEndpoint(raw: String): Boolean =
        raw.toHttpUrlOrNull()?.let(::isAllowedEndpoint) == true

    private fun isAllowedEndpoint(url: HttpUrl): Boolean =
        url.scheme == "https" || (allowInsecureLoopback && (url.host == "127.0.0.1" || url.host == "localhost"))

    private fun HttpUrl.originString(): String {
        val defaultPort = (scheme == "https" && port == 443) || (scheme == "http" && port == 80)
        return if (defaultPort) "$scheme://$host" else "$scheme://$host:$port"
    }

    private fun HttpUrl.originHttpUrl(): HttpUrl =
        originString().toHttpUrlOrNull() ?: this

    private fun jsonArrayStrings(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { idx ->
            array.optString(idx).trim().takeIf { it.isNotEmpty() }
        }
    }

    private companion object {
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
