package io.github.mangi.eta.agent.runtime

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Looper
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.overlay.AgentOverlayStatus
import io.github.mangi.eta.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AgentExecutionServiceTest {
    @Test
    @Config(sdk = [34, 36])
    fun agentRunPromotionEndsWhileTerminalSessionRemains() {
        val context = RuntimeEnvironment.getApplication()
        val leaseId = "test:terminal-session"
        assertTrue(AgentExecutionService.acquire(context, leaseId) {})
        AgentExecutionService.updateRunStatus(context, AgentOverlayStatus.Reasoning, activeRunCount = 1)
        shadowOf(Looper.getMainLooper()).idle()
        val controller = Robolectric.buildService(AgentExecutionService::class.java).create()
        try {
            val notification = requireNotNull(shadowOf(controller.get()).lastForegroundNotification)
            assertEquals(Build.VERSION.SDK_INT >= 36, notification.extras.getBoolean("android.requestPromotedOngoing"))
            if (Build.VERSION.SDK_INT >= 36) {
                assertNull(notification.extras.getString(Notification.EXTRA_TEMPLATE))
                assertLiveUpdateEligible(notification)
                assertEquals(context.getString(R.string.overlay_reasoning), notification.extras.getString("android.shortCriticalText"))
                assertNull(notification.getLargeIcon())
            }

            AgentExecutionService.updateRunStatus(context, null, activeRunCount = 0)
            shadowOf(Looper.getMainLooper()).idle()
            val remaining = context.getSystemService(NotificationManager::class.java).activeNotifications.single().notification
            assertFalse(remaining.extras.getBoolean("android.requestPromotedOngoing"))
            assertNull(remaining.extras.getString("android.shortCriticalText"))
            assertNull(remaining.getLargeIcon())
            assertTrue(remaining.flags and Notification.FLAG_ONGOING_EVENT != 0)
        } finally {
            AgentExecutionService.release(leaseId)
            shadowOf(Looper.getMainLooper()).idle()
            controller.destroy()
        }
    }

    @Test
    fun foregroundExecutionUsesOnlyServiceTypesSupportedByThePlatform() {
        val controller = Robolectric.buildService(AgentExecutionService::class.java).create()
        try {
            val service = controller.get()
            assertNotNull(shadowOf(service).lastForegroundNotification)
            assertEquals(
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                service.foregroundServiceType,
            )
        } finally {
            controller.destroy()
        }
    }

    @Test
    @Config(sdk = [36])
    fun liveUpdateSeparatesTaskProgressAndChipWithTargetConversationIntent() {
        val context = RuntimeEnvironment.getApplication()
        val leaseId = "test:title-run"
        assertTrue(AgentExecutionService.acquire(context, leaseId) {})
        AgentExecutionService.updateRunStatus(
            context = context,
            status = AgentOverlayStatus.RunningTool("tap_element"),
            activeRunCount = 1,
            conversationId = "conv-42",
            startedAtEpochMs = 1_700_000_000_000L,
            taskTitle = TASK_TITLE,
        )
        shadowOf(Looper.getMainLooper()).idle()
        val controller = Robolectric.buildService(AgentExecutionService::class.java).create()
        try {
            val notification = requireNotNull(shadowOf(controller.get()).lastForegroundNotification)
            assertNull(notification.extras.getString(Notification.EXTRA_TEMPLATE))
            assertLiveUpdateEligible(notification)
            assertEquals(TASK_TITLE, notification.title())
            // 正文必须非空：AOSP 模板在仅有标题时会让左侧图标压住操作按钮。
            assertEquals(context.getString(R.string.tool_tap_element), notification.text())
            assertNull(notification.getLargeIcon())
            assertTrue(notification.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
            assertEquals(context.getString(R.string.execution_chip_running), notification.extras.getString("android.shortCriticalText"))
            assertEquals(
                listOf(
                    context.getString(R.string.execution_action_open),
                    context.getString(R.string.execution_action_stop),
                ),
                notification.actions.map { it.title.toString() },
            )
            assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
            val publicVersion = requireNotNull(notification.publicVersion)
            assertEquals(context.getString(R.string.execution_title), publicVersion.title())
            assertEquals(context.getString(R.string.execution_chip_running), publicVersion.text())
            val launchIntent = shadowOf(notification.contentIntent).savedIntent
            assertEquals(MainActivity.ACTION_OPEN_CONVERSATION_ID, launchIntent.action)
            assertEquals("conv-42", launchIntent.getStringExtra(MainActivity.EXTRA_CONVERSATION_ID))

            // GUI 悬浮胶囊接管顶部时，撤销 Live Update 提升，仅保留普通前台通知。
            AgentExecutionService.updateRunStatus(
                context = context,
                status = AgentOverlayStatus.RunningTool("tap_element"),
                activeRunCount = 1,
                conversationId = "conv-42",
                startedAtEpochMs = 1_700_000_000_000L,
                taskTitle = TASK_TITLE,
                suppressLiveUpdate = true,
            )
            shadowOf(Looper.getMainLooper()).idle()
            val demoted = activeNotification(context)
            assertFalse(demoted.extras.getBoolean("android.requestPromotedOngoing"))
            assertNull(demoted.extras.getString("android.shortCriticalText"))
            assertEquals(TASK_TITLE, demoted.title())
            assertTrue(demoted.flags and Notification.FLAG_ONGOING_EVENT != 0)
        } finally {
            AgentExecutionService.release(leaseId)
            shadowOf(Looper.getMainLooper()).idle()
            controller.destroy()
        }
    }

    @Test
    @Config(sdk = [36])
    fun lockScreenRedactsTaskTitleUntilUserUnlocks() {
        val context = RuntimeEnvironment.getApplication()
        val leaseId = "test:lock-screen"
        assertTrue(AgentExecutionService.acquire(context, leaseId) {})
        AgentExecutionService.updateRunStatus(
            context = context,
            status = AgentOverlayStatus.Reasoning,
            activeRunCount = 1,
            taskTitle = TASK_TITLE,
        )
        shadowOf(Looper.getMainLooper()).idle()
        val controller = Robolectric.buildService(AgentExecutionService::class.java).create()
        try {
            assertEquals(TASK_TITLE, requireNotNull(shadowOf(controller.get()).lastForegroundNotification).title())

            context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
            val locked = activeNotification(context)
            assertEquals(context.getString(R.string.execution_title), locked.title())
            assertEquals(context.getString(R.string.overlay_reasoning), locked.text())
            assertLiveUpdateEligible(locked)

            context.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(TASK_TITLE, activeNotification(context).title())
        } finally {
            AgentExecutionService.release(leaseId)
            shadowOf(Looper.getMainLooper()).idle()
            controller.destroy()
        }
    }

    @Test
    @Config(sdk = [36])
    fun multipleRunsUseTaskCountAsTitle() {
        val context = RuntimeEnvironment.getApplication()
        val content = ExecutionNotificationContent.of(context.resources, AgentOverlayStatus.GeneratingAnswer, 3, TASK_TITLE)
        assertEquals(context.resources.getQuantityString(R.plurals.execution_title_tasks, 3, 3), content.title)
        assertEquals(content.title, content.publicTitle)
        assertEquals(context.getString(R.string.overlay_generating_answer), content.text)
        assertEquals(context.getString(R.string.execution_chip_answering), content.chipText)
    }

    @Test
    fun taskSummaryUsesFirstLineCollapsedAndTruncatedByCodePoint() {
        assertEquals("", executionTaskSummary(" \n\t "))
        assertEquals("帮我 订票", executionTaskSummary("\n  帮我\t  订票 \n第二行细节"))
        val long = "😀".repeat(60)
        val summary = executionTaskSummary(long)
        assertEquals("😀".repeat(48) + "…", summary)
    }

    /**
     * 逐项核对 Android 16 Live Update 的结构条件；Robolectric 的 aconfig 默认值会让
     * `hasPromotableCharacteristics()` 走旧规格分支，不能代表真实设备。
     */
    private fun assertLiveUpdateEligible(notification: Notification) {
        assertTrue(notification.extras.getBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING))
        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertFalse(notification.title().isNullOrBlank())
        assertFalse(notification.text().isNullOrBlank())
        assertNull(notification.extras.getString(Notification.EXTRA_TEMPLATE))
        assertFalse(notification.extras.getBoolean(Notification.EXTRA_COLORIZED))
        assertTrue(notification.flags and Notification.FLAG_GROUP_SUMMARY == 0)
        assertNull(notification.contentView)
        assertNull(notification.bigContentView)
    }

    @Test
    @Config(sdk = [36])
    fun backgroundCommandsDescribeThemselvesAndOpenTheTerminal() {
        val context = RuntimeEnvironment.getApplication()
        val leaseId = "test:background-commands"
        assertTrue(AgentExecutionService.acquire(context, leaseId) {})
        AgentExecutionService.updateBackgroundCommands(listOf("抓取系统日志", "logcat -b all\n-f /data/local/tmp/eta/test.log"))
        shadowOf(Looper.getMainLooper()).idle()
        val controller = Robolectric.buildService(AgentExecutionService::class.java).create()
        try {
            val notification = requireNotNull(shadowOf(controller.get()).lastForegroundNotification)
            assertEquals(context.resources.getQuantityString(R.plurals.execution_bg_cmd_running, 2, 2), notification.title())
            assertEquals("抓取系统日志 · logcat -b all", notification.text())
            assertFalse(notification.extras.getBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING))
            assertEquals(MainActivity.ACTION_OPEN_TERMINAL, shadowOf(notification.contentIntent).savedIntent.action)
            assertEquals(
                listOf(context.getString(R.string.execution_action_open), context.getString(R.string.execution_action_stop)),
                notification.actions.map { it.title.toString() },
            )
            assertEquals(context.getString(R.string.execution_bg_cmd_open_hint), requireNotNull(notification.publicVersion).text())

            // 还有其他任务时停止按钮会一并结束它们，退回通用文案。
            assertTrue(AgentExecutionService.acquire(context, "test:terminal-session") {})
            shadowOf(Looper.getMainLooper()).idle()
            controller.startCommand(0, 2)
            val mixed = activeNotification(context)
            assertEquals(context.getString(R.string.execution_title), mixed.title())
            assertEquals(context.getString(R.string.execution_stop), mixed.actions.single().title.toString())
        } finally {
            AgentExecutionService.updateBackgroundCommands(emptyList())
            AgentExecutionService.release("test:terminal-session")
            AgentExecutionService.release(leaseId)
            shadowOf(Looper.getMainLooper()).idle()
            controller.destroy()
        }
    }

    @Test
    @Config(sdk = [34, 36])
    fun backgroundCompletionStaysInCapsuleWithoutPostingDuplicateNotification() {
        val context = RuntimeEnvironment.getApplication()
        val leaseId = "run:test-completion"
        val manager = context.getSystemService(NotificationManager::class.java)
        assertTrue(AgentExecutionService.acquire(context, leaseId) {})
        AgentExecutionService.updateRunStatus(
            context = context,
            status = AgentOverlayStatus.GeneratingAnswer,
            activeRunCount = 1,
            conversationId = "conv-99",
        )
        shadowOf(Looper.getMainLooper()).idle()
        val controller = Robolectric.buildService(AgentExecutionService::class.java).create()
        try {
            AgentExecutionService.publishCompletion(
                context = context,
                success = true,
                preview = "最终回答内容",
                conversationId = "conv-99",
                isAppForeground = false,
            )
            AgentExecutionService.release(leaseId)
            shadowOf(Looper.getMainLooper()).idle()

            val active = manager.activeNotifications
            assertEquals(1, active.size)
            val sbn = active.single()
            assertEquals(1107, sbn.id)
            assertEquals(
                context.getString(R.string.execution_completed_title),
                sbn.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            )
            assertEquals(
                "最终回答内容",
                sbn.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )
            if (Build.VERSION.SDK_INT >= 36) {
                assertTrue(sbn.notification.extras.getBoolean("android.requestPromotedOngoing"))
                assertEquals(
                    context.getString(R.string.execution_chip_completed),
                    sbn.notification.extras.getString("android.shortCriticalText"),
                )
            }

            // 后台完成态灵动岛持久保留，不会在 30 秒后自动消失；直到用户打开对应会话才收起。
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMinutes(5))
            assertEquals(1, manager.activeNotifications.size)

            AgentExecutionService.dismissCompletionIfViewed(conversationId = "other-conv")
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, manager.activeNotifications.size)

            AgentExecutionService.dismissCompletionIfViewed(conversationId = "conv-99")
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(manager.activeNotifications.isEmpty())
        } finally {
            AgentExecutionService.release(leaseId)
            shadowOf(Looper.getMainLooper()).idle()
            controller.destroy()
        }
    }

    @Test
    @Config(sdk = [36])
    fun openClawCompletionPersistsInIslandUntilMatchingSessionIsOpened() {
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(NotificationManager::class.java)
        val leaseId = AgentExecutionService.OPENCLAW_LEASE_ID
        assertTrue(AgentExecutionService.acquire(context, leaseId) {})
        val controller = Robolectric.buildService(AgentExecutionService::class.java).create()
        try {
            AgentExecutionService.publishCompletion(
                context = context,
                success = true,
                preview = "OpenClaw 已整理完文档",
                openClawSessionKey = "agent:main:eta:direct:doc",
                customTitle = "OpenClaw 已回复",
                isAppForeground = false,
                persistUntilOpened = true,
            )
            AgentExecutionService.release(leaseId)
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(1, manager.activeNotifications.size)
            val sbn = manager.activeNotifications.single()
            assertEquals("OpenClaw 已回复", sbn.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
            assertTrue(sbn.notification.extras.getBoolean("android.requestPromotedOngoing"))

            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMinutes(10))
            assertEquals(1, manager.activeNotifications.size)

            AgentExecutionService.dismissCompletionIfViewed(openClawSessionKey = "agent:main:eta:direct:doc")
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(manager.activeNotifications.isEmpty())
        } finally {
            AgentExecutionService.dismissCompletion()
            AgentExecutionService.release(leaseId)
            shadowOf(Looper.getMainLooper()).idle()
            controller.destroy()
        }
    }

    @Test
    @Config(sdk = [36])
    fun virtualDisplayReasoningPromotesToLiveUpdateWithPreviewAction() {
        val context = RuntimeEnvironment.getApplication()
        val leaseId = "test:vd-live-update"
        assertTrue(AgentExecutionService.acquire(context, leaseId) {})
        AgentExecutionService.updateRunStatus(
            context = context,
            status = AgentOverlayStatus.Reasoning,
            activeRunCount = 1,
            conversationId = "conv-vd",
            startedAtEpochMs = 1_700_000_000_000L,
            suppressLiveUpdate = false,
            detailText = "正在虚拟屏中分析美团页面结构",
            virtualDisplayActive = true,
            virtualDisplayAppName = "美团",
        )
        shadowOf(Looper.getMainLooper()).idle()
        val controller = Robolectric.buildService(AgentExecutionService::class.java).create()
        try {
            val notification = requireNotNull(shadowOf(controller.get()).lastForegroundNotification)
            assertLiveUpdateEligible(notification)
            assertTrue(notification.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
            assertEquals(
                "美团 · ${context.getString(R.string.overlay_reasoning)}",
                notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            )
            assertEquals(
                "正在虚拟屏中分析美团页面结构",
                notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )
            val fallbackContent = ExecutionNotificationContent.of(
                resources = context.resources,
                status = AgentOverlayStatus.Reasoning,
                taskCount = 1,
                taskTitle = "",
                detailText = "",
                virtualDisplayActive = true,
                virtualDisplayAppName = "美团",
            )
            assertEquals(
                "美团 · ${context.getString(R.string.overlay_reasoning)}",
                fallbackContent.title,
            )
            assertEquals(
                context.getString(R.string.overlay_reasoning),
                fallbackContent.text,
            )
            assertEquals(
                context.getString(R.string.overlay_reasoning),
                notification.extras.getString("android.shortCriticalText"),
            )
            assertEquals(
                listOf(
                    context.getString(R.string.execution_action_open_chat),
                    context.getString(R.string.execution_action_stop),
                ),
                notification.actions.map { it.title.toString() },
            )
            val cardTapIntent = shadowOf(notification.contentIntent).savedIntent
            assertEquals(VirtualDisplayStageBridgeActivity::class.java.name, cardTapIntent.component?.className)
            val openChatIntent = shadowOf(notification.actions[0].actionIntent).savedIntent
            assertEquals(MainActivity.ACTION_OPEN_CONVERSATION_ID, openChatIntent.action)
            assertEquals("conv-vd", openChatIntent.getStringExtra(MainActivity.EXTRA_CONVERSATION_ID))
        } finally {
            AgentExecutionService.release(leaseId)
            shadowOf(Looper.getMainLooper()).idle()
            controller.destroy()
        }
    }

    private fun activeNotification(context: Application): Notification =
        context.getSystemService(NotificationManager::class.java).activeNotifications.single().notification

    private fun Notification.title(): String? = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()

    private fun Notification.text(): String? = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()

    private companion object {
        const val TASK_TITLE = "帮我订明天去上海的高铁"
    }
}
