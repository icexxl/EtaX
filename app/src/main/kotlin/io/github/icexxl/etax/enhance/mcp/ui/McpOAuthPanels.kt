package io.github.icexxl.etax.enhance.mcp.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.icexxl.etax.enhance.mcp.catalog.McpConnectorPreset
import io.github.icexxl.etax.enhance.mcp.oauth.McpActiveOAuthLogin
import io.github.icexxl.etax.enhance.mcp.oauth.McpOAuthLoginCoordinator
import io.github.icexxl.etax.enhance.mcp.oauth.McpOAuthSessionManager
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.mcp.McpServerManager
import io.github.mangi.eta.data.model.McpAuthConfig
import io.github.mangi.eta.data.model.McpAuthorizationType
import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.repository.McpServerRepository
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.screens.mcp.McpServerDetailAuthHook
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal fun registerMcpOAuthUiHooks() {
    McpOAuthSessionManager.ensureInitialized()
    McpOAuthCatalogWizardHook.renderOAuthSetup = { preset, onImported, onCancel ->
        McpOAuthCatalogWizardContent(
            preset = preset,
            onImported = onImported,
            onCancel = onCancel,
        )
    }
    McpServerDetailAuthHook.renderExtraAuthSection = { server ->
        if (server.authorizationType == McpAuthorizationType.OAUTH2) {
            McpServerDetailOAuthSection(server = server)
        }
    }
    McpServerDetailAuthHook.oauthStatusLabelProvider = { server ->
        val challenges = McpOAuthSessionManager.shared.reauthChallengesFlow.value
        when {
            challenges.containsKey(server.id) -> R.string.mcp_auth_summary_oauth_reauth
            McpOAuthSessionManager.shared.isAuthorized(server.id) -> R.string.mcp_auth_summary_oauth_connected
            else -> R.string.mcp_auth_summary_oauth_unauth
        }
    }
}

@Composable
internal fun McpOAuthCatalogWizardContent(
    preset: McpConnectorPreset,
    onImported: (McpServerSetting) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val isZh = remember { Locale.getDefault().language.startsWith("zh", ignoreCase = true) }
    val activeLogin by McpOAuthLoginCoordinator.activeLoginFlow.collectAsStateWithLifecycle()

    val loginKey = remember(preset.id) { "preset:${preset.id}" }
    val clientIdState = remember(preset.id) { TextFieldState(initialText = preset.authConfig.oauthClientId) }
    val scopeState = remember(preset.id) { TextFieldState(initialText = preset.authConfig.oauthScope) }
    val portState = remember(preset.id) {
        TextFieldState(
            initialText = preset.authConfig.oauthCallbackPort.takeIf { it > 0 }?.toString().orEmpty(),
        )
    }
    val metadataUrlState = remember(preset.id) {
        TextFieldState(initialText = preset.authConfig.oauthAuthServerMetadataUrl)
    }
    var showAdvanced by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    DisposableEffect(loginKey) {
        onDispose { McpOAuthLoginCoordinator.cancel(loginKey) }
    }

    val startAuthorize: () -> Unit = {
        error = null
        val authConfig = preset.authConfig.copy(
            oauthClientId = clientIdState.text.toString().trim(),
            oauthScope = scopeState.text.toString().trim(),
            oauthCallbackPort = portState.text.toString().trim().toIntOrNull()?.coerceIn(0, 65535) ?: 0,
            oauthAuthServerMetadataUrl = metadataUrlState.text.toString().trim(),
        )
        scope.launch {
            working = true
            val displayName = if (isZh) preset.nameZh else preset.nameEn
            val newServerId = UUID.randomUUID().toString()
            val authResult = McpOAuthLoginCoordinator.authorize(
                key = loginKey,
                displayName = displayName,
                serverUrl = preset.endpointUrl,
                authConfig = authConfig,
                targetServerId = null,
                onOpenBrowser = { url ->
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    }
                },
            )
            authResult.onSuccess { tokenState ->
                val addResult = withContext(Dispatchers.IO) {
                    runCatching {
                        McpOAuthSessionManager.shared.saveAuthorization(newServerId, tokenState)
                        val draft = McpServerSetting(
                            id = newServerId,
                            name = displayName,
                            url = preset.endpointUrl,
                            protocolMode = preset.protocolMode,
                            authorizationType = McpAuthorizationType.OAUTH2,
                            presetId = preset.id,
                            authConfig = authConfig,
                        )
                        val discovered = runCatching {
                            McpServerManager.discover(
                                draft,
                                McpOAuthSessionManager.shared.resolverFor(draft),
                            )
                        }.getOrDefault(draft)
                        val defaultEnabled = discovered.tools
                            .filter { it.readOnlyHint == true }
                            .ifEmpty { discovered.tools }
                            .mapTo(linkedSetOf()) { it.name }
                        McpServerRepository.add(
                            server = discovered.copy(enabledToolNames = defaultEnabled),
                            bearerToken = "",
                        )
                    }
                }
                working = false
                addResult.onSuccess { added ->
                    Toast.makeText(
                        context,
                        resources.getString(R.string.mcp_oauth_authorized_toast, added.name),
                        Toast.LENGTH_SHORT,
                    ).show()
                    onImported(added)
                }.onFailure { err ->
                    runCatching { McpOAuthSessionManager.shared.forget(newServerId) }
                    error = err.message ?: resources.getString(R.string.mcp_connection_failed)
                }
            }.onFailure { err ->
                working = false
                error = err.message ?: resources.getString(R.string.mcp_connection_failed)
            }
        }
    }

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
                text = if (isZh) preset.summaryZh else preset.summaryEn,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )

            val active = activeLogin?.takeIf { it.key == loginKey }
            if (active != null) {
                McpOAuthWaitingBox(
                    active = active,
                    onReopenBrowser = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(active.setup.authorizationUrl)))
                        }
                    },
                    onManualError = { msg -> error = msg },
                    onCancel = {
                        McpOAuthLoginCoordinator.cancel(loginKey)
                        working = false
                    },
                )
            } else {
                McpOAuthAdvancedOptionsSection(
                    expanded = showAdvanced,
                    onToggleExpanded = { showAdvanced = !showAdvanced },
                    clientIdState = clientIdState,
                    scopeState = scopeState,
                    portState = portState,
                    metadataUrlState = metadataUrlState,
                    enabled = !working,
                )
            }

            error?.let { err ->
                Text(
                    text = err,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.error,
                )
            }
        }
        if (activeLogin?.key != loginKey) {
            DialogActions(
                modifier = Modifier.padding(top = 16.dp),
                confirmText = if (working) {
                    stringResource(R.string.mcp_connecting)
                } else {
                    stringResource(R.string.mcp_oauth_authorize)
                },
                confirmEnabled = !working,
                onCancel = {
                    McpOAuthLoginCoordinator.cancel(loginKey)
                    onCancel()
                },
                onConfirm = startAuthorize,
            )
        }
    }
}

