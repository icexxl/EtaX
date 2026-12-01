package io.github.icexxl.etax.channel.openclaw

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.app.RemoteInput
import io.github.icexxl.etax.host.EtaXHost
import io.github.mangi.eta.core.AndroidAgentLogger
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 接收 OpenClaw 通知栏快捷回复（RemoteInput），后台直连 Gateway 发送消息，
 * 无需切回应用界面即可完成回复。
 */
class OpenClawReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_DIRECT_REPLY) return
        val sessionKey = intent.getStringExtra(EXTRA_SESSION_KEY).orEmpty().trim()
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "OpenClaw" }
        val replyText = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(OpenClawNotifier.KEY_REPLY_TEXT)
            ?.toString()
            ?.trim()
            .orEmpty()
        if (sessionKey.isEmpty() || replyText.isEmpty()) return

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        receiverScope.launch {
            try {
                val settings = OpenClawSettings(appContext)
                val config = settings.load()
                if (!config.isConfigured) {
                    showToast(appContext, "OpenClaw 尚未配置，无法回复")
                    return@launch
                }
                val clientMsgId = "notif-" + UUID.randomUUID()
                val notifier = EtaXHost.createOpenClawNotifier(appContext)
                EtaXHost.createOpenClawClient()
                    .postInbound(config.copy(conversationId = sessionKey), replyText, clientMsgId)
                    .fold(
                        onSuccess = {
                            runCatching { notifier.appendSentReply(sessionKey, title, replyText) }
                            AndroidAgentLogger.debug { "openclaw.reply: sent session=$sessionKey" }
                        },
                        onFailure = { failure ->
                            runCatching { notifier.notify(sessionKey, title, "回复发送失败：${failure.message ?: "请稍后重试"}") }
                            showToast(appContext, "回复失败：${failure.message ?: "网络异常"}")
                        },
                    )
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun showToast(context: Context, text: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        const val ACTION_DIRECT_REPLY = "io.github.icexxl.etax.action.OPENCLAW_DIRECT_REPLY"
        const val EXTRA_SESSION_KEY = "openclaw_session_key"
        const val EXTRA_TITLE = "openclaw_title"

        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
