package io.github.mangi.eta.agent.runtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.overlay.AgentOverlayStatus
import io.github.mangi.eta.agent.overlay.localizedText
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.ui.MainActivity
import java.util.concurrent.atomic.AtomicLong

/** 只在用户任务存活期间持有前台执行生命周期；进程被系统停止后不重放任务。 */
internal class AgentExecutionService : Service() {
    private val stopQueue = ExecutionStopQueue { failure ->
        AndroidAgentLogger.warn("Execution task stop failed: type=${failure.safeLogType()}")
    }
    private val owner = ownerSequence.incrementAndGet()
    private var foregroundActive = false
    @Volatile private var startRejected = false

    override fun onCreate() {
        super.onCreate()
        instance = this
        leases.attachOwner(owner)
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.execution_channel), NotificationManager.IMPORTANCE_LOW),
        )
        manager.createNotificationChannel(
            NotificationChannel(
                COMPLETION_CHANNEL,
                getString(R.string.execution_completion_channel),
                NotificationManager.IMPORTANCE_DEFAULT,
            ),
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CONFIRMATION_CHANNEL,
                getString(R.string.confirm_gate_title),
                NotificationManager.IMPORTANCE_HIGH,
            ),
        )
        ensureForeground()
    }

    private fun ensureForeground() {
        if (foregroundActive || startRejected) return
        leases.attachOwner(owner)
        try {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            foregroundActive = true
        } catch (failure: RuntimeException) {
            startRejected = true
            AndroidAgentLogger.warn("Execution service foreground failed: type=${failure.safeLogType()}")
            stopTasks(startFailed = true)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopTasks()
            ACTION_DISMISS_COMPLETION -> dismissCompletionOnMain()
            else -> {
                ensureForeground()
                refreshNotification()
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (instance === this) instance = null
        // 销毁时同样收回本服务拥有的任务。回收在独立有界工作线程上完成，不阻塞 Main。
        stopQueue.close(leases.drainOwner(owner))
        super.onDestroy()
    }

    private fun stopTasks(startFailed: Boolean = false) {
        clearCompletionStateOnMain()
        val callbacks = leases.drain(startFailed)
        stopQueue.submit(callbacks) {
            mainHandler.post { if (instance === this) refreshNotification() }
        }
    }

    private fun refreshNotification() {
        if (leases.closeOwnerIfIdle(owner)) {
            foregroundActive = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
        }
    }

    private fun buildOpenPendingIntent(
        conversationId: String,
        archivedSource: String,
        archivedKey: String,
        openClawSessionKey: String = "",
        requestCode: Int = 0,
    ): PendingIntent {
        val openIntent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .apply {
                when {
                    openClawSessionKey.isNotBlank() -> {
                        action = MainActivity.ACTION_OPEN_OPENCLAW_SESSION
                        putExtra(MainActivity.EXTRA_OPENCLAW_SESSION, openClawSessionKey)
                    }
                    conversationId.isNotBlank() -> {
                        action = MainActivity.ACTION_OPEN_CONVERSATION_ID
                        putExtra(MainActivity.EXTRA_CONVERSATION_ID, conversationId)
                    }
                    archivedSource.isNotBlank() && archivedKey.isNotBlank() -> {
                        action = MainActivity.ACTION_OPEN_ARCHIVED_CONVERSATION
                        putExtra(MainActivity.EXTRA_HANDOFF_SOURCE, archivedSource)
                        putExtra(MainActivity.EXTRA_CONVERSATION_KEY, archivedKey)
                    }
                }
            }
        return PendingIntent.getActivity(
            this,
            requestCode,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun notification(): Notification {
        val status = runStatus
        val ocStatus = openClawStatus
        val completion = completionState
        // 活跃任务优先（本地模型任务 > OpenClaw 渠道任务）；无活跃任务且处于完成态宽限窗口时展示“已完成”与回答摘要。
        if (status == null && ocStatus == null && completion != null) {
            return buildCompletionCapsuleNotification(completion)
        }
        if (status == null && ocStatus != null) {
            return buildOpenClawCapsuleNotification(ocStatus)
        }

        val conversationIdSnapshot = currentConversationId
        val archivedSourceSnapshot = currentArchivedSource
        val archivedKeySnapshot = currentArchivedKey
        val startedAtSnapshot = currentStartedAtEpochMs
        val detailSnapshot = currentDetailText

        val open = buildOpenPendingIntent(
            conversationId = conversationIdSnapshot,
            archivedSource = archivedSourceSnapshot,
            archivedKey = archivedKeySnapshot,
            requestCode = 0,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, AgentExecutionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val taskCount = if (activeRunCount > 0) activeRunCount else leases.count()
        val headline = executionHeadline(this, status, taskCount)
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(headline)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)

        if (status != null) {
            builder
                .addAction(Notification.Action.Builder(null, getString(R.string.execution_action_open), open).build())
                .addAction(Notification.Action.Builder(null, getString(R.string.execution_action_stop), stop).build())
        } else {
            builder
                .setContentText(resources.getQuantityString(R.plurals.execution_summary, taskCount, taskCount))
                .addAction(Notification.Action.Builder(null, getString(R.string.execution_stop), stop).build())
        }

        // 只有 Agent run 在跑、且当前未由 GUI 悬浮窗接管顶部视觉位时才申请提升为 Live Update；
        // GUI 运行或虚拟屏微缩镜显示期间退回普通前台通知，避免顶部同时出现两个胶囊冲突。
        if (status != null && !suppressLiveUpdate && Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            val preview = detailSnapshot.takeIf { it.isNotBlank() }.orEmpty()
            builder
                .setStyle(Notification.BigTextStyle().bigText(preview))
                .setShortCriticalText(status.shortText())
            if (preview.isNotBlank()) {
                builder.setContentText(preview)
            }
            if (startedAtSnapshot > 0L) {
                builder
                    .setWhen(startedAtSnapshot)
                    .setShowWhen(true)
                    .setUsesChronometer(true)
            }
            // 请求方法从 API 36.1 才公开；标准 extra 也可供支持该协议的 API 36 系统读取。
            builder.extras.putBoolean("android.requestPromotedOngoing", true)
        } else if (status != null) {
            builder.setContentText(
                detailSnapshot.takeIf { it.isNotBlank() }
                    ?: resources.getQuantityString(R.plurals.execution_summary, taskCount, taskCount),
            )
        }
        return builder.build()
    }

    private fun buildOpenClawCapsuleNotification(status: AgentOverlayStatus): Notification {
        val agentLabel = openClawAgentName.ifBlank { "OpenClaw" }
        val sessionSnapshot = openClawSessionKey
        val startedAtSnapshot = openClawStartedAtEpochMs
        val detailSnapshot = openClawDetailText
        val open = buildOpenPendingIntent(
            conversationId = "",
            archivedSource = "",
            archivedKey = "",
            openClawSessionKey = sessionSnapshot,
            requestCode = 5,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, AgentExecutionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val headline = "$agentLabel · ${status.localizedText(resources)}"
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(headline)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.execution_action_open), open).build())
            .addAction(Notification.Action.Builder(null, getString(R.string.execution_action_stop), stop).build())
        if (detailSnapshot.isNotBlank()) {
            builder.setContentText(detailSnapshot)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            builder
                .setStyle(Notification.BigTextStyle().bigText(detailSnapshot))
                .setShortCriticalText(status.shortText())
            if (startedAtSnapshot > 0L) {
                builder
                    .setWhen(startedAtSnapshot)
                    .setShowWhen(true)
                    .setUsesChronometer(true)
            }
            builder.extras.putBoolean("android.requestPromotedOngoing", true)
        }
        return builder.build()
    }

    private fun buildCompletionCapsuleNotification(completion: CompletionState): Notification {
        val open = buildOpenPendingIntent(
            conversationId = completion.conversationId,
            archivedSource = completion.archivedSource,
            archivedKey = completion.archivedKey,
            openClawSessionKey = completion.openClawSessionKey,
            requestCode = 2,
        )
        val dismiss = PendingIntent.getService(
            this,
            3,
            Intent(this, AgentExecutionService::class.java).setAction(ACTION_DISMISS_COMPLETION),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val title = completion.customTitle.ifBlank {
            getString(
                if (completion.success) R.string.execution_completed_title else R.string.execution_failed_title,
            )
        }
        val chip = getString(
            if (completion.success) R.string.execution_chip_completed else R.string.execution_chip_failed,
        )
        val preview = completion.preview
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(title)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.execution_action_open), open).build())
            .addAction(Notification.Action.Builder(null, getString(R.string.execution_action_dismiss), dismiss).build())
        if (preview.isNotBlank()) {
            builder.setContentText(preview)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            builder
                .setStyle(Notification.BigTextStyle().bigText(preview))
                .setShortCriticalText(chip)
                .setUsesChronometer(false)
            builder.extras.putBoolean("android.requestPromotedOngoing", true)
        }
        return builder.build()
    }

    /** 状态栏胶囊约 7 个字符可完整显示；更长时只取动作，具体目标留在应用内。 */
    private fun AgentOverlayStatus.shortText(): String = when (this) {
        is AgentOverlayStatus.RunningTool, is AgentOverlayStatus.HostedToolRunning -> getString(R.string.execution_chip_running)
        AgentOverlayStatus.Paused -> getString(R.string.overlay_paused)
        AgentOverlayStatus.WaitingConfirmation -> getString(R.string.confirm_gate_waiting_chip)
        AgentOverlayStatus.Stopping -> getString(R.string.overlay_stopping)
        AgentOverlayStatus.GeneratingAnswer -> getString(R.string.execution_chip_answering)
        AgentOverlayStatus.ResultReady -> getString(R.string.execution_chip_completed)
        AgentOverlayStatus.RunFailed -> getString(R.string.execution_chip_failed)
        else -> getString(R.string.overlay_reasoning)
    }

    private data class CompletionState(
        val success: Boolean,
        val preview: String,
        val conversationId: String,
        val archivedSource: String,
        val archivedKey: String,
        val openClawSessionKey: String = "",
        val customTitle: String = "",
    )

    companion object {
        const val OPENCLAW_LEASE_ID = "openclaw-run"
        private const val CHANNEL = "eta_execution"
        private const val COMPLETION_CHANNEL = "eta_execution_completion"
        private const val CONFIRMATION_CHANNEL = "eta_confirmation_alert"
        private const val NOTIFICATION_ID = 1107
        private const val COMPLETION_NOTIFICATION_ID = 1108
        private const val CONFIRMATION_NOTIFICATION_ID = 1109
        private const val COMPLETION_LEASE_ID = "run-completion-grace"
        private const val ACTION_STOP = "io.github.mangi.eta.action.STOP_USER_EXECUTION"
        private const val ACTION_DISMISS_COMPLETION = "io.github.mangi.eta.action.DISMISS_EXECUTION_COMPLETION"
        private const val BRAND_COLOR = 0xFF4285F4.toInt()
        private const val DETAIL_REFRESH_THROTTLE_MS = 1_400L
        private const val FOREGROUND_COMPLETION_HOLD_MS = 8_000L
        private const val BACKGROUND_COMPLETION_HOLD_MS = 30_000L
        private const val MAX_PREVIEW_CHARS = 180

        private val leases = ExecutionLeaseRegistry()
        private val ownerSequence = AtomicLong()
        private val mainHandler = Handler(Looper.getMainLooper())
        @Volatile private var instance: AgentExecutionService? = null
        private var runStatus: AgentOverlayStatus? = null
        private var activeRunCount = 0
        private var currentConversationId: String = ""
        private var currentArchivedSource: String = ""
        private var currentArchivedKey: String = ""
        private var currentStartedAtEpochMs: Long = 0L
        private var currentDetailText: String = ""
        private var suppressLiveUpdate: Boolean = false
        private var publishedSignature: String? = null
        private var lastDetailPublishUptimeMs: Long = 0L
        private var openClawStatus: AgentOverlayStatus? = null
        private var openClawAgentName: String = ""
        private var openClawSessionKey: String = ""
        private var openClawDetailText: String = ""
        private var openClawStartedAtEpochMs: Long = 0L
        private var openClawSignature: String? = null
        private var lastOpenClawDetailPublishUptimeMs: Long = 0L
        private var completionState: CompletionState? = null
        private val completionTimeoutRunnable = Runnable { dismissCompletionOnMain() }

        private fun clearCompletionStateOnMain() {
            mainHandler.removeCallbacks(completionTimeoutRunnable)
            completionState = null
            leases.release(COMPLETION_LEASE_ID)
        }

        private fun dismissCompletionOnMain() {
            clearCompletionStateOnMain()
            publishedSignature = null
            instance?.refreshNotification()
        }

        private fun compactPreview(raw: String): String =
            raw.replace(Regex("\\s+"), " ").trim().take(MAX_PREVIEW_CHARS)

        /**
         * Agent run 的当前状态，供通知与状态栏胶囊展示；null 表示没有 Agent run 在跑。
         * 只在离散展示字段变化或回答预览超过节流间隔时刷新通知，避免触发系统限流。
         */
        fun updateRunStatus(
            context: Context,
            status: AgentOverlayStatus?,
            activeRunCount: Int,
            conversationId: String = "",
            archivedSource: String = "",
            archivedKey: String = "",
            startedAtEpochMs: Long = 0L,
            suppressLiveUpdate: Boolean = false,
            detailText: String = "",
        ) {
            mainHandler.post {
                if (status == null && completionState != null) {
                    return@post
                }
                if (status != null && completionState != null) {
                    clearCompletionStateOnMain()
                }
                val normalizedDetail = compactPreview(detailText)
                val previousDetail = currentDetailText
                runStatus = status
                this.activeRunCount = activeRunCount
                currentConversationId = conversationId
                currentArchivedSource = archivedSource
                currentArchivedKey = archivedKey
                currentStartedAtEpochMs = startedAtEpochMs
                currentDetailText = normalizedDetail
                this.suppressLiveUpdate = suppressLiveUpdate
                val count = if (activeRunCount > 0) activeRunCount else leases.count()
                val headline = executionHeadline(context, status, count)
                val signature = "$headline|$conversationId|$archivedSource|$archivedKey|$count|${status != null}|$suppressLiveUpdate"
                val now = SystemClock.uptimeMillis()
                val detailReadyToRefresh = status == AgentOverlayStatus.GeneratingAnswer &&
                    normalizedDetail.isNotBlank() &&
                    normalizedDetail != previousDetail &&
                    now - lastDetailPublishUptimeMs >= DETAIL_REFRESH_THROTTLE_MS
                if (signature == publishedSignature && !detailReadyToRefresh) return@post
                publishedSignature = signature
                if (normalizedDetail.isNotBlank()) {
                    lastDetailPublishUptimeMs = now
                }
                instance?.takeIf { it.foregroundActive }?.refreshNotification()
            }
        }

        /**
         * OpenClaw 渠道任务状态，供流体云胶囊在本地模型任务空闲时展示（严格让位于本地 Agent run）。
         */
        fun updateOpenClawStatus(
            context: Context,
            status: AgentOverlayStatus?,
            agentName: String = "",
            sessionKey: String = "",
            startedAtEpochMs: Long = 0L,
            detailText: String = "",
        ) {
            mainHandler.post {
                if (status == null && completionState != null) {
                    openClawStatus = null
                    return@post
                }
                if (status != null && completionState != null) {
                    clearCompletionStateOnMain()
                }
                val normalizedDetail = compactPreview(detailText)
                val previousDetail = openClawDetailText
                openClawStatus = status
                openClawAgentName = agentName
                openClawSessionKey = sessionKey
                openClawStartedAtEpochMs = startedAtEpochMs
                openClawDetailText = normalizedDetail
                if (runStatus != null) {
                    openClawSignature = null
                    return@post
                }
                val statusLabel = status?.localizedText(context.resources).orEmpty()
                val signature = "$agentName|$sessionKey|$statusLabel|${status != null}"
                val now = SystemClock.uptimeMillis()
                val detailReadyToRefresh = status != null &&
                    normalizedDetail.isNotBlank() &&
                    normalizedDetail != previousDetail &&
                    now - lastOpenClawDetailPublishUptimeMs >= DETAIL_REFRESH_THROTTLE_MS
                if (signature == openClawSignature && !detailReadyToRefresh) return@post
                openClawSignature = signature
                if (normalizedDetail.isNotBlank()) {
                    lastOpenClawDetailPublishUptimeMs = now
                }
                instance?.takeIf { it.foregroundActive }?.refreshNotification()
            }
        }

        /**
         * 任务完成时无缝将流体云胶囊切到“已完成/已失败”并保留回答摘要一小段时间，
         * 避免回答刚出来胶囊就瞬间消失；后台完成时额外发出可点击的普通完成通知。
         */
        fun publishCompletion(
            context: Context,
            success: Boolean,
            preview: String,
            conversationId: String = "",
            archivedSource: String = "",
            archivedKey: String = "",
            openClawSessionKey: String = "",
            customTitle: String = "",
            isAppForeground: Boolean = false,
            postShadeNotification: Boolean = true,
        ) {
            val appContext = context.applicationContext
            val cleanPreview = compactPreview(preview)
            // 先占住完成宽限租约，再由调用方释放 run 租约，保证流体云胶囊从“回答中”平滑过渡到“已完成”不闪断。
            val held = leases.acquire(COMPLETION_LEASE_ID, allowBoundFallback = true) {}
            mainHandler.post {
                if (openClawSessionKey.isNotBlank() && runStatus != null) {
                    AgentExecutionService.openClawStatus = null
                    openClawSignature = null
                    leases.release(COMPLETION_LEASE_ID)
                    return@post
                }
                mainHandler.removeCallbacks(completionTimeoutRunnable)
                completionState = CompletionState(
                    success = success,
                    preview = cleanPreview,
                    conversationId = conversationId,
                    archivedSource = archivedSource,
                    archivedKey = archivedKey,
                    openClawSessionKey = openClawSessionKey,
                    customTitle = customTitle,
                )
                runStatus = null
                activeRunCount = 0
                currentDetailText = ""
                publishedSignature = null
                AgentExecutionService.openClawStatus = null
                openClawDetailText = ""
                openClawSignature = null
                if (held && instance == null) {
                    runCatching {
                        appContext.startForegroundService(Intent(appContext, AgentExecutionService::class.java))
                    }
                } else {
                    instance?.takeIf { it.foregroundActive }?.refreshNotification()
                }
                val holdMs = if (isAppForeground) FOREGROUND_COMPLETION_HOLD_MS else BACKGROUND_COMPLETION_HOLD_MS
                mainHandler.postDelayed(completionTimeoutRunnable, holdMs)
                if (!isAppForeground && postShadeNotification) {
                    postShadeCompletionNotification(
                        context = appContext,
                        success = success,
                        preview = cleanPreview,
                        conversationId = conversationId,
                        archivedSource = archivedSource,
                        archivedKey = archivedKey,
                    )
                }
            }
        }

        fun clearCompletionNotification(context: Context) {
            runCatching {
                context.applicationContext
                    .getSystemService(NotificationManager::class.java)
                    ?.cancel(COMPLETION_NOTIFICATION_ID)
            }
        }

        private fun postShadeCompletionNotification(
            context: Context,
            success: Boolean,
            preview: String,
            conversationId: String,
            archivedSource: String,
            archivedKey: String,
        ) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (!manager.areNotificationsEnabled()) return
            manager.createNotificationChannel(
                NotificationChannel(
                    COMPLETION_CHANNEL,
                    context.getString(R.string.execution_completion_channel),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ),
            )
            val openIntent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .apply {
                    when {
                        conversationId.isNotBlank() -> {
                            action = MainActivity.ACTION_OPEN_CONVERSATION_ID
                            putExtra(MainActivity.EXTRA_CONVERSATION_ID, conversationId)
                        }
                        archivedSource.isNotBlank() && archivedKey.isNotBlank() -> {
                            action = MainActivity.ACTION_OPEN_ARCHIVED_CONVERSATION
                            putExtra(MainActivity.EXTRA_HANDOFF_SOURCE, archivedSource)
                            putExtra(MainActivity.EXTRA_CONVERSATION_KEY, archivedKey)
                        }
                    }
                }
            val open = PendingIntent.getActivity(
                context,
                4,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val title = context.getString(
                if (success) R.string.execution_completed_title else R.string.execution_failed_title,
            )
            val builder = Notification.Builder(context, COMPLETION_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(BRAND_COLOR)
                .setContentTitle(title)
                .setContentIntent(open)
                .setAutoCancel(true)
            if (preview.isNotBlank()) {
                builder
                    .setContentText(preview)
                    .setStyle(Notification.BigTextStyle().bigText(preview))
            }
            manager.notify(COMPLETION_NOTIFICATION_ID, builder.build())
        }

        private fun executionHeadline(
            context: Context,
            status: AgentOverlayStatus?,
            taskCount: Int,
        ): String {
            if (status == null) return context.getString(R.string.execution_title)
            val statusLabel = status.localizedText(context.resources)
            return if (taskCount > 1) "$statusLabel · $taskCount" else statusLabel
        }

        /** 必须从有效的用户入口取得引用，再创建会话或子进程；失败时调用方不启动任务。 */
        fun acquire(
            context: Context,
            id: String,
            allowBoundFallback: Boolean = false,
            onStop: () -> Unit,
        ): Boolean {
            if (instance?.startRejected == true) return false
            if (id != COMPLETION_LEASE_ID) {
                mainHandler.post {
                    if (completionState != null) {
                        clearCompletionStateOnMain()
                        publishedSignature = null
                    }
                }
            }
            if (!leases.acquire(id, allowBoundFallback, onStop)) return true
            return try {
                context.applicationContext.startForegroundService(Intent(context, AgentExecutionService::class.java))
                true
            } catch (failure: RuntimeException) {
                leases.release(id)
                AndroidAgentLogger.warn("Execution service start rejected: type=${failure.safeLogType()}")
                false
            }
        }

        fun showConfirmationAlert(
            context: Context,
            actionSummary: String,
            reason: String,
            conversationId: String = "",
            archivedSource: String = "",
            archivedKey: String = "",
        ) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (!manager.areNotificationsEnabled()) return
            manager.createNotificationChannel(
                NotificationChannel(
                    CONFIRMATION_CHANNEL,
                    context.getString(R.string.confirm_gate_title),
                    NotificationManager.IMPORTANCE_HIGH,
                ),
            )
            val openIntent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .apply {
                    when {
                        conversationId.isNotBlank() -> {
                            action = MainActivity.ACTION_OPEN_CONVERSATION_ID
                            putExtra(MainActivity.EXTRA_CONVERSATION_ID, conversationId)
                        }
                        archivedSource.isNotBlank() && archivedKey.isNotBlank() -> {
                            action = MainActivity.ACTION_OPEN_ARCHIVED_CONVERSATION
                            putExtra(MainActivity.EXTRA_HANDOFF_SOURCE, archivedSource)
                            putExtra(MainActivity.EXTRA_CONVERSATION_KEY, archivedKey)
                        }
                    }
                }
            val open = PendingIntent.getActivity(
                context,
                5,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val detail = listOf(actionSummary, reason).filter { it.isNotBlank() }.joinToString(" · ")
            val builder = Notification.Builder(context, CONFIRMATION_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(BRAND_COLOR)
                .setContentTitle(context.getString(R.string.confirm_gate_notification_title))
                .setContentIntent(open)
                .setAutoCancel(true)
            if (detail.isNotBlank()) {
                builder.setContentText(detail).setStyle(Notification.BigTextStyle().bigText(detail))
            }
            manager.notify(CONFIRMATION_NOTIFICATION_ID, builder.build())
        }

        fun clearConfirmationAlert(context: Context) {
            runCatching {
                context.getSystemService(NotificationManager::class.java)
                    ?.cancel(CONFIRMATION_NOTIFICATION_ID)
            }
        }

        fun release(id: String) {
            leases.release(id)
            mainHandler.post { instance?.refreshNotification() }
        }
    }
}
