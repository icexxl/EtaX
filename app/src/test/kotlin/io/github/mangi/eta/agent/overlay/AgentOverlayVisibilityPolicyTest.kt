package io.github.mangi.eta.agent.overlay

import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.agent.runtime.GuiControlStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentOverlayVisibilityPolicyTest {
    @Test
    fun plannedToolsAndWaitingForGuiDoNotRevealOrDismissTheEntrySurface() {
        val events = listOf(
            AgentEvent.AssistantBlockStart(1, AgentEvent.AssistantBlockKind.TOOL_CALL, 0, name = "tap"),
            AgentEvent.AssistantReceived(1, 0, "", listOf("launch_app", "observe_screen")),
            AgentEvent.ToolStarted(1, "tap-1", "tap", "点击"),
            AgentEvent.ToolStarted(1, "alarm-1", "set_alarm", "创建闹钟"),
            AgentEvent.GuiControlChanged(GuiControlStatus.Waiting),
            AgentEvent.GuiControlChanged(GuiControlStatus.Released),
        )
        events.forEach {
            assertFalse(AgentOverlayVisibilityPolicy.shouldRevealFor(it))
            assertFalse(AgentOverlayVisibilityPolicy.shouldDismissEntrySurfaceFor(it))
        }
    }

    @Test
    fun onlyAcquiredGuiControlDismissesTheEntrySurface() {
        val acquired = AgentEvent.GuiControlChanged(GuiControlStatus.Acquired)
        assertTrue(AgentOverlayVisibilityPolicy.shouldRevealFor(acquired))
        assertTrue(AgentOverlayVisibilityPolicy.shouldDismissEntrySurfaceFor(acquired))
        assertFalse(AgentOverlayVisibilityPolicy.shouldDismissEntrySurfaceFor(
            AgentEvent.GuiControlChanged(GuiControlStatus.UserPaused),
        ))
    }

    @Test
    fun completedForegroundToolsRevealTheOverlayAndAreRecordedAfterPreparation() {
        val finished = AgentEvent.ToolFinished(1, "observe-1", "observe_screen", "完成", 0, 0, success = true)
        assertTrue(AgentOverlayVisibilityPolicy.shouldRevealFor(finished))
        assertFalse(AgentOverlayVisibilityPolicy.shouldRecordForegroundExecution(finished, false))
        assertTrue(AgentOverlayVisibilityPolicy.shouldRecordForegroundExecution(finished, true))
        assertFalse(AgentOverlayVisibilityPolicy.shouldRecordForegroundExecution(finished.copy(success = false), true))
    }

    @Test
    fun backgroundToolsAndReleaseHaveNoForegroundSideEffects() {
        listOf("terminal", "terminal_job", "read_file", "browser_use", "web_search", "release_gui", "get_current_context")
            .forEach { name ->
                val event = AgentEvent.ToolFinished(1, "call", name, "完成", 0, 0)
                assertFalse(name, AgentOverlayVisibilityPolicy.shouldRevealFor(event))
                assertFalse(name, AgentOverlayVisibilityPolicy.requiresEntrySurfaceDismissal(name))
            }
        assertTrue(AgentOverlayVisibilityPolicy.requiresEntrySurfaceDismissal("set_alarm"))
        assertFalse(AgentOverlayVisibilityPolicy.isForegroundOperationTool("set_alarm"))
    }

    @Test
    fun etaUiRunsSuppressOverlayAndResultCardOnlyWhileEtaIsInForeground() {
        assertTrue(
            AgentOverlayVisibilityPolicy.shouldSuppressOverlayInEtaUi(
                handoffSource = AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE,
                etaUiInForeground = true,
            ),
        )
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldSuppressOverlayInEtaUi(
                handoffSource = AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE,
                etaUiInForeground = true,
                virtualDisplayActive = true,
            ),
        )
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldSuppressOverlayInEtaUi(
                handoffSource = AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE,
                etaUiInForeground = false,
            ),
        )
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldSuppressOverlayInEtaUi(
                handoffSource = AgentRuntimeWire.ETA_VOICE_HANDOFF_SOURCE,
                etaUiInForeground = true,
            ),
        )

        // 模型任务完成后不再弹出悬浮半屏结果卡片，统一由灵动岛持久展示。
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldShowResultCard(
                hasExecutedForegroundTool = true,
                handoffSource = AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE,
                etaUiInForeground = true,
            ),
        )
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldShowResultCard(
                hasExecutedForegroundTool = true,
                handoffSource = AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE,
                etaUiInForeground = false,
            ),
        )
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldShowResultCard(
                hasExecutedForegroundTool = true,
                handoffSource = AgentRuntimeWire.ETA_VOICE_HANDOFF_SOURCE,
                etaUiInForeground = true,
            ),
        )
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldShowResultCard(
                hasExecutedForegroundTool = false,
                handoffSource = AgentRuntimeWire.ETA_VOICE_HANDOFF_SOURCE,
                etaUiInForeground = false,
            ),
        )
    }

    @Test
    fun liveUpdateIsPromotedOnlyForActiveNonGuiRunsWithoutVisibleOverlays() {
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldSuppressLiveUpdate(
                capsuleVisible = false,
                resultCardVisible = false,
                virtualDisplayActive = false,
                hasActiveGuiOwner = false,
                allActiveRunsSilent = false,
                targetRunUsedGuiOverlay = false,
                targetRunFinalizing = false,
            ),
        )
        assertTrue(
            AgentOverlayVisibilityPolicy.shouldSuppressLiveUpdate(
                capsuleVisible = true,
                resultCardVisible = false,
                virtualDisplayActive = false,
                hasActiveGuiOwner = false,
                allActiveRunsSilent = false,
                targetRunUsedGuiOverlay = false,
                targetRunFinalizing = false,
            ),
        )
        assertTrue(
            AgentOverlayVisibilityPolicy.shouldSuppressLiveUpdate(
                capsuleVisible = false,
                resultCardVisible = true,
                virtualDisplayActive = false,
                hasActiveGuiOwner = false,
                allActiveRunsSilent = false,
                targetRunUsedGuiOverlay = false,
                targetRunFinalizing = false,
            ),
        )
        assertTrue(
            AgentOverlayVisibilityPolicy.shouldSuppressLiveUpdate(
                capsuleVisible = false,
                resultCardVisible = false,
                virtualDisplayActive = true,
                hasActiveGuiOwner = false,
                allActiveRunsSilent = false,
                targetRunUsedGuiOverlay = false,
                targetRunFinalizing = false,
            ),
        )
        assertTrue(
            AgentOverlayVisibilityPolicy.shouldSuppressLiveUpdate(
                capsuleVisible = false,
                resultCardVisible = false,
                virtualDisplayActive = false,
                hasActiveGuiOwner = true,
                allActiveRunsSilent = false,
                targetRunUsedGuiOverlay = false,
                targetRunFinalizing = false,
            ),
        )
        assertTrue(
            AgentOverlayVisibilityPolicy.shouldSuppressLiveUpdate(
                capsuleVisible = false,
                resultCardVisible = false,
                virtualDisplayActive = false,
                hasActiveGuiOwner = false,
                allActiveRunsSilent = true,
                targetRunUsedGuiOverlay = false,
                targetRunFinalizing = false,
            ),
        )
        assertTrue(
            AgentOverlayVisibilityPolicy.shouldSuppressLiveUpdate(
                capsuleVisible = false,
                resultCardVisible = false,
                virtualDisplayActive = false,
                hasActiveGuiOwner = false,
                allActiveRunsSilent = false,
                targetRunUsedGuiOverlay = true,
                targetRunFinalizing = false,
            ),
        )
        assertTrue(
            AgentOverlayVisibilityPolicy.shouldSuppressLiveUpdate(
                capsuleVisible = false,
                resultCardVisible = false,
                virtualDisplayActive = false,
                hasActiveGuiOwner = false,
                allActiveRunsSilent = false,
                targetRunUsedGuiOverlay = false,
                targetRunFinalizing = true,
            ),
        )
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldSuppressLiveUpdate(
                capsuleVisible = false,
                resultCardVisible = false,
                virtualDisplayActive = true,
                hasActiveGuiOwner = false,
                allActiveRunsSilent = false,
                targetRunUsedGuiOverlay = false,
                targetRunFinalizing = false,
                routeVirtualDisplayToLiveUpdate = true,
            ),
        )
    }

    @Test
    fun virtualDisplayRoutesCollapsedStatusToLiveUpdateWhenSupported() {
        assertTrue(
            AgentOverlayVisibilityPolicy.shouldRouteVirtualDisplayToLiveUpdate(
                virtualDisplayActive = true,
                supportsLiveUpdate = true,
                stageExpanded = false,
                hasPendingConfirmation = false,
            ),
        )
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldRouteVirtualDisplayToLiveUpdate(
                virtualDisplayActive = false,
                supportsLiveUpdate = true,
            ),
        )
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldRouteVirtualDisplayToLiveUpdate(
                virtualDisplayActive = true,
                supportsLiveUpdate = false,
            ),
        )
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldRouteVirtualDisplayToLiveUpdate(
                virtualDisplayActive = true,
                supportsLiveUpdate = true,
                stageExpanded = true,
            ),
        )
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldRouteVirtualDisplayToLiveUpdate(
                virtualDisplayActive = true,
                supportsLiveUpdate = true,
                hasPendingConfirmation = true,
            ),
        )
        assertTrue(
            AgentOverlayVisibilityPolicy.shouldRouteVirtualDisplayToLiveUpdate(
                virtualDisplayActive = false,
                supportsLiveUpdate = true,
                virtualDisplayPreparing = true,
            ),
        )
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldRouteVirtualDisplayToLiveUpdate(
                virtualDisplayActive = false,
                supportsLiveUpdate = false,
                virtualDisplayPreparing = true,
            ),
        )
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldRouteVirtualDisplayToLiveUpdate(
                virtualDisplayActive = false,
                supportsLiveUpdate = true,
                hasPendingConfirmation = true,
                virtualDisplayPreparing = true,
            ),
        )
    }

    @Test
    fun preparingVirtualDisplaySuppressesAmbientOverlayOnlyWhilePendingAndUnexpanded() {
        assertTrue(
            AgentOverlayVisibilityPolicy.shouldSuppressOverlayWhilePreparingVirtualDisplay(
                virtualDisplayPreparing = true,
                virtualDisplayActive = false,
            ),
        )
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldSuppressOverlayWhilePreparingVirtualDisplay(
                virtualDisplayPreparing = false,
                virtualDisplayActive = false,
            ),
        )
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldSuppressOverlayWhilePreparingVirtualDisplay(
                virtualDisplayPreparing = true,
                virtualDisplayActive = true,
            ),
        )
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldSuppressOverlayWhilePreparingVirtualDisplay(
                virtualDisplayPreparing = true,
                virtualDisplayActive = false,
                stageExpanded = true,
            ),
        )
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldSuppressOverlayWhilePreparingVirtualDisplay(
                virtualDisplayPreparing = true,
                virtualDisplayActive = false,
                hasPendingConfirmation = true,
            ),
        )
    }
}
