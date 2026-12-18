package io.github.mangi.eta.agent.overlay

import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.agent.runtime.GuiControlStatus
import io.github.mangi.eta.agent.tool.AgentConsolidatedTools
import io.github.mangi.eta.agent.tool.AgentToolRequirements

/** 浮窗只跟随实际手机操作权；模型正在生成工具参数不表示已经可以操作前台。 */
internal object AgentOverlayVisibilityPolicy {
    fun shouldRevealFor(event: AgentEvent): Boolean = when (event) {
        is AgentEvent.GuiControlChanged -> event.status == GuiControlStatus.Acquired
        is AgentEvent.ToolFinished -> isForegroundOperationTool(event.name)
        is AgentEvent.ToolImagesAttached -> isForegroundOperationTool(event.toolName)
        is AgentEvent.ConfirmationRequested -> true
        else -> false
    }

    fun shouldDismissEntrySurfaceFor(event: AgentEvent): Boolean =
        event is AgentEvent.GuiControlChanged && event.status == GuiControlStatus.Acquired

    internal fun isForegroundOperationTool(name: String?): Boolean =
        AgentToolRequirements.requiresGuiControl(name)

    internal fun requiresEntrySurfaceDismissal(name: String?): Boolean =
        AgentToolRequirements.requiresGuiControl(name) || AgentToolRequirements.hasForegroundIntentFallback(name)

    internal fun shouldRecordForegroundExecution(
        event: AgentEvent,
        entrySurfaceReady: Boolean,
        usedGuiOverlay: Boolean = false,
    ): Boolean = entrySurfaceReady && event is AgentEvent.ToolFinished &&
        event.success != false &&
        (requiresEntrySurfaceDismissal(event.name) || (usedGuiOverlay && event.name == AgentConsolidatedTools.ALARM.name))

    /**
     * App 自身聊天页发起的任务，当用户仍停留在 Eta 前台且未启用后台虚拟屏时不再叠加系统浮窗，
     * 避免遮挡已经在展示实时过程的对话流；若后台虚拟屏已激活，在不支持灵动岛的设备上保留顶部微缩镜胶囊。
     */
    internal fun shouldSuppressOverlayInEtaUi(
        handoffSource: String?,
        etaUiInForeground: Boolean,
        virtualDisplayActive: Boolean = false,
    ): Boolean = !virtualDisplayActive &&
        etaUiInForeground &&
        handoffSource == AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE

    /**
     * Android 16+ 支持灵动岛/流体云（Live Update）时，后台虚拟屏默认收起态的“思考中/操作中”
     * 改由灵动岛展示，隐藏顶部重复悬浮胶囊；用户主动点击展开画廊预览或出现待确认卡片时再切回悬浮画布。
     */
    internal fun shouldRouteVirtualDisplayToLiveUpdate(
        virtualDisplayActive: Boolean,
        supportsLiveUpdate: Boolean,
        stageExpanded: Boolean = false,
        hasPendingConfirmation: Boolean = false,
        virtualDisplayPreparing: Boolean = false,
    ): Boolean = (virtualDisplayActive || virtualDisplayPreparing) &&
        supportsLiveUpdate &&
        !stageExpanded &&
        !hasPendingConfirmation

    /**
     * 虚拟屏正在准备创建/接管期间（尚未激活且未展开/无待确认弹窗），暂不挂载物理主屏浮窗与四边流光，
     * 避免切后台后先闪一下主屏流彩再切入虚拟屏。
     */
    internal fun shouldSuppressOverlayWhilePreparingVirtualDisplay(
        virtualDisplayPreparing: Boolean,
        virtualDisplayActive: Boolean,
        stageExpanded: Boolean = false,
        hasPendingConfirmation: Boolean = false,
    ): Boolean = virtualDisplayPreparing && !virtualDisplayActive && !stageExpanded && !hasPendingConfirmation

    /**
     * 模型任务完成后不再弹出悬浮半屏结果卡片；统一交由灵动岛（Live Update）显示“已完成”
     * 并持久保留至用户打开对应会话查看或手动关闭。
     */
    internal fun shouldShowResultCard(
        hasExecutedForegroundTool: Boolean,
        handoffSource: String?,
        etaUiInForeground: Boolean,
    ): Boolean = false

    /**
     * 决定是否撤销执行通知的 Live Update（灵动岛 / 流体云）提升，仅保留普通前台通知：
     * - EtaX 浮层（运行胶囊、结果弹框、展开中的虚拟屏）或活动 GUI 控制权在场时，始终与系统顶栏胶囊互斥；
     * - 当虚拟屏收起态已路由至灵动岛（[routeVirtualDisplayToLiveUpdate] 为 true）时，允许保留灵动岛提升；
     * - 已进入前台 GUI 展示渠道或正在收尾提交的 run，不再在释放胶囊与结果弹框衔接的空窗期回弹灵动岛；
     * - 仅有静默定时任务在跑时同样不申请提升。
     */
    internal fun shouldSuppressLiveUpdate(
        capsuleVisible: Boolean,
        resultCardVisible: Boolean,
        virtualDisplayActive: Boolean,
        hasActiveGuiOwner: Boolean,
        allActiveRunsSilent: Boolean,
        targetRunUsedGuiOverlay: Boolean,
        targetRunFinalizing: Boolean,
        routeVirtualDisplayToLiveUpdate: Boolean = false,
    ): Boolean {
        if (allActiveRunsSilent || capsuleVisible || resultCardVisible) return true
        if (routeVirtualDisplayToLiveUpdate) return false
        return virtualDisplayActive ||
            hasActiveGuiOwner ||
            targetRunUsedGuiOverlay ||
            targetRunFinalizing
    }
}
