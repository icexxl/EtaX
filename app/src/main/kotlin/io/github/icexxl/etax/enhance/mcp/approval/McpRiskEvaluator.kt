package io.github.icexxl.etax.enhance.mcp.approval

import io.github.icexxl.etax.enhance.mcp.catalog.McpConnectorCatalog
import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.model.McpToolDefinition

internal data class McpRiskAssessment(
    val requiresApproval: Boolean,
    val riskLevel: String = "",
    val allowSessionCache: Boolean = true,
    val reason: String = "",
)

internal object McpRiskEvaluator {
    const val RISK_MANUAL = "manual"
    const val RISK_GUARD = "guard"
    const val RISK_DESTRUCTIVE = "destructive"
    const val RISK_WRITE = "write"
    const val RISK_OPEN_WORLD = "open_world"

    fun assess(
        globalApprovalEnabled: Boolean,
        server: McpServerSetting,
        tool: McpToolDefinition,
    ): McpRiskAssessment {
        if (!globalApprovalEnabled) {
            return McpRiskAssessment(requiresApproval = false)
        }
        when (server.approvalOverrides[tool.name]) {
            true -> return McpRiskAssessment(
                requiresApproval = true,
                riskLevel = RISK_MANUAL,
                allowSessionCache = true,
                reason = "用户已将此 MCP 工具设为始终确认",
            )

            false -> return McpRiskAssessment(requiresApproval = false)
            null -> Unit
        }
        if (McpConnectorCatalog.matchesTransactionGuard(server, tool.name)) {
            return McpRiskAssessment(
                requiresApproval = true,
                riskLevel = RISK_GUARD,
                allowSessionCache = false,
                reason = "涉及交易下单、叫车、领券或取消等高风险外部动作",
            )
        }
        if (tool.destructiveHint == true) {
            return McpRiskAssessment(
                requiresApproval = true,
                riskLevel = RISK_DESTRUCTIVE,
                allowSessionCache = false,
                reason = "MCP 服务将该工具标记为破坏性操作",
            )
        }
        if (tool.readOnlyHint == true) {
            return McpRiskAssessment(requiresApproval = false)
        }
        if (tool.readOnlyHint == false) {
            return McpRiskAssessment(
                requiresApproval = true,
                riskLevel = RISK_WRITE,
                allowSessionCache = true,
                reason = "MCP 服务将该工具标记为可能修改外部数据",
            )
        }
        if (tool.openWorldHint == true) {
            return McpRiskAssessment(
                requiresApproval = true,
                riskLevel = RISK_OPEN_WORLD,
                allowSessionCache = true,
                reason = "该 MCP 工具未声明只读且涉及外部世界交互",
            )
        }
        return McpRiskAssessment(requiresApproval = false)
    }
}
