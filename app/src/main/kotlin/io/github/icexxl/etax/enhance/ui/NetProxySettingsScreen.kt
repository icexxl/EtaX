package io.github.icexxl.etax.enhance.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.icexxl.etax.enhance.net.NetProxyConfig
import io.github.icexxl.etax.enhance.net.NetProxyManager
import io.github.icexxl.etax.enhance.net.NetProxyType
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.components.FooterHint
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.SettingsTextField
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.StatusSuccess
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun NetProxySettingsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val persisted by NetProxyManager.configFlow.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    LaunchedEffect(context) {
        NetProxyManager.init(context)
    }

    var enabled by remember(persisted) { mutableStateOf(persisted.enabled) }
    var type by remember(persisted) { mutableStateOf(persisted.type) }
    var host by remember(persisted) { mutableStateOf(persisted.host) }
    var portText by remember(persisted) { mutableStateOf(persisted.port.toString()) }
    var username by remember(persisted) { mutableStateOf(persisted.username) }
    var password by remember(persisted) { mutableStateOf(persisted.password) }
    var bypassHosts by remember(persisted) { mutableStateOf(persisted.bypassHosts) }

    var testing by remember { mutableStateOf(false) }
    var testStatus by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    fun currentDraftConfig(): NetProxyConfig = NetProxyConfig(
        enabled = enabled,
        type = type,
        host = host,
        port = portText.trim().toIntOrNull()?.coerceIn(1, 65535) ?: 7890,
        username = username,
        password = password,
        bypassHosts = bypassHosts,
    )

    val typeItems = remember { NetProxyType.entries.map { it.label } }

    ScaffoldPage(
        title = stringResource(R.string.route_net_proxy),
        onBack = onBack,
        modifier = modifier,
    ) {
        item(key = "proxy_toggle_title") {
            SmallTitle(stringResource(R.string.route_net_proxy))
        }
        item(key = "proxy_toggle_card") {
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                SwitchPreference(
                    title = stringResource(R.string.net_proxy_enable_title),
                    summary = stringResource(R.string.net_proxy_enable_summary),
                    checked = enabled,
                    onCheckedChange = { checked ->
                        enabled = checked
                        NetProxyManager.updateConfig(currentDraftConfig().copy(enabled = checked))
                    },
                    startAction = {
                        Icon(
                            imageVector = Icons.Rounded.Language,
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                            tint = MiuixTheme.colorScheme.primary,
                        )
                    },
                )
                GlassDropdownPreference(
                    title = stringResource(R.string.net_proxy_type),
                    items = typeItems,
                    selectedIndex = NetProxyType.entries.indexOf(type).coerceAtLeast(0),
                    backdrop = currentGlassOverlayBackdrop(),
                    onSelectedIndexChange = { idx ->
                        type = NetProxyType.entries.getOrElse(idx) { NetProxyType.HTTP }
                    },
                    startAction = {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                            tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
                        )
                    },
                )
            }
        }

        item(key = "proxy_fields_card") {
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SettingsTextField(
                        label = stringResource(R.string.net_proxy_host),
                        value = host,
                        onChange = { host = it },
                    )
                    SettingsTextField(
                        label = stringResource(R.string.net_proxy_port),
                        value = portText,
                        onChange = { portText = it.filter { ch -> ch.isDigit() }.take(5) },
                    )
                    SettingsTextField(
                        label = stringResource(R.string.net_proxy_username),
                        value = username,
                        onChange = { username = it },
                    )
                    SettingsTextField(
                        label = stringResource(R.string.net_proxy_password),
                        value = password,
                        secret = true,
                        onChange = { password = it },
                    )
                    SettingsTextField(
                        label = stringResource(R.string.net_proxy_bypass),
                        value = bypassHosts,
                        singleLine = false,
                        onChange = { bypassHosts = it },
                    )

                    testStatus?.let { (ok, message) ->
                        Text(
                            text = message,
                            color = if (ok) StatusSuccess else StatusError,
                            style = MiuixTheme.textStyles.footnote1,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        TextButton(
                            text = stringResource(R.string.net_proxy_test),
                            enabled = !testing && host.isNotBlank(),
                            modifier = Modifier.weight(1f),
                            onClick = {
                                val probeCfg = currentDraftConfig().copy(enabled = true)
                                testing = true
                                testStatus = null
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        NetProxyManager.testConnectivity(probeCfg)
                                    }
                                    testing = false
                                    testStatus = result.fold(
                                        onSuccess = { ms -> true to "TCP OK · ${ms}ms" },
                                        onFailure = { err -> false to (err.message ?: err.javaClass.simpleName) },
                                    )
                                }
                            },
                        )
                        TextButton(
                            text = stringResource(R.string.net_proxy_save),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            modifier = Modifier.weight(1f),
                            onClick = {
                                val saved = NetProxyManager.updateConfig(currentDraftConfig())
                                testStatus = if (saved) true to "Saved" else false to "Save failed"
                            },
                        )
                    }
                }
            }
        }

        item(key = "proxy_footer") {
            FooterHint(text = stringResource(R.string.settings_net_proxy_summary))
        }
    }
}
