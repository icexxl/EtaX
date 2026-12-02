package io.github.icexxl.etax.channel.openclaw

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class OpenClawNotifierTest {

    @Test
    fun `notify creates high-importance channel, deletes legacy channel, and posts alertable message`() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("openclaw_messages", "Legacy", NotificationManager.IMPORTANCE_DEFAULT),
        )

        val notifier = OpenClawNotifier(
            context = app,
            smallIconRes = android.R.drawable.ic_dialog_info,
            launchIntentFactory = { ctx, sessionKey, _ ->
                Intent(ctx, ctx.javaClass).putExtra("session", sessionKey)
            },
            replyIntentFactory = { ctx, sessionKey, _ ->
                val replyIntent = Intent("test.REPLY").setPackage(ctx.packageName).putExtra("session", sessionKey)
                PendingIntent.getBroadcast(
                    ctx,
                    sessionKey.hashCode(),
                    replyIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
            },
        )

        val sessionKey = "agent:jarvis:eta:direct:c_1"
        val posted = notifier.notify(sessionKey, "Jarvis", "任务已完成")

        assertTrue(posted)
        assertNull(manager.getNotificationChannel("openclaw_messages"))
        val v2 = manager.getNotificationChannel(OpenClawNotifier.CHANNEL_ID)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, v2.importance)

        val active = shadowOf(manager).allNotifications
        assertEquals(1, active.size)
        val notification = active.single()
        assertEquals(OpenClawNotifier.CHANNEL_ID, notification.channelId)
        assertEquals(Notification.CATEGORY_MESSAGE, notification.category)
        assertNull(notification.group)
        assertEquals(1, notification.actions?.size)
        assertEquals(OpenClawNotifier.KEY_REPLY_TEXT, notification.actions?.first()?.remoteInputs?.first()?.resultKey)
    }
}
