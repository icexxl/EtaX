package io.github.icexxl.etax.channel.openclaw

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.mangi.eta.ui.components.ScaffoldPage
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * OpenClaw 渠道设置页（纯配置，不含会话/消息）。
 *
 * 流程：填地址和 Token → 测试连接 → 自动拉取 agent → 勾选要显示的 agent → 保存。
 */
@Composable
internal fun OpenClawSettingsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onSaved: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = remember(context) { OpenClawSettings(context) }
    val client = remember { io.github.icexxl.etax.host.EtaXHost.createOpenClawClient() }
    val loaded = remember { settings.load() }

    val baseUrlState = rememberTextFieldState(initialText = loaded.baseUrl)
    val tokenState = rememberTextFieldState(initialText = loaded.token)
    var agents by remember { mutableStateOf<List<AgentDto>>(emptyList()) }
    var selected by remember { mutableStateOf(settings.visibleAgentIds().toSet()) }
    var testing by remember { mutableStateOf(false) }
    var testingFcmPush by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var statusOk by remember { mutableStateOf(true) }
    val notifier = remember(context) { io.github.icexxl.etax.host.EtaXHost.createOpenClawNotifier(context) }
    var notificationsGranted by remember { mutableStateOf(context.hasNotificationPermission()) }
    var channelImportance by remember { mutableStateOf(notifier.channelImportance()) }
    var backgroundSleep by remember { mutableStateOf(settings.backgroundSleepEnabled()) }
    var fcmReady by remember { mutableStateOf(settings.fcmToken().isNotBlank()) }
    var fcmRegistered by remember { mutableStateOf(settings.fcmRegisteredSignature().isNotBlank()) }
    var tokenVisible by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notificationsGranted = granted
        channelImportance = notifier.channelImportance()
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationsGranted = context.hasNotificationPermission()
                channelImportance = notifier.channelImportance()
                fcmReady = settings.fcmToken().isNotBlank()
                fcmRegistered = settings.fcmRegisteredSignature().isNotBlank()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun currentConfig() = OpenClawConfig(
        baseUrl = baseUrlState.text.toString().trim(),
        token = tokenState.text.toString().trim(),
        agentId = loaded.agentId,
        conversationId = loaded.conversationId,
    )

    fun testConnection() {
        if (testing) return
        val config = currentConfig()
        if (!config.isConfigured) {
            status = "请先填写 Gateway 地址和 Token"
            statusOk = false
            return
        }
        testing = true
        status = "正在连接…"
        statusOk = true
        val startedAt = System.currentTimeMillis()
        scope.launch {
            client.agents(config).fold(
                onSuccess = { response ->
                    val elapsed = System.currentTimeMillis() - startedAt
                    agents = response.agents
                    // 首次连接默认全选；已有选择则保留仍存在的项
                    val available = response.agents.map { it.id }.toSet()
                    selected = if (selected.isEmpty()) available else selected.intersect(available)
                    status = "连接成功 · ${response.agents.size} 个 agent · ${elapsed}ms"
                    statusOk = true
                    testing = false
                },
                onFailure = { failure ->
                    agents = emptyList()
                    status = "连接失败：${failure.message ?: "未知错误"}"
                    statusOk = false
                    testing = false
                },
            )
        }
    }

    fun save() {
        if (saving) return
        saving = true
        settings.save(currentConfig())
        settings.saveVisibleAgentIds(selected.toList())
        settings.saveBackgroundSleepEnabled(backgroundSleep)
        status = "已保存"
        statusOk = true
        saving = false
        if (!notificationsGranted) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        onSaved()
    }

    ScaffoldPage(
        title = "OpenClaw 渠道",
        onBack = onBack,
        modifier = modifier,
    ) {
        item(key = "connection_title") {
            SmallTitle("Gateway 连接")
        }
        item(key = "connection") {
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Field(
                        label = "Gateway 地址",
                        state = baseUrlState,
                        placeholder = "http://192.168.1.10:18789 或 https://openclaw.example.com",
                    )
                    Field(
                        label = "Token",
                        state = tokenState,
                        placeholder = "channels.eta.accounts.default.token",
                        password = true,
                        passwordVisible = tokenVisible,
                        trailing = {
                            Text(
                                text = if (tokenVisible) "隐藏" else "显示",
                                fontSize = 11.5.sp,
                                color = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.clickable { tokenVisible = !tokenVisible },
                            )
                        },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TextButton(
                            text = if (testing) "连接中…" else "测试连接",
                            onClick = { testConnection() },
                            enabled = !testing && !saving,
                        )
                        TextButton(
                            text = if (saving) "保存中…" else "保存",
                            onClick = { save() },
                            enabled = !saving,
                        )
                    }
                    status?.let { text ->
                        Text(
                            text = text,
                            fontSize = 12.sp,
                            color = if (statusOk) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.error,
                        )
                    }
                }
            }
        }

        item(key = "push_power_title") {
            SmallTitle("通知与省电")
        }
        item(key = "push_power") {
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                SwitchPreference(
                    title = "后台休眠省电（FCM 推送唤醒）",
                    summary = when {
                        fcmRegistered -> "FCM 已向服务端注册 · 后台空闲时停轮询，等待回复期间自动保持长轮询"
                        fcmReady -> "已获取本机 FCM 令牌，尚未完成服务端注册 · 后台自动保持轮询兜底提醒"
                        else -> "未获取到 FCM 令牌 · 后台将自动保持轮询以保证消息提醒不丢失"
                    },
                    checked = backgroundSleep,
                    onCheckedChange = { checked ->
                        backgroundSleep = checked
                        settings.saveBackgroundSleepEnabled(checked)
                    },
                    startAction = { OpenClawSettingsIcon(Icons.Rounded.PowerSettingsNew) },
                )
                if (!notificationsGranted) {
                    BasicComponent(
                        title = "未授予通知权限",
                        summary = "授权后可接收 OpenClaw 新消息提醒并支持通知栏快捷回复",
                        startAction = { OpenClawSettingsIcon(Icons.Rounded.NotificationsActive) },
                        endActions = {
                            TextButton(
                                text = "授权",
                                onClick = { permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                            )
                        },
                    )
                }
                BasicComponent(
                    title = "发送测试提醒",
                    summary = when {
                        !notificationsGranted -> "需先授予通知权限"
                        channelImportance == NotificationManager.IMPORTANCE_NONE -> "系统已屏蔽 OpenClaw 通知渠道，请在下方系统设置中开启"
                        channelImportance < NotificationManager.IMPORTANCE_HIGH -> "通知已开启（若无顶部横幅，请在系统通知渠道中开启横幅提醒）"
                        else -> "高优先级渠道已就绪，点击立即测试横幅、提示音与快捷回复"
                    },
                    startAction = { OpenClawSettingsIcon(Icons.Rounded.NotificationsActive) },
                    endActions = {
                        TextButton(
                            text = "测试",
                            onClick = {
                                if (!notificationsGranted) {
                                    permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    val posted = io.github.icexxl.etax.host.EtaXHost.publishOpenClawReplyToLiveUpdate(
                                        context = context,
                                        sessionKey = "agent:test:eta:direct:preview",
                                        agentName = "OpenClaw",
                                        body = "这是一条测试提醒：回复已收纳至灵动岛，点击即可打开查看。",
                                    )
                                    Toast.makeText(
                                        context,
                                        if (posted) "已发送灵动岛测试提醒" else "通知渠道被系统关闭，请检查系统通知设置",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            },
                        )
                    },
                )
                BasicComponent(
                    title = "测试服务端 FCM 推送",
                    summary = "通过网关向 Google FCM 发送真实推送，验证后台离线唤醒链路",
                    startAction = { OpenClawSettingsIcon(Icons.Rounded.NotificationsActive) },
                    enabled = !testingFcmPush,
                    endActions = {
                        TextButton(
                            text = if (testingFcmPush) "发送中…" else "真推测试",
                            enabled = !testingFcmPush,
                            onClick = {
                                val config = currentConfig()
                                if (!config.isConfigured) {
                                    Toast.makeText(context, "请先填写 Gateway 地址和 Token", Toast.LENGTH_SHORT).show()
                                    return@TextButton
                                }
                                testingFcmPush = true
                                scope.launch {
                                    client.testPush(config, agentId = loaded.agentId.takeIf { it.isNotBlank() }).fold(
                                        onSuccess = { resp ->
                                            val tip = when {
                                                resp.ok && resp.sent > 0 ->
                                                    "服务端 FCM 推送已发出（${resp.sent} 台设备），请留意手机通知"
                                                resp.reason == "NOT_CONFIGURED" ->
                                                    "服务端未配置 fcm-service-account.json"
                                                resp.reason == "NO_TOKENS" ->
                                                    "服务端暂无已注册设备 Token，请先保存连接"
                                                else ->
                                                    "FCM 推送失败：${resp.error ?: resp.reason ?: "未知原因"}"
                                            }
                                            Toast.makeText(context, tip, Toast.LENGTH_LONG).show()
                                        },
                                        onFailure = { failure ->
                                            val msg = when (failure) {
                                                is OpenClawClient.Failure.Http -> when (failure.code) {
                                                    404 -> "当前渠道插件版本不支持 FCM 推送测试（需 0.8.0+）"
                                                    else -> "FCM 推送请求失败（HTTP ${failure.code}）"
                                                }
                                                else -> "FCM 推送测试失败：${failure.message ?: "网络异常"}"
                                            }
                                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                        },
                                    )
                                    testingFcmPush = false
                                }
                            },
                        )
                    },
                )
                ArrowPreference(
                    title = "系统通知渠道设置",
                    summary = "检查横幅通知、响铃震动与锁屏显示（ColorOS 建议开启横幅）",
                    startAction = { OpenClawSettingsIcon(Icons.Rounded.Tune) },
                    onClick = {
                        notifier.ensureChannel()
                        val channelIntent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                            putExtra(Settings.EXTRA_CHANNEL_ID, OpenClawNotifier.CHANNEL_ID)
                        }
                        val fallbackIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        }
                        runCatching { context.startActivity(channelIntent) }
                            .onFailure { runCatching { context.startActivity(fallbackIntent) } }
                    },
                )
            }
        }

        item(key = "agents_header") {
            SmallTitle(
                if (agents.isEmpty()) {
                    "显示的 agent（测试连接后自动拉取）"
                } else {
                    "显示的 agent（已选 ${selected.size}/${agents.size}）"
                },
            )
        }

        if (agents.isNotEmpty()) {
            item(key = "agents_card") {
                Card(
                    modifier = Modifier
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    agents.forEach { agent ->
                        val checked = agent.id in selected
                        BasicComponent(
                            title = agent.name.ifBlank { agent.id },
                            summary = listOf(agent.id)
                                .plus(agent.channels.takeIf { it.isNotEmpty() }?.joinToString("/") ?: "无渠道绑定")
                                .joinToString(" · "),
                            startAction = {
                                Icon(
                                    imageVector = if (checked) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank,
                                    contentDescription = null,
                                    tint = if (checked) {
                                        MiuixTheme.colorScheme.primary
                                    } else {
                                        MiuixTheme.colorScheme.onSurfaceVariantActions
                                    },
                                    modifier = Modifier
                                        .padding(end = 8.dp)
                                        .size(22.dp),
                                )
                            },
                            onClick = {
                                selected = if (checked) selected - agent.id else selected + agent.id
                            },
                        )
                    }
                }
            }
        }

        item(key = "footer") {
            Text(
                text = "提示：同一局域网可直接填 http://内网IP:18789；公网访问请使用 HTTPS，避免 Token 在明文链路上泄露。",
                fontSize = 11.5.sp,
                lineHeight = 17.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            )
        }
    }
}

