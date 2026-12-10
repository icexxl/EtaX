package io.github.icexxl.etax.enhance.mcp

import io.github.mangi.eta.data.model.McpAuthorizationType
import io.github.mangi.eta.data.model.McpSecretPlacement
import io.github.mangi.eta.data.model.McpServerSetting

internal sealed interface McpAuthMaterial {
    data object None : McpAuthMaterial
    data class Header(val name: String, val value: String) : McpAuthMaterial
    data class Query(val name: String, val value: String) : McpAuthMaterial
}

internal interface McpAuthResolver {
    fun resolve(): McpAuthMaterial

    /** Only OAuth implementations return true after refreshing an expired/rejected token. */
    fun onUnauthorized(rejectedMaterial: McpAuthMaterial, wwwAuthenticate: String?): Boolean = false

    fun onForbidden(wwwAuthenticate: String?) {}
}

internal object McpAuthLifecycle {
    @Volatile
    var onServerAuthReset: (String) -> Unit = {}

    @Volatile
    var oauthResolverFactory: ((McpServerSetting) -> McpAuthResolver?)? = null

    @Volatile
    var isOAuthReadyForRun: ((String) -> Boolean)? = null
}

internal open class McpAuthRequiredException(
    val serverId: String,
    val requiredScope: String?,
    message: String,
) : IllegalStateException(message)

internal class StaticMcpAuthResolver(
    private val material: McpAuthMaterial,
) : McpAuthResolver {
    override fun resolve(): McpAuthMaterial = material

    companion object {
        fun from(
            server: McpServerSetting,
            secret: String?,
        ): StaticMcpAuthResolver {
            val trimmed = secret?.trim().orEmpty()
            if (trimmed.isEmpty()) return StaticMcpAuthResolver(McpAuthMaterial.None)
            val resolved = when (server.authorizationType) {
                McpAuthorizationType.BEARER -> {
                    val token = trimmed.removePrefix("Bearer ").removePrefix("bearer ").trim()
                    if (token.isEmpty()) {
                        McpAuthMaterial.None
                    } else {
                        McpAuthMaterial.Header("Authorization", "Bearer $token")
                    }
                }

                McpAuthorizationType.API_KEY -> when (server.authConfig.placement) {
                    McpSecretPlacement.QUERY -> {
                        val paramName = server.authConfig.paramName.trim().ifBlank { "key" }
                        McpAuthMaterial.Query(paramName, trimmed)
                    }

                    McpSecretPlacement.HEADER -> {
                        val headerName = server.authConfig.paramName.trim().ifBlank { "Authorization" }
                        val prefix = server.authConfig.valuePrefix
                        val value = if (prefix.isNotEmpty() && !trimmed.startsWith(prefix)) {
                            "$prefix$trimmed"
                        } else {
                            trimmed
                        }
                        McpAuthMaterial.Header(headerName, value)
                    }
                }

                McpAuthorizationType.OAUTH2 -> McpAuthMaterial.None
                else -> McpAuthMaterial.None
            }
            return StaticMcpAuthResolver(resolved)
        }
    }
}
