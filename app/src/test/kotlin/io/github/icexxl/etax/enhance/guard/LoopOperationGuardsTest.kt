package io.github.icexxl.etax.enhance.guard

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LoopOperationGuardsTest {
    @Test
    fun consecutiveFailuresNudgeThenStopAndResetOnSteering() {
        val guards = LoopOperationGuards()
        val failJson = JSONObject().put("ok", false).put("code", "TAP_FAILED").toString()

        assertTrue(guards.recordOutcome("tap", "{}", failJson) is LoopOperationGuards.GuardOutcome.Continue)
        assertTrue(guards.recordOutcome("tap", "{}", failJson) is LoopOperationGuards.GuardOutcome.Continue)

        val nudge = guards.recordOutcome("tap", "{}", failJson)
        assertTrue(nudge is LoopOperationGuards.GuardOutcome.Nudge)
        assertEquals(LoopOperationGuards.RULE_CONSECUTIVE_FAILURES, (nudge as LoopOperationGuards.GuardOutcome.Nudge).rule)

        assertTrue(guards.recordOutcome("tap", "{}", failJson) is LoopOperationGuards.GuardOutcome.Continue)

        guards.resetForSteering()
        assertTrue(guards.recordOutcome("tap", "{}", failJson) is LoopOperationGuards.GuardOutcome.Continue)

        repeat(3) { guards.recordOutcome("tap", "{}", failJson) }
        val stop = guards.recordOutcome("tap", "{}", failJson)
        assertTrue(stop is LoopOperationGuards.GuardOutcome.Stop)
        assertEquals(LoopOperationGuards.CODE_LOOP_GUARD_TRIGGERED, (stop as LoopOperationGuards.GuardOutcome.Stop).code)
    }

    @Test
    fun noProgressStreakNudgesThenStops() {
        val guards = LoopOperationGuards()
        fun actionResult(sig: String, changed: Boolean): String = JSONObject()
            .put("ok", true)
            .put("after", JSONObject().put("tree_signature", sig).put("screen_changed", changed))
            .toString()

        assertTrue(guards.recordOutcome("tap", "{}", actionResult("sig-1", true)) is LoopOperationGuards.GuardOutcome.Continue)
        assertTrue(guards.recordOutcome("tap", "{}", actionResult("sig-1", false)) is LoopOperationGuards.GuardOutcome.Continue)
        assertTrue(guards.recordOutcome("tap", "{}", actionResult("sig-1", false)) is LoopOperationGuards.GuardOutcome.Continue)
        val nudge = guards.recordOutcome("tap", "{}", actionResult("sig-1", false))
        assertTrue(nudge is LoopOperationGuards.GuardOutcome.Nudge)
        assertTrue(guards.recordOutcome("tap", "{}", actionResult("sig-1", false)) is LoopOperationGuards.GuardOutcome.Continue)
        val stop = guards.recordOutcome("tap", "{}", actionResult("sig-1", false))
        assertTrue(stop is LoopOperationGuards.GuardOutcome.Stop)
    }

    @Test
    fun stateCycleABABDetectsOscillation() {
        val guards = LoopOperationGuards()
        fun state(sig: String): String = JSONObject()
            .put("ok", true)
            .put("after", JSONObject().put("tree_signature", sig).put("screen_changed", true))
            .toString()

        assertTrue(guards.recordOutcome("tap", "{}", state("A")) is LoopOperationGuards.GuardOutcome.Continue)
        assertTrue(guards.recordOutcome("press_key", """{"button":"back"}""", state("B")) is LoopOperationGuards.GuardOutcome.Continue)
        assertTrue(guards.recordOutcome("tap", "{}", state("A")) is LoopOperationGuards.GuardOutcome.Continue)
        val nudge = guards.recordOutcome("press_key", """{"button":"back"}""", state("B"))
        assertTrue(nudge is LoopOperationGuards.GuardOutcome.Nudge)
        assertEquals(LoopOperationGuards.RULE_STATE_CYCLE, (nudge as LoopOperationGuards.GuardOutcome.Nudge).rule)

        val stop = guards.recordOutcome("tap", "{}", state("A"))
        assertTrue(stop is LoopOperationGuards.GuardOutcome.Stop)
        assertEquals(LoopOperationGuards.RULE_STATE_CYCLE, (stop as LoopOperationGuards.GuardOutcome.Stop).rule)
    }

    @Test
    fun identicalReadLoopNudgesAndStopsWhilePolicyRejectionsDoNotCountAsFailures() {
        val guards = LoopOperationGuards()
        val denied = JSONObject().put("ok", false).put("code", "USER_DENIED_ACTION").toString()
        repeat(10) {
            assertTrue(guards.recordOutcome("tap_element", "{}", denied) is LoopOperationGuards.GuardOutcome.Continue)
        }

        val obs = JSONObject().put("ok", true).put("nodes", listOf("Home")).toString()
        assertTrue(guards.recordOutcome("observe_screen", """{"include_screenshot":false}""", obs) is LoopOperationGuards.GuardOutcome.Continue)
        assertTrue(guards.recordOutcome("observe_screen", """{"include_screenshot":false}""", obs) is LoopOperationGuards.GuardOutcome.Continue)
        assertTrue(guards.recordOutcome("observe_screen", """{"include_screenshot":false}""", obs) is LoopOperationGuards.GuardOutcome.Nudge)
        assertTrue(guards.recordOutcome("observe_screen", """{"include_screenshot":false}""", obs) is LoopOperationGuards.GuardOutcome.Continue)
        assertTrue(guards.recordOutcome("observe_screen", """{"include_screenshot":false}""", obs) is LoopOperationGuards.GuardOutcome.Stop)
    }

    @Test
    fun batchFailuresCountOncePerRoundAndContextPollingDoesNotTrip() {
        val guards = LoopOperationGuards()
        val failJson = JSONObject().put("ok", false).put("code", "BAD").toString()
        val singleBatchThreeFailures = List(3) {
            LoopOperationGuards.BatchItem("get_current_context", "{}", failJson)
        }
        assertTrue(guards.recordBatch(singleBatchThreeFailures) is LoopOperationGuards.GuardOutcome.Continue)

        val okContext = JSONObject().put("ok", true).toString()
        repeat(260) {
            assertTrue(guards.recordOutcome("get_current_context", "{}", okContext) is LoopOperationGuards.GuardOutcome.Continue)
        }
    }
}
