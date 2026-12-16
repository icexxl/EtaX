package io.github.icexxl.etax.channel.vscreen

import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.view.Surface
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Forward
import top.yukonga.miuix.kmp.icon.symbol.Play
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Security2
import top.yukonga.miuix.kmp.icon.symbol.SmallWindow
import top.yukonga.miuix.kmp.icon.symbol.Waiting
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
import androidx.compose.ui.graphics.Color
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayController
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.StatusSuccess
import io.github.mangi.eta.ui.components.StatusWarning
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun VScreenSettingsScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val state by VScreenBackend.readiness.collectAsStateWithLifecycle()
    val screen by VirtualDisplayController.snapshots.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    LifecycleResumeEffect(Unit) {
        VScreenBackend.refresh()
        onPauseOrDispose { }
    }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var resultOk by remember { mutableStateOf(true) }

    val (statusTitle, statusBadge, statusColor) = when (state) {
        VScreenBackend.State.READY -> Triple("Stellar 已就绪", "已就绪", StatusSuccess)
        VScreenBackend.State.NEED_PERMISSION -> Triple("等待授权 EtaX", "待授权", StatusWarning)
        VScreenBackend.State.NOT_RUNNING -> Triple("Stellar 尚未启动", "未运行", StatusWarning)
        VScreenBackend.State.NOT_INSTALLED -> Triple("尚未安装 Stellar", "未安装", StatusError)
    }

    ScaffoldPage(title = "免 Root 虚拟屏", onBack = onBack, modifier = modifier) {
        item(key = "stellar_title") {
            SmallTitle("Stellar 服务状态")
        }
        item(key = "stellar_card") {
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                BasicComponent(
                    title = statusTitle,
                    summary = when (state) {
                        VScreenBackend.State.READY -> "已获得 Stellar 授权，Agent 执行界面任务时可在后台副屏运行"
                        VScreenBackend.State.NEED_PERMISSION -> "Stellar 服务运行中，请在弹窗或 Stellar 内允许 EtaX 接入"
                        VScreenBackend.State.NOT_RUNNING -> "请先打开 Stellar 启动本地服务，再返回此页刷新"
                        VScreenBackend.State.NOT_INSTALLED -> "基于 Agent-VScreen 的 Stellar 独立服务，无需 Root 即可创建后台副屏"
                    },
                    startAction = { VScreenIcon(MiuixIcons.Symbol.Security2) },
                    endActions = { StatusBadge(text = statusBadge, color = statusColor) },
                )
                when (state) {
                    VScreenBackend.State.NOT_INSTALLED -> {
                        ArrowPreference(
                            title = "获取 Stellar",
                            summary = "前往 GitHub 下载并安装 Stellar 独立服务",
                            startAction = { VScreenIcon(MiuixIcons.Symbol.Forward) },
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/roro2239/Stellar")),
                                    )
                                }
                            },
                        )
                    }
                    VScreenBackend.State.NEED_PERMISSION -> {
                        ArrowPreference(
                            title = "授权 EtaX",
                            summary = "向 Stellar 请求后台副屏授权",
                            startAction = { VScreenIcon(MiuixIcons.Symbol.Security2) },
                            onClick = { VScreenBackend.requestPermission() },
                        )
                    }
                    else -> {
                        ArrowPreference(
                            title = "打开 Stellar",
                            summary = "在 Stellar 中查看服务状态或管理授权",
                            startAction = { VScreenIcon(MiuixIcons.Symbol.Forward) },
                            onClick = { VScreenBackend.openManager(context) },
                        )
                    }
                }
                BasicComponent(
                    title = "重新检测状态",
                    summary = "手动刷新 Stellar 连接与授权状态",
                    startAction = { VScreenIcon(MiuixIcons.Symbol.Refresh) },
                    onClick = {
                        VScreenBackend.refresh()
                        result = "已刷新 Stellar 状态"
                        resultOk = true
                    },
                )
            }
        }

        item(key = "display_title") {
            SmallTitle("后台副屏管理")
        }
        item(key = "display_card") {
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                BasicComponent(
                    title = if (screen.active) "副屏已连接" else "当前无活动副屏",
                    summary = if (screen.active) {
                        val orientLabel = if (screen.rotation == Surface.ROTATION_90 || screen.rotation == Surface.ROTATION_270) " · 横屏" else ""
                        "Display #${screen.displayId} · ${screen.width} × ${screen.height}$orientLabel"
                    } else {
                        "Agent 启动虚拟屏任务时会自动创建，也可在此手动连接测试"
                    },
                    startAction = { VScreenIcon(MiuixIcons.Symbol.SmallWindow, enabled = state == VScreenBackend.State.READY) },
                    endActions = {
                        StatusBadge(
                            text = if (screen.active) "运行中" else "空闲",
                            color = if (screen.active) StatusSuccess else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    },
                )
                val agentPrefs = remember(context.applicationContext) {
                    Prefs.initLocal(context.applicationContext)
                    Prefs.localAgentPreferences()
                }
                val keepKey = Prefs.Keys.AGENT_VSCREEN_KEEP_APPS_AFTER_TASK
                val keepDefault = Prefs.Keys.BOOLEAN_DEFAULTS[keepKey] ?: true
                var keepAppsAfterTask by remember(agentPrefs) {
                    mutableStateOf(agentPrefs?.getBoolean(keepKey, keepDefault) ?: keepDefault)
                }
                DisposableEffect(agentPrefs) {
                    val prefs = agentPrefs ?: return@DisposableEffect onDispose {}
                    val listener = SharedPreferences.OnSharedPreferenceChangeListener { changed, changedKey ->
                        if (changedKey == keepKey) {
                            keepAppsAfterTask = changed.getBoolean(keepKey, keepDefault)
                        }
                    }
                    prefs.registerOnSharedPreferenceChangeListener(listener)
                    onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
                }
                SwitchPreference(
                    title = "任务结束后保留应用在最近任务",
                    summary = "释放免 Root 虚拟屏时将静音以外的应用移至主屏后方保留现场，下次继续复用",
                    checked = keepAppsAfterTask,
                    onCheckedChange = { checked ->
                        val prefs = agentPrefs ?: return@SwitchPreference
                        if (runCatching { prefs.edit().putBoolean(keepKey, checked).commit() }.getOrDefault(false)) {
                            keepAppsAfterTask = checked
                            Prefs.reconcileAgentPreferences(EtaApp.serviceInstance)
                        }
                    },
                    startAction = { VScreenIcon(MiuixIcons.Symbol.Waiting) },
                    enabled = agentPrefs != null,
                )
                BasicComponent(
                    title = if (busy) "正在操作…" else "连接或恢复副屏",
                    summary = "复用已有副屏或创建新的免 Root 虚拟屏",
                    startAction = {
                        VScreenIcon(
                            icon = MiuixIcons.Symbol.Play,
                            enabled = !busy && state == VScreenBackend.State.READY,
                        )
                    },
                    enabled = !busy && state == VScreenBackend.State.READY,
                    onClick = {
                        busy = true
                        scope.launch {
                            val id = withContext(Dispatchers.IO) { VirtualDisplayController.ensureVirtualDisplay(context) }
                            resultOk = id != null
                            result = if (id != null) {
                                "已连接副屏 #$id"
                            } else {
                                "副屏连接失败，请确认 Stellar 已授权且仍在运行"
                            }
                            busy = false
                        }
                    },
                )
                BasicComponent(
                    title = "关闭所有副屏",
                    summary = "释放当前通过 Stellar 托管的虚拟显示实例",
                    startAction = {
                        VScreenIcon(
                            icon = MiuixIcons.Symbol.Close1,
                            enabled = !busy && state == VScreenBackend.State.READY,
                        )
                    },
                    enabled = !busy && state == VScreenBackend.State.READY,
                    onClick = {
                        busy = true
                        scope.launch {
                            val closed = withContext(Dispatchers.IO) {
                                VirtualDisplayController.release(context)
                                VScreenBackend.list().mapCatching { displays ->
                                    displays.forEach { VScreenBackend.release(it.displayId).getOrThrow() }
                                }.isSuccess
                            }
                            resultOk = closed
                            result = if (closed) "已关闭后台副屏" else "未能确认副屏已关闭，请检查 Stellar 状态"
                            busy = false
                        }
                    },
                )
            }
        }

        result?.let { message ->
            item(key = "vscreen_feedback") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = message,
                        fontSize = 12.sp,
                        color = if (resultOk) MiuixTheme.colorScheme.primary else StatusError,
                    )
                }
            }
        }

        item(key = "vscreen_notes") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "说明：无需在 EtaX 中手动输入无线调试端口或配对码；只要 Stellar 保持存活，重新打开 EtaX 即可无缝重连已有副屏。若 Stellar 被系统清理或手机重启，重新启动 Stellar 即可恢复。",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }
}

@Composable
private fun VScreenIcon(
    icon: VariableSymbol,
    enabled: Boolean = true,
) {
    Icon(
        painter = rememberSymbolPainter(icon),
        contentDescription = null,
        modifier = Modifier
            .padding(end = 8.dp)
            .size(24.dp),
        tint = if (enabled) {
            MiuixTheme.colorScheme.onBackground
        } else {
            MiuixTheme.colorScheme.disabledOnSecondaryVariant
        },
    )
}

@Composable
private fun StatusBadge(
    text: String,
    color: Color,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = color,
        )
    }
}
