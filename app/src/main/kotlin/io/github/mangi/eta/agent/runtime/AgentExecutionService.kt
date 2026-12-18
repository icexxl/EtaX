package io.github.mangi.eta.agent.runtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.KeyguardManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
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
    private var lastStartId = 0
    @Volatile private var startRejected = false

    /**
     * 系统「锁屏显示敏感内容」默认允许，VISIBILITY_PRIVATE 只在用户主动关闭时才生效；
     * 任务原文可能很私密，因此息屏或锁定期间主动改发脱敏内容。
     * 息屏时键盘锁可能延迟上锁，故 SCREEN_OFF 即视为锁定，直到 USER_PRESENT 或亮屏且未上锁。
     */
    private var lockScreenRedacted = false
    private val lockStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> updateLockScreenRedaction(true)
                Intent.ACTION_USER_PRESENT -> updateLockScreenRedaction(false)
                Intent.ACTION_SCREEN_ON -> updateLockScreenRedaction(isKeyguardLocked())
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        leases.attachOwner(owner)
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.execution_channel), NotificationManager.IMPORTANCE_LOW),
        )
        manager.deleteNotificationChannel(LEGACY_COMPLETION_CHANNEL)
        manager.cancel(LEGACY_COMPLETION_NOTIFICATION_ID)
        manager.createNotificationChannel(
            NotificationChannel(
                CONFIRMATION_CHANNEL,
                getString(R.string.confirm_gate_title),
                NotificationManager.IMPORTANCE_HIGH,
            ),
        )
        lockScreenRedacted = !getSystemService(PowerManager::class.java).isInteractive || isKeyguardLocked()
        ContextCompat.registerReceiver(
            this,
            lockStateReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        ensureForeground()
    }

    private fun isKeyguardLocked(): Boolean = getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun updateLockScreenRedaction(redacted: Boolean) {
        if (lockScreenRedacted == redacted) return
        lockScreenRedacted = redacted
        if (foregroundActive) refreshNotification()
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
        lastStartId = startId
        when (intent?.action) {
            ACTION_STOP -> stopTasks()
            ACTION_DISMISS_COMPLETION -> dismissCompletionOnMain()
            ACTION_OPEN_VIRTUAL_DISPLAY_STAGE -> requestOpenVirtualDisplayStage()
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
        unregisterReceiver(lockStateReceiver)
        // 销毁时同样收回本服务拥有的任务。回收在独立有界工作线程上完成，不阻塞 Main。
        stopQueue.close(leases.drainOwner(owner))
        if (leases.count() == 0) {
            resetTransientStatusOnMain()
        }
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
            resetTransientStatusOnMain()
            foregroundActive = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            // acquire 可能在其他线程发起 startForegroundService：按 startId 停止，有新启动时保留服务并由其 onStartCommand 重新进入前台
            stopSelf(lastStartId)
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
        // 活跃任务优先（本地模型任务 > OpenClaw 渠道任务）；无活跃任务且处于完成态时展示“已完成”与回答摘要。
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
        val vdActiveSnapshot = currentVirtualDisplayActive
        val vdAppNameSnapshot = currentVirtualDisplayAppName

        val open = buildOpenPendingIntent(
            conversationId = conversationIdSnapshot,
            archivedSource = archivedSourceSnapshot,
            archivedKey = archivedKeySnapshot,
            requestCode = REQUEST_OPEN_AGENT,
        )
        val stop = PendingIntent.getService(
            this, REQUEST_STOP, Intent(this, AgentExecutionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val taskCount = if (activeRunCount > 0) activeRunCount else leases.count()
        val content = ExecutionNotificationContent.of(
            resources = resources,
            status = status,
            taskCount = taskCount,
            taskTitle = currentTaskTitle,
            backgroundCommands = backgroundCommandLabels,
            detailText = detailSnapshot,
            virtualDisplayActive = vdActiveSnapshot,
            virtualDisplayAppName = vdAppNameSnapshot,
        )
        val previewStage = if (content.kind == ExecutionNotificationContent.Kind.AGENT_RUN && vdActiveSnapshot) {
            PendingIntent.getActivity(
                this,
                REQUEST_PREVIEW_VD_STAGE,
                Intent(this, VirtualDisplayStageBridgeActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        } else {
            null
        }
        val tap = when {
            content.kind == ExecutionNotificationContent.Kind.BACKGROUND_COMMANDS -> PendingIntent.getActivity(
                this, REQUEST_OPEN_TERMINAL,
                Intent(this, MainActivity::class.java)
                    .setAction(MainActivity.ACTION_OPEN_TERMINAL)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            previewStage != null -> previewStage
            else -> open
        }
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(if (lockScreenRedacted) content.publicTitle else content.title)
            .setContentText(if (lockScreenRedacted) content.publicText else content.text)
            .setContentIntent(tap)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)

        val publicBuilder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(content.publicTitle)
            .setContentText(content.publicText)
            .setOngoing(true)

        when (content.kind) {
            ExecutionNotificationContent.Kind.AGENT_RUN -> {
                if (vdActiveSnapshot) {
                    builder
                        .addAction(0, getString(R.string.execution_action_open_chat), open)
                        .addAction(0, getString(R.string.execution_action_stop), stop)
                } else {
                    builder
                        .addAction(0, getString(R.string.execution_action_open), open)
                        .addAction(0, getString(R.string.execution_action_stop), stop)
                }
                if (startedAtSnapshot > 0L) {
                    builder.setWhen(startedAtSnapshot).setShowWhen(true).setUsesChronometer(true)
                    publicBuilder.setWhen(startedAtSnapshot).setShowWhen(true).setUsesChronometer(true)
                }
            }
            ExecutionNotificationContent.Kind.BACKGROUND_COMMANDS -> builder
                .addAction(0, getString(R.string.execution_action_open), tap)
                .addAction(0, getString(R.string.execution_action_stop), stop)
            ExecutionNotificationContent.Kind.TASKS -> builder.addAction(0, getString(R.string.execution_stop), stop)
        }

        // 只有 Agent run 在跑、且当前未由物理主屏悬浮窗/展开画布接管顶部视觉位时才申请提升为 Live Update；
        // 后台虚拟屏收起态直接由灵动岛/流体云承接思考与操作进度；不设置 Style 以满足各 ROM 提升要求。
        val chipText = content.chipText
        if (chipText != null && !suppressLiveUpdate && Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            builder.setShortCriticalText(chipText).setRequestPromotedOngoing(true)
        }
        return builder.setPublicVersion(publicBuilder.build()).build()
    }

    private fun buildOpenClawCapsuleNotification(status: AgentOverlayStatus): Notification {
        val agentLabel = openClawAgentName.ifBlank { "OpenClaw" }
        val sessionSnapshot = openClawSessionKey
        val startedAtSnapshot = openClawStartedAtEpochMs
        val detailSnapshot = openClawDetailText
        val chip = ExecutionNotificationContent.chipTextFor(resources, status)
        val open = buildOpenPendingIntent(
            conversationId = "",
            archivedSource = "",
            archivedKey = "",
            openClawSessionKey = sessionSnapshot,
            requestCode = REQUEST_OPEN_OPENCLAW,
        )
        val stop = PendingIntent.getService(
            this,
            REQUEST_STOP,
            Intent(this, AgentExecutionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val headline = "$agentLabel · ${status.localizedText(resources)}"
        val detail = detailSnapshot.ifBlank { status.localizedText(resources) }
        val publicTitle = "OpenClaw"
        val publicText = chip

        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(if (lockScreenRedacted) publicTitle else headline)
            .setContentText(if (lockScreenRedacted) publicText else detail)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .addAction(0, getString(R.string.execution_action_open), open)
            .addAction(0, getString(R.string.execution_action_stop), stop)

        val publicBuilder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(publicTitle)
            .setContentText(publicText)
            .setOngoing(true)

        if (startedAtSnapshot > 0L) {
            builder.setWhen(startedAtSnapshot).setShowWhen(true).setUsesChronometer(true)
            publicBuilder.setWhen(startedAtSnapshot).setShowWhen(true).setUsesChronometer(true)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            builder.setShortCriticalText(chip).setRequestPromotedOngoing(true)
        }
        return builder.setPublicVersion(publicBuilder.build()).build()
    }

    private fun buildCompletionCapsuleNotification(completion: CompletionState): Notification {
        val open = buildOpenPendingIntent(
            conversationId = completion.conversationId,
            archivedSource = completion.archivedSource,
            archivedKey = completion.archivedKey,
            openClawSessionKey = completion.openClawSessionKey,
            requestCode = REQUEST_OPEN_COMPLETION,
        )
        val dismiss = PendingIntent.getService(
            this,
            REQUEST_DISMISS_COMPLETION,
            Intent(this, AgentExecutionService::class.java).setAction(ACTION_DISMISS_COMPLETION),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val defaultTitle = getString(
            if (completion.success) R.string.execution_completed_title else R.string.execution_failed_title,
        )
        val title = completion.customTitle.ifBlank { defaultTitle }
        val chip = getString(
            if (completion.success) R.string.execution_chip_completed else R.string.execution_chip_failed,
        )
        val preview = completion.preview.ifBlank { chip }
        val publicTitle = defaultTitle
        val publicText = chip

        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(if (lockScreenRedacted) publicTitle else title)
            .setContentText(if (lockScreenRedacted) publicText else preview)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .addAction(0, getString(R.string.execution_action_open), open)
            .addAction(0, getString(R.string.execution_action_dismiss), dismiss)

        val publicBuilder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(publicTitle)
            .setContentText(publicText)
            .setOngoing(true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            builder
                .setShortCriticalText(chip)
                .setUsesChronometer(false)
                .setRequestPromotedOngoing(true)
        }
        return builder.setPublicVersion(publicBuilder.build()).build()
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
        private const val LEGACY_COMPLETION_CHANNEL = "eta_execution_completion"
        private const val CONFIRMATION_CHANNEL = "eta_confirmation_alert"
        private const val NOTIFICATION_ID = 1107
        private const val LEGACY_COMPLETION_NOTIFICATION_ID = 1108
        private const val CONFIRMATION_NOTIFICATION_ID = 1109
        private const val COMPLETION_LEASE_ID = "run-completion-grace"
        private const val ACTION_STOP = "io.github.mangi.eta.action.STOP_USER_EXECUTION"
        private const val ACTION_DISMISS_COMPLETION = "io.github.mangi.eta.action.DISMISS_EXECUTION_COMPLETION"
        internal const val ACTION_OPEN_VIRTUAL_DISPLAY_STAGE = "io.github.mangi.eta.action.OPEN_VIRTUAL_DISPLAY_STAGE"
        private const val REQUEST_OPEN_AGENT = 0
        private const val REQUEST_STOP = 1
        private const val REQUEST_OPEN_TERMINAL = 2
        private const val REQUEST_OPEN_COMPLETION = 3
        private const val REQUEST_DISMISS_COMPLETION = 4
        private const val REQUEST_OPEN_OPENCLAW = 5
        private const val REQUEST_PREVIEW_VD_STAGE = 6
        private const val REQUEST_OPEN_CONFIRMATION = 7
        private const val BRAND_COLOR = 0xFF4285F4.toInt()
        private const val DETAIL_REFRESH_THROTTLE_MS = 1_400L
        private const val FOREGROUND_COMPLETION_HOLD_MS = 8_000L
        private const val MAX_PREVIEW_CHARS = 180

        fun supportsLiveUpdate(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA

        @Volatile internal var onOpenVirtualDisplayStage: (() -> Unit)? = null

        internal fun requestOpenVirtualDisplayStage() {
            onOpenVirtualDisplayStage?.invoke()
        }
        /** 当前前台正停留在模型对话页时对应的会话 ID（不在前台或切到其他页时为 null）。 */
        @Volatile internal var activeModelConversationId: String? = null
        /** 当前前台正停留在 OpenClaw 对话页时对应的 sessionKey（不在前台或切到其他页时为 null）。 */
        @Volatile internal var activeOpenClawSessionKey: String? = null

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
        private var currentTaskTitle: String = ""
        private var currentDetailText: String = ""
        private var currentVirtualDisplayActive: Boolean = false
        private var currentVirtualDisplayAppName: String = ""
        private var backgroundCommandLabels: List<String> = emptyList()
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

        private fun resetTransientStatusOnMain() {
            runStatus = null
            activeRunCount = 0
            currentTaskTitle = ""
            currentDetailText = ""
            currentVirtualDisplayActive = false
            currentVirtualDisplayAppName = ""
            publishedSignature = null
            openClawStatus = null
            openClawDetailText = ""
            openClawSignature = null
        }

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

        /** 主动收起当前“已完成/已失败”灵动岛胶囊（例如用户点击或已切回目标会话）。 */
        fun dismissCompletion() {
            mainHandler.post {
                if (completionState != null) {
                    dismissCompletionOnMain()
                }
            }
        }

        /** 用户打开并查看了对应模型会话或 OpenClaw 会话时，自动收起该条持久完成态灵动岛。 */
        fun dismissCompletionIfViewed(
            conversationId: String? = null,
            openClawSessionKey: String? = null,
            clearArchived: Boolean = false,
        ) {
            mainHandler.post {
                val current = completionState ?: return@post
                val matched = when {
                    !openClawSessionKey.isNullOrBlank() && current.openClawSessionKey == openClawSessionKey -> true
                    !conversationId.isNullOrBlank() && current.conversationId == conversationId -> true
                    !conversationId.isNullOrBlank() &&
                        current.conversationId.isBlank() &&
                        current.openClawSessionKey.isBlank() &&
                        current.archivedKey.isBlank() -> true
                    clearArchived && current.archivedKey.isNotBlank() -> true
                    else -> false
                }
                if (matched) {
                    dismissCompletionOnMain()
                }
            }
        }

        /**
         * Agent run 的当前状态，供通知与状态栏胶囊展示；null 表示没有 Agent run 在跑。
         * 只在离散展示字段变化或进展详情超过节流间隔时刷新通知，避免触发系统限流。
         */
        fun updateRunStatus(
            context: Context,
            status: AgentOverlayStatus?,
            activeRunCount: Int,
            conversationId: String = "",
            archivedSource: String = "",
            archivedKey: String = "",
            startedAtEpochMs: Long = 0L,
            taskTitle: String = "",
            suppressLiveUpdate: Boolean = false,
            detailText: String = "",
            virtualDisplayActive: Boolean = false,
            virtualDisplayAppName: String = "",
        ) {
            mainHandler.post {
                if (status == null && completionState != null) {
                    return@post
                }
                if (status != null && completionState != null) {
                    clearCompletionStateOnMain()
                }
                val normalizedDetail = compactPreview(detailText)
                val normalizedAppName = virtualDisplayAppName.trim()
                val previousDetail = currentDetailText
                runStatus = status
                this.activeRunCount = activeRunCount
                currentConversationId = conversationId
                currentArchivedSource = archivedSource
                currentArchivedKey = archivedKey
                currentStartedAtEpochMs = startedAtEpochMs
                currentTaskTitle = taskTitle
                currentDetailText = normalizedDetail
                currentVirtualDisplayActive = virtualDisplayActive && status != null
                currentVirtualDisplayAppName = if (currentVirtualDisplayActive) normalizedAppName else ""
                this.suppressLiveUpdate = suppressLiveUpdate
                val count = if (activeRunCount > 0) activeRunCount else leases.count()
                val content = ExecutionNotificationContent.of(
                    resources = context.resources,
                    status = status,
                    taskCount = count,
                    taskTitle = taskTitle,
                    backgroundCommands = backgroundCommandLabels,
                    detailText = normalizedDetail,
                    virtualDisplayActive = currentVirtualDisplayActive,
                    virtualDisplayAppName = currentVirtualDisplayAppName,
                )
                val signature = listOf(
                    content.kind,
                    content.title,
                    content.publicTitle,
                    content.publicText,
                    content.chipText,
                    conversationId,
                    archivedSource,
                    archivedKey,
                    startedAtEpochMs,
                    suppressLiveUpdate,
                    currentVirtualDisplayActive,
                    currentVirtualDisplayAppName,
                ).joinToString("|")
                val now = SystemClock.uptimeMillis()
                val detailReadyToRefresh = status != null &&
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
         * 任务完成时无缝将灵动岛（流体云）胶囊切到“已完成/已失败”并展示回答摘要；
         * 当用户不在当前目标会话界面（[persistUntilOpened] 为 true）时持久保留，直到用户打开查看或手动关闭。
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
            persistUntilOpened: Boolean = !isAppForeground,
            onStartFailed: (() -> Unit)? = null,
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
                currentTaskTitle = ""
                currentDetailText = ""
                currentVirtualDisplayActive = false
                currentVirtualDisplayAppName = ""
                publishedSignature = null
                AgentExecutionService.openClawStatus = null
                openClawDetailText = ""
                openClawSignature = null
                if (held && instance == null) {
                    val started = runCatching {
                        appContext.startForegroundService(Intent(appContext, AgentExecutionService::class.java))
                    }
                    if (started.isFailure) {
                        clearCompletionStateOnMain()
                        onStartFailed?.invoke()
                        return@post
                    }
                } else {
                    instance?.takeIf { it.foregroundActive }?.refreshNotification()
                }
                if (!persistUntilOpened) {
                    mainHandler.postDelayed(completionTimeoutRunnable, FOREGROUND_COMPLETION_HOLD_MS)
                }
            }
        }

        /** 后台命令的说明（无说明时为命令本身），按启动时间倒序；仅在没有 Agent run 时展示。 */
        fun updateBackgroundCommands(labels: List<String>) {
            mainHandler.post {
                if (labels == backgroundCommandLabels) return@post
                backgroundCommandLabels = labels
                instance?.takeIf { it.foregroundActive }?.refreshNotification()
            }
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
                REQUEST_OPEN_CONFIRMATION,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val detail = listOf(actionSummary, reason).filter { it.isNotBlank() }.joinToString(" · ")
            val builder = NotificationCompat.Builder(context, CONFIRMATION_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(BRAND_COLOR)
                .setContentTitle(context.getString(R.string.confirm_gate_notification_title))
                .setContentIntent(open)
                .setAutoCancel(true)
            if (detail.isNotBlank()) {
                builder.setContentText(detail).setStyle(NotificationCompat.BigTextStyle().bigText(detail))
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
