package io.github.icexxl.etax.enhance.usage

import io.github.mangi.eta.agent.model.AgentAssistantBlock
import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.AssistantStopReason
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.AgentTokenUsage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class UsageLedgerStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun ledgerAggregatesMultiSourceUsageAndPersists() {
        val file = File(tempFolder.root, "etax_usage_ledger_v1.json")
        val engine = UsageLedgerEngine(fileProvider = { file }, todayProvider = { "2026-12-09" })

        engine.recordUsage("OpenAI", "gpt-5", "chat", inputTokens = 1000, outputTokens = 200, cachedTokens = 400)
        engine.recordUsage("OpenAI", "gpt-5-mini", "compaction", inputTokens = 300, outputTokens = 80)
        engine.recordUsage("OpenClaw", "claude-sonnet", "openclaw", inputTokens = 500, outputTokens = 120)
        engine.recordStepTiming("observe_screen", 45L)
        engine.recordStepTiming("observe_screen", 95L)

        val reloaded = UsageLedgerEngine(fileProvider = { file }, todayProvider = { "2026-12-09" })
        val snap = reloaded.current()
        assertEquals(1, snap.daily.size)
        assertEquals(1800L, snap.daily.single().inputTokens)
        assertEquals(400L, snap.daily.single().outputTokens)
        assertEquals(400L, snap.daily.single().cachedTokens)
        assertEquals(3, snap.models.size)
        assertEquals(70L, snap.stepTimings.single().avgMs)
        assertEquals(95L, snap.stepTimings.single().maxMs)

        reloaded.clear()
        assertTrue(reloaded.current().daily.isEmpty())
        assertTrue(reloaded.current().models.isEmpty())
    }

    @Test
    fun meteredProviderClientRecordsUsageByRequestPurpose() {
        var capturedSource = ""
        var capturedIn = 0
        var capturedOut = 0
        val delegate = object : AgentProviderClient {
            override val id: String = "fake-delegate"
            override val capabilities = ProviderCapabilities(
                endpoint = EndpointKind.CHAT_COMPLETIONS,
                toolResultImages = false,
            )

            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                onEvent(
                    ProviderEvent.Usage(
                        usage = AgentTokenUsage(inputTokens = 123, outputTokens = 45, cachedTokens = 10),
                        contextInputTokens = 150,
                    ),
                )
                return ProviderResponse(
                    assistantMessage = AgentMessage.Assistant(
                        blocks = listOf(AgentAssistantBlock.Text("Title")),
                        stopReason = AssistantStopReason.END_TURN,
                    ),
                )
            }
        }
        val metered = MeteredProviderClient(
            delegate = delegate,
            recordSink = { _, _, source, i, o, _, _ ->
                capturedSource = source
                capturedIn = i
                capturedOut = o
            },
        )
        val cfg = AgentModelClient.ModelConfig(
            providerId = "p1",
            providerName = "TestProvider",
            baseUrl = "https://example.invalid",
            apiKey = "k",
            model = "mini",
            systemPrompt = "",
        )
        metered.complete(
            ProviderRequest(
                config = cfg,
                messages = emptyList(),
                tools = emptyList(),
                purpose = ProviderRequestPurpose.TITLE_GENERATION,
            ),
            AgentRunController(),
            onEvent = {},
        )
        assertEquals("title", capturedSource)
        assertEquals(150, capturedIn)
        assertEquals(45, capturedOut)
    }
}
