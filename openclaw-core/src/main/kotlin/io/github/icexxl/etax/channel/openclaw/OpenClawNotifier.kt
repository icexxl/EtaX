package io.github.icexxl.etax.channel.openclaw

import android.Manifest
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
 * 不使用前台服务，只发普通通知；同一会话 30 秒内的多条消息以 MessagingStyle 合并（只响一次），
 * 并支持通知栏快捷回复（Direct Reply）。
 */
class OpenClawNotifier(
    private val context: Context,
    private val smallIconRes: Int,
    private val launchIntentFactory: (context: Context, sessionKey: String, agentId: String) -> Intent,
    private val replyIntentFactory: ((context: Context, sessionKey: String, title: String) -> PendingIntent)? = null,
    private val debugLog: (() -> String) -> Unit = {},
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
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "OpenClaw 消息", NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    private fun canNotify(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return manager.areNotificationsEnabled()
    }

    /**
     * @param sessionKey 会话 key，用于通知分组与深链
     * @param title      展示标题（agent 名或会话 label）
     * @param text       消息正文
     */
    fun notify(sessionKey: String, title: String, text: String) {
        if (!canNotify()) {
            debugLog { "OpenClaw notification skipped: permission_unavailable" }
            return
        }
        ensureChannel()

        val senderTitle = title.ifBlank { "OpenClaw" }
        val now = System.currentTimeMillis()
        val last = lastAlertAt[sessionKey] ?: 0L
        val merge = now - last < MERGE_WINDOW_MS
        val queue = synchronized(pendingEntries) {
            val existing = if (merge) pendingEntries.getOrPut(sessionKey) { ArrayDeque() } else {
                ArrayDeque<MessageEntry>().also { pendingEntries[sessionKey] = it }
            }
            if (existing.lastOrNull()?.let { it.senderName == senderTitle && it.text == text } != true) {
                existing.addLast(MessageEntry(senderName = senderTitle, text = text, timestamp = now))
                while (existing.size > MAX_STYLE_MESSAGES) existing.removeFirst()
            }
            existing.toList()
        }
        lastAlertAt[sessionKey] = now

        val notification = buildNotification(
            sessionKey = sessionKey,
            senderTitle = senderTitle,
            entries = queue,
            silent = merge,
        )
        debugLog { "OpenClaw notification posted: merged=$merge count=${queue.size}" }
        manager.notify(sessionKey.hashCode(), notification)
    }

    /** 通知栏快捷回复发送成功后，将本人的回复追加到通知气泡并停止加载态。 */
    fun appendSentReply(sessionKey: String, title: String, replyText: String) {
        if (!canNotify()) return
        ensureChannel()
        val senderTitle = title.ifBlank { "OpenClaw" }
        val now = System.currentTimeMillis()
        val queue = synchronized(pendingEntries) {
            val existing = pendingEntries.getOrPut(sessionKey) { ArrayDeque() }
            existing.addLast(MessageEntry(senderName = null, text = replyText, timestamp = now))
            while (existing.size > MAX_STYLE_MESSAGES) existing.removeFirst()
            existing.toList()
        }
        lastAlertAt[sessionKey] = now
        val notification = buildNotification(
            sessionKey = sessionKey,
            senderTitle = senderTitle,
            entries = queue,
            silent = true,
        )
        manager.notify(sessionKey.hashCode(), notification)
    }

    private fun buildNotification(
        sessionKey: String,
        senderTitle: String,
        entries: List<MessageEntry>,
        silent: Boolean,
    ): android.app.Notification {
        val intent = launchIntentFactory(context, sessionKey, agentIdOf(sessionKey))
        val pendingIntent = PendingIntent.getActivity(
            context,
            sessionKey.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val senderPerson = Person.Builder().setName(senderTitle).build()
        val style = NotificationCompat.MessagingStyle(mePerson)
        entries.forEach { entry ->
            val person = if (entry.senderName == null) mePerson else senderPerson
            style.addMessage(entry.text, entry.timestamp, person)
        }
        val latestText = entries.lastOrNull()?.text.orEmpty()

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(smallIconRes)
            .setContentTitle(senderTitle)
            .setContentText(latestText.take(200))
            .setStyle(style)
            .setGroup(GROUP_KEY)
            .setAutoCancel(true)
            .setOnlyAlertOnce(silent)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)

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
            builder.addAction(replyAction)
        }

        return builder.build()
    }

    fun clear(sessionKey: String) {
        synchronized(pendingEntries) {
            pendingEntries.remove(sessionKey)
        }
        lastAlertAt.remove(sessionKey)
        manager.cancel(sessionKey.hashCode())
    }

    private fun agentIdOf(sessionKey: String): String =
        Regex("^agent:([^:]+):").find(sessionKey)?.groupValues?.getOrNull(1).orEmpty()

    companion object {
        const val KEY_REPLY_TEXT = "openclaw_reply_text"
        private const val CHANNEL_ID = "openclaw_messages"
        private const val GROUP_KEY = "io.github.icexxl.etax.OPENCLAW_MESSAGES"
        private const val MERGE_WINDOW_MS = 30_000L
        private const val MAX_STYLE_MESSAGES = 6
    }
}
