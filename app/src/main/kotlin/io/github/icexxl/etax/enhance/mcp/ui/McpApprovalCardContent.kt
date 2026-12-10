package io.github.icexxl.etax.enhance.mcp.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.icexxl.etax.enhance.mcp.approval.McpApprovalArgSummarizer
import io.github.icexxl.etax.enhance.mcp.approval.McpRiskEvaluator
import io.github.mangi.eta.R
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val WarningOrange = Color(0xFFD97706)

@Composable
internal fun McpChatApprovalCard(
    requestId: String,
    actionSummary: String,
    reason: String,
    riskLevel: String,
    detailsJson: String,
    onRespond: (String, Boolean) -> Unit,
) {
    val details = remember(detailsJson) { McpApprovalArgSummarizer.decodeDetails(detailsJson) }
    val highRisk = riskLevel == McpRiskEvaluator.RISK_DESTRUCTIVE || riskLevel == McpRiskEvaluator.RISK_GUARD
    val accent = if (highRisk) MiuixTheme.colorScheme.error else WarningOrange
    var showTechDetails by remember(requestId) { mutableStateOf(false) }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(
                        if (highRisk) R.string.mcp_approval_title_high else R.string.mcp_approval_title_write,
                    ),
                    style = MiuixTheme.textStyles.subtitle.copy(fontWeight = FontWeight.SemiBold),
                    color = accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                RiskBadgePill(riskLevel = riskLevel, accent = accent)
            }

            Text(
                text = details?.let { "${it.serverName} · ${it.actionTitle}" } ?: actionSummary,
                style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.Medium),
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            if (reason.isNotBlank()) {
                Text(
                    text = reason,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (details != null && details.fields.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.04f))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    details.fields.forEach { field ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = field.label,
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                maxLines = 1,
                            )
                            Text(
                                text = field.value,
                                style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.Medium),
                                color = MiuixTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            if (details != null && details.redactedArgsJson.isNotBlank()) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { showTechDetails = !showTechDetails }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "${stringResource(R.string.mcp_approval_tech_details)} (${details.toolName})",
                        style = MiuixTheme.textStyles.footnote1.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = MiuixTheme.colorScheme.primary,
                    )
                    Icon(
                        imageVector = if (showTechDetails) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.size(15.dp),
                    )
                }
                if (showTechDetails) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.05f))
                            .horizontalScroll(rememberScrollState())
                            .padding(10.dp),
                    ) {
                        Text(
                            text = details.redactedArgsJson,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(
                    text = stringResource(R.string.confirm_gate_deny),
                    onClick = { onRespond(requestId, false) },
                    modifier = Modifier.weight(1f),
                    minHeight = 38.dp,
                )
                TextButton(
                    text = stringResource(R.string.confirm_gate_approve),
                    onClick = { onRespond(requestId, true) },
                    modifier = Modifier.weight(1f),
                    minHeight = 38.dp,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}

@Composable
internal fun McpOverlayApprovalSection(
    requestId: String,
    actionSummary: String,
    reason: String,
    riskLevel: String,
    detailsJson: String,
    onConfirm: (String, Boolean) -> Unit,
) {
    val details = remember(detailsJson) { McpApprovalArgSummarizer.decodeDetails(detailsJson) }
    val highRisk = riskLevel == McpRiskEvaluator.RISK_DESTRUCTIVE || riskLevel == McpRiskEvaluator.RISK_GUARD
    val accent = if (highRisk) MiuixTheme.colorScheme.error else WarningOrange

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MiuixTheme.colorScheme.surfaceContainerHigh)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = stringResource(
                    if (highRisk) R.string.mcp_approval_title_high else R.string.mcp_approval_title_write,
                ),
                color = accent,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            RiskBadgePill(riskLevel = riskLevel, accent = accent)
        }
        Text(
            text = details?.let { "${it.serverName} · ${it.actionTitle}" } ?: actionSummary,
            color = MiuixTheme.colorScheme.onSurface,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val previewFields = details?.fields?.take(2).orEmpty()
        if (previewFields.isNotEmpty()) {
            previewFields.forEach { field ->
                Text(
                    text = "${field.label}: ${field.value}",
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else if (reason.isNotBlank()) {
            Text(
                text = reason,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextButton(
                text = stringResource(R.string.confirm_gate_deny),
                onClick = { onConfirm(requestId, false) },
                modifier = Modifier.weight(1f),
                minHeight = 34.dp,
            )
            TextButton(
                text = stringResource(R.string.confirm_gate_approve),
                onClick = { onConfirm(requestId, true) },
                modifier = Modifier.weight(1f),
                minHeight = 34.dp,
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }
}

@Composable
private fun RiskBadgePill(
    riskLevel: String,
    accent: Color,
) {
    val labelRes = when (riskLevel) {
        McpRiskEvaluator.RISK_DESTRUCTIVE -> R.string.mcp_approval_risk_destructive
        McpRiskEvaluator.RISK_GUARD -> R.string.mcp_approval_risk_guard
        McpRiskEvaluator.RISK_WRITE -> R.string.mcp_approval_risk_write
        McpRiskEvaluator.RISK_OPEN_WORLD -> R.string.mcp_approval_risk_open_world
        McpRiskEvaluator.RISK_MANUAL -> R.string.mcp_approval_risk_manual
        else -> null
    } ?: return
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(accent.copy(alpha = 0.14f))
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        Text(
            text = stringResource(labelRes),
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = accent,
            maxLines = 1,
        )
    }
}
