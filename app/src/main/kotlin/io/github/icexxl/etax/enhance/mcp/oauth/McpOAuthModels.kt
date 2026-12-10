package io.github.icexxl.etax.enhance.mcp.oauth

import kotlinx.serialization.Serializable

@Serializable
internal data class McpOAuthState(
    val serverUrl: String,
    val resource: String = "",
    val issuer: String = "",
    val authorizationEndpoint: String,
    val tokenEndpoint: String,
    val registrationEndpoint: String = "",
    val clientId: String,
    val clientSecret: String = "",
    val accessToken: String,
    val refreshToken: String = "",
    val expiresAt: Long = 0L,
    val grantedScopes: String = "",
    val redirectUri: String = "",
)

internal data class ProtectedResourceMetadata(
    val resource: String,
    val authorizationServers: List<String>,
    val scopesSupported: List<String> = emptyList(),
)

internal data class AuthorizationServerMetadata(
    val issuer: String,
    val authorizationEndpoint: String,
    val tokenEndpoint: String,
    val registrationEndpoint: String = "",
    val scopesSupported: List<String> = emptyList(),
    val codeChallengeMethodsSupported: List<String> = emptyList(),
)

internal data class DynamicClientRegistration(
    val clientId: String,
    val clientSecret: String = "",
)

internal data class McpReauthChallenge(
    val serverId: String,
    val reason: String,
    val requiredScope: String? = null,
    val timestampMs: Long = System.currentTimeMillis(),
)

internal class McpOAuthException(
    val code: String,
    override val message: String,
    val httpStatus: Int? = null,
    val requiresDcrFallback: Boolean = false,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)

internal data class WwwAuthenticateChallenge(
    val scheme: String = "Bearer",
    val resourceMetadata: String? = null,
    val scope: String? = null,
    val error: String? = null,
    val errorDescription: String? = null,
)

internal object WwwAuthenticateParser {
    private val PARAM_REGEX = Regex("""([A-Za-z0-9_.-]+)\s*=\s*(?:"([^"]*)"|([^,\s]+))""")

    fun parse(header: String?): WwwAuthenticateChallenge? {
        val raw = header?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val params = linkedMapOf<String, String>()
        PARAM_REGEX.findAll(raw).forEach { match ->
            val key = match.groupValues[1].lowercase()
            val value = match.groupValues[2].ifEmpty { match.groupValues[3] }
            params[key] = value
        }
        val scheme = raw.substringBefore(' ').ifBlank { "Bearer" }
        return WwwAuthenticateChallenge(
            scheme = scheme,
            resourceMetadata = params["resource_metadata"],
            scope = params["scope"],
            error = params["error"],
            errorDescription = params["error_description"],
        )
    }
}
