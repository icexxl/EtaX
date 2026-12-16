/*
 * Copyright 2026 wangzan101
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.icexxl.etax.enhance.usage

import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.AgentTokenUsage

/**
 * Transparent decorator around [AgentProviderClient] that records token usage from
 * chat, title generation, context compaction, speech refinement, reply rewrite, and subagents
 * into [UsageLedgerStore].
 */
internal class MeteredProviderClient(
    private val delegate: AgentProviderClient,
    private val recordSink: (
        providerName: String,
        modelId: String,
        source: String,
        inputTokens: Int,
        outputTokens: Int,
        cachedTokens: Int,
        reasoningTokens: Int,
    ) -> Unit = { p, m, s, i, o, c, r ->
        UsageLedgerStore.recordUsage(p, m, s, i, o, c, r)
    },
    private val sourceOverride: String? = null,
) : AgentProviderClient {
    override val id: String
        get() = delegate.id

    override val capabilities: ProviderCapabilities
        get() = delegate.capabilities

    override fun complete(
        request: ProviderRequest,
        runController: AgentRunController,
        onEvent: (ProviderEvent) -> Unit,
    ): ProviderResponse {
        var latestUsage: AgentTokenUsage? = null
        var latestInputTokens: Int? = null
        try {
            return delegate.complete(request, runController) { event ->
                if (event is ProviderEvent.Usage) {
                    latestUsage = event.usage
                    latestInputTokens = event.contextInputTokens ?: latestInputTokens
                }
                onEvent(event)
            }
        } finally {
            val usage = latestUsage
            val input = latestInputTokens ?: usage?.inputTokens ?: 0
            val output = usage?.outputTokens ?: 0
            val cached = usage?.cachedTokens ?: 0
            val reasoning = usage?.reasoningTokens ?: 0
            if (usage != null && (input > 0 || output > 0 || cached > 0 || reasoning > 0)) {
                recordSink(
                    request.config.providerName.ifBlank { request.config.providerId },
                    request.config.model,
                    resolveSource(request),
                    input,
                    output,
                    cached,
                    reasoning,
                )
            }
        }
    }

    private fun resolveSource(request: ProviderRequest): String {
        sourceOverride?.let { return it }
        return when (request.purpose) {
            ProviderRequestPurpose.CHAT -> {
                if (!request.config.subagentTools && request.sessionId.contains("-subagent-")) {
                    "subagent"
                } else {
                    "chat"
                }
            }
            ProviderRequestPurpose.TITLE_GENERATION -> "title"
            ProviderRequestPurpose.COMPACTION -> "compaction"
            ProviderRequestPurpose.TRANSCRIPT_REFINE -> "speech"
            ProviderRequestPurpose.REPLY_REWRITE -> "rewrite"
        }
    }
}
