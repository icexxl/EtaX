package io.github.icexxl.etax.enhance.mcp.catalog

import io.github.mangi.eta.data.model.McpAuthConfig
import io.github.mangi.eta.data.model.McpAuthorizationType
import io.github.mangi.eta.data.model.McpProtocolMode

internal enum class McpConnectorCategory {
    ALL,
    PRODUCTIVITY,
    LIFE_TRAVEL,
    NOTES,
    DESIGN_STORAGE,
}

internal enum class McpConnectorRegion {
    GLOBAL,
    CN,
}

internal data class McpConnectorPreset(
    val id: String,
    val nameZh: String,
    val nameEn: String,
    val category: McpConnectorCategory,
    val region: McpConnectorRegion,
    val endpointUrl: String,
    val authorizationType: String,
    val authConfig: McpAuthConfig = McpAuthConfig(),
    val protocolMode: String = McpProtocolMode.AUTO,
    val summaryZh: String,
    val summaryEn: String,
    val consoleUrl: String = "",
    val guideStepsZh: List<String> = emptyList(),
    val guideStepsEn: List<String> = emptyList(),
    val secretFieldHintZh: String = "",
    val secretFieldHintEn: String = "",
    val transactionGuard: Boolean = false,
    val approvalToolPatterns: List<Regex> = emptyList(),
)
