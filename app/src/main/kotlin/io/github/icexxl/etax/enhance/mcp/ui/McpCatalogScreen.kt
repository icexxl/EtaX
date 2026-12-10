package io.github.icexxl.etax.enhance.mcp.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Security
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.icexxl.etax.enhance.mcp.catalog.McpConnectorCatalog
import io.github.icexxl.etax.enhance.mcp.catalog.McpConnectorCategory
import io.github.icexxl.etax.enhance.mcp.catalog.McpConnectorPreset
import io.github.icexxl.etax.enhance.mcp.catalog.McpConnectorRegion
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.mcp.McpServerManager
import io.github.mangi.eta.data.model.McpAuthorizationType
import io.github.mangi.eta.data.model.McpSecretPlacement
import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.repository.McpServerRepository
import io.github.mangi.eta.ui.components.ChoiceChip
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.ListEmptyState
import io.github.mangi.eta.ui.components.PreferenceGroupItem
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.SecureTextField
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.glassOverlayTextFieldColors
import io.github.mangi.eta.ui.navigation.AppRoute
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal object McpOAuthCatalogWizardHook {
    @Volatile
    var renderOAuthSetup: (
        @Composable (
            preset: McpConnectorPreset,
            onImported: (McpServerSetting) -> Unit,
            onCancel: () -> Unit,
        ) -> Unit
    )? = null
}

