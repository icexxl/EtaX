package io.github.icexxl.etax.channel.openclaw

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat

/**
 * OpenClaw 消息通知。
 *
 * 不使用前台服务，只发高优先级普通通知（支持横幅弹出、提示音与震动）；
 * 同一会话 30 秒内的多条消息以 MessagingStyle 合并（只响一次），并支持通知栏快捷回复（Direct Reply）。
 */
class OpenClawNotifier(
    private val context: Context,
    private val smallIconRes: Int,
    private val launchIntentFactory: (context: Context, sessionKey: String, agentId: String) -> Intent,
    private val replyIntentFactory: ((context: Context, sessionKey: String, title: String) -> PendingIntent)? = null,
    private val debugLog: (() -> String) -> Unit = {},
    private val warnLog: (String) -> Unit = {},
) {

    private data class MessageEntry(
        val senderName: String?,
        val text: String,
        val timestamp: Long,
    )

    private val manager = context.getSystemService(NotificationManager::class.java)
    private val lastAlertAt = mutableMapOf<String, Long>()
    private val pendingEntries = mutableMapOf<String, ArrayDeque<MessageEntry>>()
    private val mePerson: Person = Person.Builder().setName("我").build()

    fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        // 清理旧版 IMPORTANCE_DEFAULT 渠道，确保升级后获得支持横幅弹窗与提示音的高优先级渠道。
        runCatching {
            if (manager.getNotificationChannel(LEGACY_CHANNEL_ID) != null) {
                manager.deleteNotificationChannel(LEGACY_CHANNEL_ID)
            }
        }
        val channel = NotificationChannel(
            CHANNEL_ID,
            "OpenClaw 消息提醒",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "OpenClaw 助手回复的新消息提醒"
            enableVibration(true)
            enableLights(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)
    }

    /** 当前通知渠道是否允许弹出/响铃提醒（供设置页诊断）。 */
    fun channelImportance(): Int {
        ensureChannel()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return NotificationManager.IMPORTANCE_HIGH
        return manager.getNotificationChannel(CHANNEL_ID)?.importance ?: NotificationManager.IMPORTANCE_NONE
    }

    fun canNotify(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        if (!manager.areNotificationsEnabled()) return false
        ensureChannel()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = manager.getNotificationChannel(CHANNEL_ID)
            if (channel != null && channel.importance == NotificationManager.IMPORTANCE_NONE) {
                return false
            }
        }
        return true
    }

    /**
     * @param sessionKey 会话 key，用于通知标识与深链
     * @param title      展示标题（agent 名或会话 label）
     * @param text       消息正文
     * @return 是否成功投递到系统通知栏
     */
    fun notify(sessionKey: String, title: String, text: String): Boolean {
        if (!canNotify()) {
            warnLog("OpenClaw notification skipped: permission or channel disabled")
            return false
        }

        val senderTitle = title.ifBlank { "OpenClaw" }
        val now = System.currentTimeMillis()
        val last = synchronized(pendingEntries) { lastAlertAt[sessionKey] ?: 0L }
        val merge = now - last < MERGE_WINDOW_MS
        val queue = synchronized(pendingEntries) {
            val existing = if (merge) pendingEntries.getOrPut(sessionKey) { ArrayDeque() } else {
                ArrayDeque<MessageEntry>().also { pendingEntries[sessionKey] = it }
            }
            if (existing.lastOrNull()?.let { it.senderName == senderTitle && it.text == text } != true) {
                existing.addLast(MessageEntry(senderName = senderTitle, text = text, timestamp = now))
                while (existing.size > MAX_STYLE_MESSAGES) existing.removeFirst()
            }
            lastAlertAt[sessionKey] = now
            existing.toList()
        }

        val notification = buildNotificationSafe(
            sessionKey = sessionKey,
            senderTitle = senderTitle,
            entries = queue,
            silent = merge,
        )
        debugLog { "OpenClaw notification posted: merged=$merge count=${queue.size}" }
        return runCatching {
            manager.notify(sessionKey.hashCode(), notification)
            true
        }.onFailure { error ->
            warnLog("OpenClaw notification post failed: ${error.javaClass.simpleName}: ${error.message}")
        }.getOrDefault(false)
    }

    /** 通知栏快捷回复发送成功后，将本人的回复追加到通知气泡并停止加载态。 */
    fun appendSentReply(sessionKey: String, title: String, replyText: String) {
        if (!canNotify()) return
        val senderTitle = title.ifBlank { "OpenClaw" }
        val now = System.currentTimeMillis()
        val queue = synchronized(pendingEntries) {
            val existing = pendingEntries.getOrPut(sessionKey) { ArrayDeque() }
            existing.addLast(MessageEntry(senderName = null, text = replyText, timestamp = now))
            while (existing.size > MAX_STYLE_MESSAGES) existing.removeFirst()
            lastAlertAt[sessionKey] = now
            existing.toList()
        }
        val notification = buildNotificationSafe(
            sessionKey = sessionKey,
            senderTitle = senderTitle,
            entries = queue,
            silent = true,
        )
        runCatching {
            manager.notify(sessionKey.hashCode(), notification)
        }.onFailure { error ->
            warnLog("OpenClaw reply notification update failed: ${error.javaClass.simpleName}: ${error.message}")
        }
    }

    private fun buildNotificationSafe(
        sessionKey: String,
        senderTitle: String,
        entries: List<MessageEntry>,
        silent: Boolean,
    ): Notification {
        val intent = launchIntentFactory(context, sessionKey, agentIdOf(sessionKey))
        val pendingIntent = PendingIntent.getActivity(
            context,
            sessionKey.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val latestText = entries.lastOrNull()?.text.orEmpty()

        val baseBuilder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(smallIconRes)
            .setContentTitle(senderTitle)
            .setContentText(latestText.take(200))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setOnlyAlertOnce(silent)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(if (silent) 0 else NotificationCompat.DEFAULT_ALL)
            .setWhen(entries.lastOrNull()?.timestamp ?: System.currentTimeMillis())
            .setShowWhen(true)
            .setContentIntent(pendingIntent)

        // 优先使用 MessagingStyle + Direct Reply；若厂商 ROM 或系统限制导致构建异常，降级为 BigTextStyle 确保提醒不丢失。
        val richApplied = runCatching {
            val senderPerson = Person.Builder().setName(senderTitle).build()
            val style = NotificationCompat.MessagingStyle(mePerson)
            entries.forEach { entry ->
                val person = if (entry.senderName == null) mePerson else senderPerson
                style.addMessage(entry.text, entry.timestamp, person)
            }
            baseBuilder.setStyle(style)
            replyIntentFactory?.let { factory ->
                val remoteInput = RemoteInput.Builder(KEY_REPLY_TEXT)
                    .setLabel("回复 $senderTitle")
                    .build()
                val replyAction = NotificationCompat.Action.Builder(
                    smallIconRes,
                    "回复",
                    factory(context, sessionKey, senderTitle),
                )
                    .addRemoteInput(remoteInput)
                    .setShowsUserInterface(false)
                    .setAllowGeneratedReplies(true)
                    .build()
                baseBuilder.addAction(replyAction)
            }
            true
        }.onFailure { error ->
            warnLog("OpenClaw rich notification fallback: ${error.javaClass.simpleName}: ${error.message}")
        }.getOrDefault(false)

        if (!richApplied) {
            val merged = entries.joinToString("\n") { it.text }
            baseBuilder.setStyle(NotificationCompat.BigTextStyle().bigText(merged))
        }
        return baseBuilder.build()
    }

    fun clear(sessionKey: String) {
        synchronized(pendingEntries) {
            pendingEntries.remove(sessionKey)
            lastAlertAt.remove(sessionKey)
        }
        manager.cancel(sessionKey.hashCode())
    }

    private fun agentIdOf(sessionKey: String): String =
        Regex("^agent:([^:]+):").find(sessionKey)?.groupValues?.getOrNull(1).orEmpty()

    companion object {
        const val CHANNEL_ID = "openclaw_messages_v2"
        const val KEY_REPLY_TEXT = "openclaw_reply_text"
        private const val LEGACY_CHANNEL_ID = "openclaw_messages"
        private const val MERGE_WINDOW_MS = 30_000L
        private const val MAX_STYLE_MESSAGES = 6
    }
}
