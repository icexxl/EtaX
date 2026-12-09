package io.github.icexxl.etax.enhance.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.model.ProviderTypes
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ModelGroupFailoverTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun testConfig(providerId: String, modelId: String): AgentModelClient.ModelConfig =
        AgentModelClient.ModelConfig(
            providerId = providerId,
            providerName = providerId,
            providerType = ProviderTypes.OPENAI_COMPATIBLE,
            baseUrl = "https://example.invalid/v1",
            apiKey = "test-key",
            model = modelId,
            modelDisplayName = modelId,
            systemPrompt = "",
        )

    @Test
    fun storePersistsPrunesAndResolvesFailoverChain() {
        val file = File(tempFolder.root, "etax_model_groups.json")
        val store = ModelGroupStore { file }
        val group = ModelGroup(
            id = "g1",
            name = "Backup Chain",
            members = listOf(
                ModelGroupMember("p1", "m1-row"),
                ModelGroupMember("p2", "m2-row"),
            ),
            enabled = true,
        )
        store.upsertGroup(group)
        store.setActiveGroupId("g1")
        store.setLightweightRouting(
            LightweightRoutingConfig(
                enabled = true,
                titleModelId = "m2-row",
                compactionModelId = "m1-row",
                subagentModelId = "m2-row",
            ),
        )

        val reloaded = ModelGroupStore { file }
        assertEquals("g1", reloaded.current().activeGroupId)
        assertEquals(2, reloaded.current().groups.first().members.size)

        val providers: List<ProviderSetting> = listOf(
            OpenAiCompatibleProviderSetting(
                id = "p1",
                name = "Primary",
                baseUrl = "https://p1.invalid/v1",
                apiKey = "k1",
                isEnabled = true,
                models = listOf(Model(id = "m1-row", modelId = "gpt-5", displayName = "GPT-5", isEnabled = true)),
            ),
            OpenAiCompatibleProviderSetting(
                id = "p2",
                name = "Fallback",
                baseUrl = "https://p2.invalid/v1",
                apiKey = "k2",
                isEnabled = true,
                models = listOf(Model(id = "m2-row", modelId = "gpt-5-mini", displayName = "Mini", isEnabled = true)),
            ),
        )
        val candidates = reloaded.resolveFailoverCandidates(testConfig("p1", "gpt-5"), providers) { p, m ->
            testConfig(p.id, m.modelId)
        }
        assertEquals(listOf("gpt-5", "gpt-5-mini"), candidates.map { it.model })

        reloaded.pruneDeletedModels("p2", setOf("m2-row"))
        assertEquals(1, reloaded.current().groups.first().members.size)
        assertNull(reloaded.current().lightweightRouting.titleModelId)
    }

    @Test
    fun executorSwitchesToBackupOnFailureBeforeOutputAndEmitsEvent() {
        val primary = testConfig("p1", "primary-model")
        val backup = testConfig("p2", "backup-model")
        val events = mutableListOf<AgentEvent>()
        val tried = mutableListOf<String>()

        val executor = FailoverModelExecutor(
            candidates = listOf(primary, backup),
            clientFor = { cfg ->
                object : AgentProviderClient {
                    override val id: String = "fake-${cfg.model}"
                    override val capabilities = ProviderCapabilities(
                        endpoint = EndpointKind.CHAT_COMPLETIONS,
                        streamingText = true,
                        streamingToolCalls = true,
                        imageInput = false,
                        toolResultImages = false,
                        strictTools = false,
                        parallelToolCalls = true,
                    )

                    override fun complete(
                        request: ProviderRequest,
                        runController: AgentRunController,
                        onEvent: (ProviderEvent) -> Unit,
                    ): ProviderResponse {
                        tried += cfg.model
                        if (cfg.model == "primary-model") {
                            throw AgentModelFailure("HTTP_429", true, "Rate limited")
                        }
                        return ProviderResponse(
                            assistantMessage = JSONObject()
                                .put("role", "assistant")
                                .put("content", "Recovered")
                                .put("finish_reason", "stop"),
                        )
                    }
                }
            },
            emitEvent = { events += it },
            currentRoundProvider = { 2 },
        )

        val response = executor.complete(
            request = ProviderRequest(config = primary, messages = JSONArray(), tools = JSONArray()),
            runController = AgentRunController(),
            onEvent = {},
        )
        assertEquals("Recovered", response.assistantMessage.getString("content"))
        assertEquals(listOf("primary-model", "backup-model"), tried)
        assertEquals(1, events.size)
        val switched = events.single() as AgentEvent.ModelFailoverSwitched
        assertEquals(2, switched.round)
        assertTrue(switched.fromModel.contains("primary-model"))
        assertTrue(switched.toModel.contains("backup-model"))
    }
}