@Composable
internal fun McpServerDetailOAuthSection(
    server: McpServerSetting,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val challenges by McpOAuthSessionManager.shared.reauthChallengesFlow.collectAsStateWithLifecycle()
    val activeLogin by McpOAuthLoginCoordinator.activeLoginFlow.collectAsStateWithLifecycle()

    val challenge = challenges[server.id]
    val authorized = McpOAuthSessionManager.shared.isAuthorized(server.id)
    val active = activeLogin?.takeIf { it.key == server.id }

    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showAdvanced by remember { mutableStateOf(false) }

    val clientIdState = remember(server.id, server.authConfig.oauthClientId) {
        TextFieldState(initialText = server.authConfig.oauthClientId)
    }
    val scopeState = remember(server.id, server.authConfig.oauthScope) {
        TextFieldState(initialText = server.authConfig.oauthScope)
    }
    val portState = remember(server.id, server.authConfig.oauthCallbackPort) {
        TextFieldState(
            initialText = server.authConfig.oauthCallbackPort.takeIf { it > 0 }?.toString().orEmpty(),
        )
    }
    val metadataUrlState = remember(server.id, server.authConfig.oauthAuthServerMetadataUrl) {
        TextFieldState(initialText = server.authConfig.oauthAuthServerMetadataUrl)
    }

    DisposableEffect(server.id) {
        onDispose { McpOAuthLoginCoordinator.cancel(server.id) }
    }

    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (challenge != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MiuixTheme.colorScheme.error.copy(alpha = 0.08f))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text(
                    text = stringResource(R.string.mcp_oauth_reauth_reason_banner, challenge.reason),
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.error,
                )
            }
        }

        if (active != null) {
            McpOAuthWaitingBox(
                active = active,
                onReopenBrowser = {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(active.setup.authorizationUrl)))
                    }
                },
                onManualError = { msg -> error = msg },
                onCancel = {
                    McpOAuthLoginCoordinator.cancel(server.id)
                    working = false
                },
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(
                    text = if (working) {
                        stringResource(R.string.mcp_connecting)
                    } else if (authorized && challenge == null) {
                        stringResource(R.string.mcp_oauth_reauthorize)
                    } else {
                        stringResource(R.string.mcp_oauth_authorize)
                    },
                    enabled = !working,
                    onClick = {
                        error = null
                        val updatedCfg = server.authConfig.copy(
                            oauthClientId = clientIdState.text.toString().trim(),
                            oauthScope = scopeState.text.toString().trim(),
                            oauthCallbackPort = portState.text.toString().trim().toIntOrNull()?.coerceIn(0, 65535) ?: 0,
                            oauthAuthServerMetadataUrl = metadataUrlState.text.toString().trim(),
                        )
                        scope.launch {
                            working = true
                            if (updatedCfg != server.authConfig) {
                                withContext(Dispatchers.IO) {
                                    McpServerRepository.update(server.copy(authConfig = updatedCfg))
                                }
                            }
                            val authResult = McpOAuthLoginCoordinator.authorize(
                                key = server.id,
                                displayName = server.name,
                                serverUrl = server.url,
                                authConfig = updatedCfg,
                                targetServerId = server.id,
                                onOpenBrowser = { url ->
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                    }
                                },
                            )
                            authResult.onSuccess {
                                withContext(Dispatchers.IO) {
                                    runCatching { McpServerManager.refresh(server.id) }
                                }
                                working = false
                                Toast.makeText(
                                    context,
                                    resources.getString(R.string.mcp_oauth_authorized_toast, server.name),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }.onFailure { err ->
                                working = false
                                error = err.message ?: resources.getString(R.string.mcp_connection_failed)
                            }
                        }
                    },
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                    minHeight = 38.dp,
                )
                if (authorized || challenge != null) {
                    TextButton(
                        text = stringResource(R.string.mcp_oauth_disconnect),
                        enabled = !working,
                        onClick = {
                            scope.launch(Dispatchers.IO) {
                                McpOAuthSessionManager.shared.forget(server.id)
                            }
                        },
                        modifier = Modifier.weight(1f),
                        minHeight = 38.dp,
                    )
                }
            }
        }

        McpOAuthAdvancedOptionsSection(
            expanded = showAdvanced,
            onToggleExpanded = { showAdvanced = !showAdvanced },
            clientIdState = clientIdState,
            scopeState = scopeState,
            portState = portState,
            metadataUrlState = metadataUrlState,
            enabled = !working && active == null,
        )

        error?.let { msg ->
            Text(
                text = msg,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun McpOAuthWaitingBox(
    active: McpActiveOAuthLogin,
    onReopenBrowser: () -> Unit,
    onManualError: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val callbackUrlState = remember(active.key) { TextFieldState() }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.06f))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.mcp_oauth_waiting_title),
            style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
            color = MiuixTheme.colorScheme.primary,
        )
        Text(
            text = stringResource(R.string.mcp_oauth_waiting_hint),
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        GlassTextField(
            state = callbackUrlState,
            lineLimits = TextFieldLineLimits.SingleLine,
            label = stringResource(R.string.mcp_oauth_manual_url_label),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextButton(
                text = stringResource(R.string.mcp_oauth_reopen_browser),
                onClick = onReopenBrowser,
                modifier = Modifier.weight(1f),
                minHeight = 36.dp,
            )
            TextButton(
                text = stringResource(R.string.mcp_oauth_manual_submit),
                onClick = {
                    val raw = callbackUrlState.text.toString().trim()
                    McpOAuthLoginCoordinator.submitManualCallbackUrl(active.key, raw)
                        .onFailure { err -> onManualError(err.message ?: "回调链接无效") }
                },
                colors = ButtonDefaults.textButtonColorsPrimary(),
                modifier = Modifier.weight(1f),
                minHeight = 36.dp,
            )
        }
        TextButton(
            text = stringResource(R.string.mcp_oauth_cancel),
            onClick = {
                callbackUrlState.clearText()
                onCancel()
            },
            modifier = Modifier.fillMaxWidth(),
            minHeight = 34.dp,
        )
    }
}

@Composable
private fun McpOAuthAdvancedOptionsSection(
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    clientIdState: TextFieldState,
    scopeState: TextFieldState,
    portState: TextFieldState,
    metadataUrlState: TextFieldState,
    enabled: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(onClick = onToggleExpanded)
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.mcp_oauth_advanced_options),
                style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.Medium),
                color = MiuixTheme.colorScheme.primary,
            )
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = MiuixTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp),
            )
        }
        if (expanded) {
            GlassTextField(
                state = clientIdState,
                lineLimits = TextFieldLineLimits.SingleLine,
                label = stringResource(R.string.mcp_oauth_client_id),
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            )
            GlassTextField(
                state = scopeState,
                lineLimits = TextFieldLineLimits.SingleLine,
                label = stringResource(R.string.mcp_oauth_scope),
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            )
            GlassTextField(
                state = portState,
                lineLimits = TextFieldLineLimits.SingleLine,
                label = stringResource(R.string.mcp_oauth_callback_port),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            )
            GlassTextField(
                state = metadataUrlState,
                lineLimits = TextFieldLineLimits.SingleLine,
                label = stringResource(R.string.mcp_oauth_metadata_url),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
