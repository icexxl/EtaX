package io.github.icexxl.etax.enhance.tools

import io.github.mangi.eta.agent.model.catalog.AgentToolCatalog
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolGroupsControllerTest {
    private val fullCatalog = AgentToolCatalog.build(
        terminalTools = true,
        browserTools = true,
        deviceDirectTools = true,
        deviceSensitiveReadTools = true,
        deviceSensitiveActionTools = true,
        skillGitHubDiscovery = true,
        skillGitHubInstall = true,
        memoryTools = true,
        memoryWritable = true,
    )

    private fun namesOf(array: org.json.JSONArray): Set<String> =
        (0 until array.length()).mapTo(linkedSetOf()) {
            array.getJSONObject(it).getJSONObject("function").getString("name")
        }

    @Test
    fun startsWithCoreGroupAndExpandsOnDemandInStableOrder() {
        val controller = ToolGroupsController(enabled = true)
        val initial = namesOf(controller.filterTools(fullCatalog))

        assertTrue("enable_tool_group" in initial)
        assertTrue("get_current_context" in initial)
        assertFalse("tap" in initial)
        assertFalse("browser_use" in initial)
        assertFalse("terminal" in initial)

        val guiResult = JSONObject(controller.enableGroup(JSONObject().put("group", "gui")).content)
        assertTrue(guiResult.getBoolean("ok"))
        val afterGui = namesOf(controller.filterTools(fullCatalog))
        assertTrue("tap" in afterGui)
        assertTrue("observe_screen" in afterGui)
        assertFalse("browser_use" in afterGui)
        assertFalse("terminal" in afterGui)
    }

    @Test
    fun preExpandsFromHistoryToolCallsAndSupportsDirectCallActivation() {
        val controller = ToolGroupsController(enabled = true)
        val history = listOf(
            AgentModelClient.ConversationMessage(
                role = "assistant",
                toolCallsJson = """[{"id":"1","type":"function","function":{"name":"fetch_url","arguments":"{}"}}]""",
            ),
        )
        controller.preExpandFromRunContext(history = history, imagesCount = 0, assistantScreenContext = "")
        val names = namesOf(controller.filterTools(fullCatalog))
        assertTrue("browser_use" in names)
        assertTrue("fetch_url" in names)
        assertFalse("terminal" in names)

        assertTrue(controller.onDirectToolCall("read_file"))
        val afterDirect = namesOf(controller.filterTools(fullCatalog))
        assertTrue("read_file" in afterDirect)
        assertTrue("terminal" in afterDirect)
    }

    @Test
    fun disabledModeExposesFullCatalogImmediately() {
        val controller = ToolGroupsController(enabled = false)
        assertEqualsSet(namesOf(fullCatalog), namesOf(controller.filterTools(fullCatalog)))
    }

    private fun assertEqualsSet(expected: Set<String>, actual: Set<String>) {
        assertTrue("Missing: ${expected - actual}; extra: ${actual - expected}", expected == actual)
    }
}