@Composable
internal fun McpCatalogScreen(
    onNavigate: (AppRoute) -> Unit,
    onImported: (String) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val servers by McpServerRepository.serversFlow().collectAsStateWithLifecycle(initialValue = emptyList())
    val isZh = remember { Locale.getDefault().language.startsWith("zh", ignoreCase = true) }

    var query by rememberSaveable { mutableStateOf("") }
    var selectedCategory by rememberSaveable { mutableStateOf(McpConnectorCategory.ALL) }
    var selectedPreset by remember { mutableStateOf<McpConnectorPreset?>(null) }
    val secretState = remember { TextFieldState() }
    var connecting by remember { mutableStateOf(false) }
    var setupError by remember { mutableStateOf<String?>(null) }

    val configuredByPresetId = remember(servers) {
        buildMap {
            servers.forEach { server ->
                if (server.presetId.isNotBlank()) put(server.presetId, server)
            }
        }
    }
    val configuredByUrlIdentity = remember(servers) {
        buildMap {
            servers.forEach { server ->
                val identity = McpConnectorCatalog.normalizeEndpointIdentity(server.url)
                if (identity.isNotEmpty()) put(identity, server)
            }
        }
    }

    val filteredPresets = remember(query, selectedCategory, isZh) {
        val term = query.trim().lowercase()
        McpConnectorCatalog.presets.filter { preset ->
            val categoryOk = selectedCategory == McpConnectorCategory.ALL || preset.category == selectedCategory
            val queryOk = term.isEmpty() ||
                preset.id.lowercase().contains(term) ||
                preset.nameZh.lowercase().contains(term) ||
                preset.nameEn.lowercase().contains(term) ||
                preset.summaryZh.lowercase().contains(term) ||
                preset.summaryEn.lowercase().contains(term)
            categoryOk && queryOk
        }
    }

    val confirmConnectPreset: () -> Unit = {
        val preset = selectedPreset
        if (preset != null) {
            val secret = secretState.text.toString().trim()
            val needsSecret = preset.authorizationType == McpAuthorizationType.BEARER ||
                preset.authorizationType == McpAuthorizationType.API_KEY
            if (needsSecret && secret.isBlank()) {
                setupError = preset.secretHint(isZh)
            } else {
                setupError = null
                scope.launch {
                    connecting = true
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            val draft = McpServerSetting(
                                id = "",
                                name = preset.displayName(isZh),
                                url = preset.endpointUrl,
                                protocolMode = preset.protocolMode,
                                authorizationType = preset.authorizationType,
                                presetId = preset.id,
                                authConfig = preset.authConfig,
                            )
                            val discovered = McpServerManager.discover(draft, secret)
                            val defaultEnabled = discovered.tools
                                .filter { it.readOnlyHint == true }
                                .ifEmpty { discovered.tools }
                                .mapTo(linkedSetOf()) { it.name }
                            McpServerRepository.add(
                                server = discovered.copy(enabledToolNames = defaultEnabled),
                                bearerToken = secret,
                            )
                        }
                    }
                    connecting = false
                    result.onSuccess { added ->
                        selectedPreset = null
                        secretState.clearText()
                        setupError = null
                        Toast.makeText(
                            context,
                            resources.getString(R.string.mcp_server_added, added.tools.size),
                            Toast.LENGTH_SHORT,
                        ).show()
                        onImported(added.id)
                    }.onFailure { err ->
                        setupError = err.message ?: resources.getString(R.string.mcp_connection_failed)
                    }
                }
            }
        }
    }

    ScaffoldPage(
        title = stringResource(R.string.route_mcp_catalog),
        onBack = onBack,
        overlay = {
            val preset = selectedPreset
            GlassDialog(
                show = preset != null,
                backdrop = currentGlassOverlayBackdrop(),
                title = preset?.displayName(isZh).orEmpty(),
                onDismissRequest = {
                    if (!connecting) {
                        selectedPreset = null
                        secretState.clearText()
                        setupError = null
                    }
                },
            ) {
                if (preset != null) {
                    if (preset.authorizationType == McpAuthorizationType.OAUTH2) {
                        val hook = McpOAuthCatalogWizardHook.renderOAuthSetup
                        if (hook != null) {
                            hook(
                                preset,
                                { added ->
                                    selectedPreset = null
                                    setupError = null
                                    onImported(added.id)
                                },
                                {
                                    selectedPreset = null
                                    setupError = null
                                },
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(
                                    text = preset.summaryText(isZh),
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                                DialogActions(
                                    confirmText = stringResource(R.string.action_close),
                                    onCancel = { selectedPreset = null },
                                    onConfirm = { selectedPreset = null },
                                )
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 520.dp),
                        ) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f, fill = false)
                                    .verticalScroll(rememberScrollState()),
                            ) {
                                Text(
                                    text = preset.summaryText(isZh),
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                                if (preset.transactionGuard) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(MiuixTheme.colorScheme.error.copy(alpha = 0.08f))
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Security,
                                            contentDescription = null,
                                            tint = MiuixTheme.colorScheme.error,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Text(
                                            text = stringResource(R.string.mcp_catalog_transaction_notice),
                                            style = MiuixTheme.textStyles.footnote1,
                                            color = MiuixTheme.colorScheme.error,
                                        )
                                    }
                                }
                                if (preset.consoleUrl.isNotBlank()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.08f))
                                            .clickable {
                                                runCatching {
                                                    context.startActivity(
                                                        Intent(Intent.ACTION_VIEW, Uri.parse(preset.consoleUrl)),
                                                    )
                                                }
                                            }
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = stringResource(R.string.mcp_catalog_open_console),
                                            style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.Medium),
                                            color = MiuixTheme.colorScheme.primary,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                            contentDescription = null,
                                            tint = MiuixTheme.colorScheme.primary,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                                val steps = if (isZh) preset.guideStepsZh else preset.guideStepsEn
                                if (steps.isNotEmpty()) {
                                    Column(
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.04f))
                                            .padding(12.dp),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.mcp_catalog_guide_title),
                                            style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold),
                                            color = MiuixTheme.colorScheme.onSurface,
                                        )
                                        steps.forEachIndexed { idx, step ->
                                            Text(
                                                text = "${idx + 1}. $step",
                                                style = MiuixTheme.textStyles.footnote1,
                                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                            )
                                        }
                                    }
                                }
                                if (preset.authorizationType == McpAuthorizationType.BEARER ||
                                    preset.authorizationType == McpAuthorizationType.API_KEY
                                ) {
                                    SecureTextField(
                                        state = secretState,
                                        label = preset.secretHint(isZh),
                                        colors = glassOverlayTextFieldColors(),
                                        enabled = !connecting,
                                        visible = false,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                setupError?.let { err ->
                                    Text(
                                        text = err,
                                        style = MiuixTheme.textStyles.body2,
                                        color = MiuixTheme.colorScheme.error,
                                    )
                                }
                            }
                            DialogActions(
                                modifier = Modifier.padding(top = 16.dp),
                                confirmText = if (connecting) {
                                    stringResource(R.string.mcp_connecting)
                                } else {
                                    stringResource(R.string.mcp_catalog_connect_import)
                                },
                                confirmEnabled = !connecting,
                                onCancel = {
                                    selectedPreset = null
                                    secretState.clearText()
                                    setupError = null
                                },
                                onConfirm = confirmConnectPreset,
                            )
                        }
                    }
                }
            }
        },
    ) {
        item(key = "search-filter") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                InputField(
                    query = query,
                    onQueryChange = { query = it },
                    onSearch = {},
                    expanded = false,
                    onExpandedChange = {},
                    label = stringResource(R.string.mcp_catalog_search),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    McpConnectorCategory.entries.forEach { cat ->
                        ChoiceChip(
                            text = stringResource(cat.labelRes()),
                            selected = selectedCategory == cat,
                            onClick = { selectedCategory = cat },
                        )
                    }
                }
            }
        }

        if (filteredPresets.isEmpty()) {
            item(key = "empty") {
                ListEmptyState(
                    title = stringResource(R.string.mcp_catalog_search),
                    icon = Icons.Rounded.SearchOff,
                )
            }
        } else {
            item(key = "count-header") {
                SmallTitle(
                    "${stringResource(selectedCategory.labelRes())} · ${filteredPresets.size}",
                )
            }
            itemsIndexed(
                items = filteredPresets,
                key = { _, preset -> preset.id },
            ) { index, preset ->
                val existing = configuredByPresetId[preset.id]
                    ?: configuredByUrlIdentity[McpConnectorCatalog.normalizeEndpointIdentity(preset.endpointUrl)]
                PreferenceGroupItem(
                    isFirst = index == 0,
                    isLast = index == filteredPresets.lastIndex,
                ) {
                    McpCatalogPresetRow(
                        preset = preset,
                        isZh = isZh,
                        added = existing != null,
                        onClick = {
                            if (existing != null) {
                                onNavigate(AppRoute.McpServerDetail(existing.id))
                            } else {
                                secretState.clearText()
                                setupError = null
                                selectedPreset = preset
                            }
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun McpCatalogPresetRow(
    preset: McpConnectorPreset,
    isZh: Boolean,
    added: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = preset.displayName(isZh),
                style = MiuixTheme.textStyles.headline1.copy(fontWeight = FontWeight.Medium),
                color = MiuixTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (added) {
                SmallPill(
                    text = stringResource(R.string.mcp_catalog_added_badge),
                    highlight = true,
                )
            }
        }
        Text(
            text = preset.summaryText(isZh),
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SmallPill(
                text = stringResource(
                    if (preset.region == McpConnectorRegion.CN) {
                        R.string.mcp_catalog_region_cn
                    } else {
                        R.string.mcp_catalog_region_global
                    },
                ),
            )
            SmallPill(
                text = when (preset.authorizationType) {
                    McpAuthorizationType.NONE -> stringResource(R.string.mcp_auth_type_none)
                    McpAuthorizationType.BEARER -> "Bearer"
                    McpAuthorizationType.API_KEY -> if (preset.authConfig.placement == McpSecretPlacement.QUERY) {
                        "Query ?${preset.authConfig.paramName}"
                    } else {
                        "Header"
                    }
                    McpAuthorizationType.OAUTH2 -> "OAuth 2.1"
                    else -> preset.authorizationType
                },
            )
            if (preset.transactionGuard) {
                SmallPill(
                    text = stringResource(R.string.mcp_approval_risk_guard),
                    warning = true,
                )
            }
        }
    }
}

@Composable
private fun SmallPill(
    text: String,
    highlight: Boolean = false,
    warning: Boolean = false,
) {
    val bg = when {
        warning -> MiuixTheme.colorScheme.error.copy(alpha = 0.12f)
        highlight -> MiuixTheme.colorScheme.primary.copy(alpha = 0.14f)
        else -> MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f)
    }
    val fg = when {
        warning -> MiuixTheme.colorScheme.error
        highlight -> MiuixTheme.colorScheme.primary
        else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(
            text = text,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = fg,
            maxLines = 1,
        )
    }
}

private fun McpConnectorPreset.displayName(isZh: Boolean): String = if (isZh) nameZh else nameEn
private fun McpConnectorPreset.summaryText(isZh: Boolean): String = if (isZh) summaryZh else summaryEn
private fun McpConnectorPreset.secretHint(isZh: Boolean): String =
    (if (isZh) secretFieldHintZh else secretFieldHintEn).ifBlank { "API Key / Token" }

private fun McpConnectorCategory.labelRes(): Int = when (this) {
    McpConnectorCategory.ALL -> R.string.mcp_catalog_cat_all
    McpConnectorCategory.PRODUCTIVITY -> R.string.mcp_catalog_cat_productivity
    McpConnectorCategory.LIFE_TRAVEL -> R.string.mcp_catalog_cat_life_travel
    McpConnectorCategory.NOTES -> R.string.mcp_catalog_cat_notes
    McpConnectorCategory.DESIGN_STORAGE -> R.string.mcp_catalog_cat_design_storage
}
