package io.github.mangi.eta.agent.runtime

import android.app.Activity
import android.os.Bundle

/**
 * 流体云 / 通知卡片主体点击的无感透明桥接 Activity。
 *
 * Android 12+ 使用 Activity PendingIntent 才能让 SystemUI 稳定收起通知栏/流体云且不触碰 trampoline 限制；
 * 独立空 taskAffinity + 透明无动画主题确保不拉起 MainActivity、不打断当前前台应用、不进入最近任务。
 */
internal class VirtualDisplayStageBridgeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        AgentExecutionService.requestOpenVirtualDisplayStage()
        finish()
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
    }
}