private fun android.content.Context.hasNotificationPermission(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

@Composable
private fun OpenClawSettingsIcon(icon: ImageVector) {
    Icon(
        imageVector = icon,
        contentDescription = null,
        modifier = Modifier
            .padding(end = 8.dp)
            .size(24.dp),
        tint = MiuixTheme.colorScheme.onBackground,
    )
}

@Composable
private fun Field(
    label: String,
    state: TextFieldState,
    placeholder: String,
    password: Boolean = false,
    passwordVisible: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                fontSize = 11.5.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.weight(1f),
            )
            trailing?.invoke()
        }
        val fieldModifier = Modifier
            .fillMaxWidth()
            .background(MiuixTheme.colorScheme.surface, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 9.dp)
        val textStyle = TextStyle(
            color = MiuixTheme.colorScheme.onSurface,
            fontSize = 13.sp,
        )
        val cursorBrush = SolidColor(MiuixTheme.colorScheme.primary)
        if (password) {
            BasicSecureTextField(
                state = state,
                textObfuscationMode = if (passwordVisible) {
                    TextObfuscationMode.Visible
                } else {
                    TextObfuscationMode.Hidden
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                textStyle = textStyle,
                cursorBrush = cursorBrush,
                modifier = fieldModifier,
                decorator = { inner ->
                    Box {
                        if (state.text.isBlank()) {
                            Text(
                                text = placeholder,
                                fontSize = 13.sp,
                                color = MiuixTheme.colorScheme.disabledOnSurface,
                            )
                        }
                        inner()
                    }
                },
            )
        } else {
            BasicTextField(
                state = state,
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                textStyle = textStyle,
                cursorBrush = cursorBrush,
                modifier = fieldModifier,
                decorator = { inner ->
                    Box {
                        if (state.text.isBlank()) {
                            Text(
                                text = placeholder,
                                fontSize = 13.sp,
                                color = MiuixTheme.colorScheme.disabledOnSurface,
                            )
                        }
                        inner()
                    }
                },
            )
        }
    }
}
