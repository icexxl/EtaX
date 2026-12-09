package io.github.icexxl.etax.enhance.batch

import io.github.mangi.eta.agent.device.RootShellDeviceController
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchStepRunnerTest {
    @Test
    fun executesStepsAndStopsOnSteering() {
        var stepCount = 0
        var steeringQueued = false
        val executed = mutableListOf<String>()

        val runner = BatchStepRunner(
            executeAction = { tool, _ ->
                executed += tool
                stepCount++
                if (stepCount == 1) steeringQueued = true
                JSONObject().put("ok", true).toString()
            },
            currentDisplayId = { 0 },
            readLightState = { LightScreenState("com.demo", 1, listOf("A"), signature = "sig$stepCount") },
            currentUiSeq = { stepCount.toLong() },
            awaitUiChange = { _, _, _ -> false },
            snapshotBefore = {
                RootShellDeviceController.ElementObservation(
                    id = "o1",
                    source = RootShellDeviceController.ElementSource.ACCESSIBILITY,
                    packageName = "com.demo",
                    windowId = 1,
                    nodes = emptyList(),
                    maxNodes = 60,
                    truncated = false,
                )
            },
            observeAfter = { JSONObject().put("package", "com.demo").put("screen_changed", true) },
            checkCancellation = {},
            hasPendingSteering = { steeringQueued },
            sleep = {},
        )

        val args = JSONObject().put(
            "steps",
            JSONArray()
                .put(JSONObject().put("tool", "tap").put("args", JSONObject().put("x", 10).put("y", 20).put("coordinate_space", "screen")))
                .put(JSONObject().put("tool", "tap").put("args", JSONObject().put("x", 30).put("y", 40).put("coordinate_space", "screen"))),
        )
        val out = JSONObject(runner.run(args).content)
        assertFalse(out.getBoolean("ok"))
        assertEquals(1, out.getInt("steps_completed"))
        assertEquals(2, out.getInt("total_steps"))
        assertEquals(UntilOutcome.STOP_NEW_MESSAGE, out.getString("stopped_reason"))
        assertEquals(listOf("tap"), executed)
        assertEquals(2, out.getJSONArray("results").length())
    }

    @Test
    fun stopsEarlyOnNoProgressStallAndRespectsUntilCondition() {
        var now = 0L
        var seq = 0L
        var texts = listOf("Loading")
        val runner = BatchStepRunner(
            executeAction = { tool, _ ->
                seq++
                if (tool == "tap") texts = listOf("Ready")
                JSONObject().put("ok", true).toString()
            },
            currentDisplayId = { 0 },
            readLightState = { LightScreenState("com.demo", 1, texts, signature = "same_sig") },
            currentUiSeq = { seq },
            awaitUiChange = { _, ms, _ ->
                now += ms
                true
            },
            snapshotBefore = { null },
            observeAfter = { JSONObject().put("package", "com.demo") },
            checkCancellation = {},
            hasPendingSteering = { false },
            clock = { now },
            sleep = { now += it },
        )

        val stepUntilOk = JSONObject().put(
            "steps",
            JSONArray().put(
                JSONObject()
                    .put("tool", "tap")
                    .put("args", JSONObject())
                    .put("until", JSONObject().put("text_appears", "Ready").put("timeout_ms", 1000)),
            ),
        )
        val res1 = JSONObject(runner.run(stepUntilOk).content)
        assertTrue(res1.getBoolean("ok"))
        assertEquals(1, res1.getInt("steps_completed"))

        // 连续 4 步签名不变 -> 第 3 步之后提前在 NO_PROGRESS_STALL 停批
        val stallArgs = JSONObject().put(
            "steps",
            JSONArray()
                .put(JSONObject().put("tool", "tap").put("args", JSONObject()))
                .put(JSONObject().put("tool", "tap").put("args", JSONObject()))
                .put(JSONObject().put("tool", "tap").put("args", JSONObject()))
                .put(JSONObject().put("tool", "tap").put("args", JSONObject())),
        )
        val res2 = JSONObject(runner.run(stallArgs).content)
        assertFalse(res2.getBoolean("ok"))
        assertEquals(3, res2.getInt("steps_completed"))
        assertEquals("NO_PROGRESS_STALL", res2.getString("stopped_reason"))
    }
}
