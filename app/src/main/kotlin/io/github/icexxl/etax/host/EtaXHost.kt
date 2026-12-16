package io.github.icexxl.etax.host

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.firebase.messaging.FirebaseMessaging
import io.github.icexxl.etax.channel.openclaw.OpenClawClient
import io.github.icexxl.etax.channel.openclaw.OpenClawContextUsage
import io.github.icexxl.etax.channel.openclaw.OpenClawFluidCloudBridge
import io.github.icexxl.etax.channel.openclaw.OpenClawHomeStore
import io.github.icexxl.etax.channel.openclaw.OpenClawNetworkMonitor
import io.github.icexxl.etax.channel.openclaw.OpenClawNotifier
import io.github.icexxl.etax.channel.openclaw.OpenClawReplyReceiver
import io.github.icexxl.etax.channel.openclaw.OpenClawSettings
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.model.provider.AgentHttpClient
import io.github.mangi.eta.agent.runtime.AgentExecutionService
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.ui.MainActivity
import io.github.mangi.eta.ui.model.AgentContextUsageUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * EtaX 宿主接线统一入口：集中管理 :openclaw-core / :vscreen-core 与上游 :app 的桥接，
 * 将上游宿主文件中的 EtaX 改动收敛到最小单行调用。
 */
internal object EtaXHost {
    @Volatile
    private var sharedOpenClawNotifier: OpenClawNotifier? = null

    fun createOpenClawClient(): OpenClawClient = OpenClawClient(AgentHttpClient.client)

    fun createOpenClawNotifier(context: Context): OpenClawNotifier {
        val existing = sharedOpenClawNotifier
        if (existing != null) return existing
        return synchronized(this) {
            sharedOpenClawNotifier ?: OpenClawNotifier(
                context = context.applicationContext,
                smallIconRes = R.drawable.ic_stat_openclaw,
                launchIntentFactory = { ctx, sessionKey, agentId ->
                    Intent(ctx, MainActivity::class.java).apply {
                        action = MainActivity.ACTION_OPEN_OPENCLAW_SESSION
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                        putExtra(MainActivity.EXTRA_OPENCLAW_SESSION, sessionKey)
                        putExtra(MainActivity.EXTRA_OPENCLAW_AGENT, agentId)
                    }
                },
                replyIntentFactory = { ctx, sessionKey, title ->
                    val replyIntent = Intent(ctx, OpenClawReplyReceiver::class.java).apply {
                        action = OpenClawReplyReceiver.ACTION_DIRECT_REPLY
                        putExtra(OpenClawReplyReceiver.EXTRA_SESSION_KEY, sessionKey)
                        putExtra(OpenClawReplyReceiver.EXTRA_TITLE, title)
                    }
                    PendingIntent.getBroadcast(
                        ctx,
                        sessionKey.hashCode() xor 0x5A3C,
                        replyIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                    )
                },
                debugLog = { AndroidAgentLogger.debug(it) },
                warnLog = { AndroidAgentLogger.warn(it) },
            ).also { sharedOpenClawNotifier = it }
        }
    }

    /**
     * 将 OpenClaw 回复统一投递到系统灵动岛（Live Update），持久保留直到用户打开对应会话或手动关闭；
     * 仅在不支持灵动岛的旧系统（Android 14–15）或系统拦截后台前台服务启动时回退普通通知。
     */
    fun publishOpenClawReplyToLiveUpdate(
        context: Context,
        sessionKey: String,
        agentName: String,
        body: String,
        fallbackToNotifier: Boolean = true,
    ): Boolean {
        val appContext = context.applicationContext
        val cleanAgent = agentName.trim().ifBlank { "OpenClaw" }
        val notifier = createOpenClawNotifier(appContext)
        if (!AgentExecutionService.supportsLiveUpdate()) {
            return notifier.notify(sessionKey, cleanAgent, body)
        }
        runCatching { notifier.clear(sessionKey) }
        AgentExecutionService.publishCompletion(
            context = appContext,
            success = true,
            preview = body,
            openClawSessionKey = sessionKey,
            customTitle = "$cleanAgent 已回复",
            isAppForeground = false,
            persistUntilOpened = true,
            onStartFailed = if (fallbackToNotifier) {
                { runCatching { notifier.notify(sessionKey, cleanAgent, body) } }
            } else {
                null
            },
        )
        return true
    }

    fun createOpenClawStore(
        application: Application,
        scope: CoroutineScope,
    ): OpenClawHomeStore = OpenClawHomeStore(
        client = createOpenClawClient(),
        settings = OpenClawSettings(application),
        notifier = createOpenClawNotifier(application),
        onMessageAlert = { sessionKey, agentName, body ->
            publishOpenClawReplyToLiveUpdate(
                context = application,
                sessionKey = sessionKey,
                agentName = agentName,
                body = body,
            )
        },
        onEvictConnections = { AgentHttpClient.client.connectionPool.evictAll() },
        warnLog = { AndroidAgentLogger.warn(it) },
    ).apply {
        attach(scope)
        syncFcmToken(this)
        observeOpenClawUsage(this, scope)
    }

    private fun observeOpenClawUsage(store: OpenClawHomeStore, scope: CoroutineScope) {
        val lastBySession = java.util.concurrent.ConcurrentHashMap<String, Triple<Int, Int, Int>>()
        scope.launch {
            store.state.collect { ui ->
                val sessionKey = ui.currentSessionKey?.takeIf { it.isNotBlank() } ?: return@collect
                val input = ui.historyInputTokens ?: 0
                val output = ui.historyOutputTokens ?: 0
                val cached = ui.historyCacheRead ?: 0
                if (input <= 0 && output <= 0) return@collect
                val prev = lastBySession[sessionKey]
                val dIn = if (prev == null) 0 else (input - prev.first).coerceAtLeast(0)
                val dOut = if (prev == null) 0 else (output - prev.second).coerceAtLeast(0)
                val dCache = if (prev == null) 0 else (cached - prev.third).coerceAtLeast(0)
                lastBySession[sessionKey] = Triple(input, output, cached)
                if (prev != null && (dIn > 0 || dOut > 0)) {
                    io.github.icexxl.etax.enhance.usage.UsageLedgerStore.recordUsage(
                        providerName = ui.historyModelProvider ?: "OpenClaw",
                        modelId = ui.historyModel ?: ui.currentAgentId.ifBlank { "openclaw" },
                        source = "openclaw",
                        inputTokens = dIn,
                        outputTokens = dOut,
                        cachedTokens = dCache,
                    )
                }
            }
        }
    }

    fun syncFcmToken(store: OpenClawHomeStore, force: Boolean = false) {
        runCatching {
            FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
                if (!token.isNullOrBlank()) {
                    store.syncPushToken(token, force = force)
                }
            }
        }
    }

    fun createNetworkMonitor(
        application: Application,
        store: OpenClawHomeStore,
    ): OpenClawNetworkMonitor = OpenClawNetworkMonitor(application) {
        store.onNetworkChanged()
    }.apply { start() }

    fun createOpenClawFluidCloudBridge(
        application: Application,
        scope: CoroutineScope,
        store: OpenClawHomeStore,
    ): OpenClawFluidCloudBridge = OpenClawFluidCloudBridge(application, scope, store).apply { start() }

    fun OpenClawContextUsage.toUi(): AgentContextUsageUi = AgentContextUsageUi(
        contextTokens = contextTokens,
        contextWindow = contextWindow,
    )
}
