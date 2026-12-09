/*
 * Copyright 2026 wangzan101
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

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

/**
 * Wraps [AgentProviderClient] with ordered failover across backup [AgentModelClient.ModelConfig]
 * candidates when a provider request fails before emitting output deltas (e.g. HTTP 429/5xx,
 * connection timeout, auth/quota error).
 */
internal class FailoverModelExecutor(
    private val candidates: List<AgentModelClient.ModelConfig>,
    private val clientFor: (AgentModelClient.ModelConfig) -> AgentProviderClient,
    private val emitEvent: (AgentEvent) -> Unit = {},
    private val currentRoundProvider: () -> Int = { 1 },
) : AgentProviderClient {
    private val primaryClient: AgentProviderClient? by lazy {
        candidates.firstOrNull()?.let(clientFor)
    }

    override val id: String
        get() = primaryClient?.id ?: "failover"

    override val capabilities: ProviderCapabilities
        get() = primaryClient?.capabilities ?: ProviderCapabilities(
            endpoint = EndpointKind.CHAT_COMPLETIONS,
            streamingText = true,
            streamingToolCalls = true,
            imageInput = true,
            toolResultImages = true,
            strictTools = false,
            parallelToolCalls = true,
        )

    override fun complete(
        request: ProviderRequest,
        runController: AgentRunController,
        onEvent: (ProviderEvent) -> Unit,
    ): ProviderResponse {
        val ordered = if (candidates.isEmpty()) {
            listOf(request.config)
        } else {
            val firstMatch = candidates.indexOfFirst {
                it.providerId == request.config.providerId && it.model == request.config.model
            }
            if (firstMatch == 0) {
                candidates
            } else {
                listOf(request.config) + candidates.filterNot {
                    it.providerId == request.config.providerId && it.model == request.config.model
                }
            }
        }

        var lastFailure: Throwable? = null
        for ((index, candidateConfig) in ordered.withIndex()) {
            runController.throwIfCancelled()
            var emittedOutput = false
            val attemptRequest = if (index == 0) request else request.copy(config = candidateConfig)
            try {
                return clientFor(candidateConfig).complete(attemptRequest, runController) { event ->
                    if (event is ProviderEvent.BlockStart || event is ProviderEvent.BlockDelta) {
                        emittedOutput = true
                    }
                    onEvent(event)
                }
            } catch (failure: Throwable) {
                if (runController.isCancelled) throw failure
                lastFailure = failure
                val hasNext = index < ordered.lastIndex
                if (!hasNext || !isFailoverEligible(failure, emittedOutput)) {
                    throw failure
                }
                val nextConfig = ordered[index + 1]
                emitEvent(
                    AgentEvent.ModelFailoverSwitched(
                        round = currentRoundProvider(),
                        fromModel = displayLabel(candidateConfig),
                        toModel = displayLabel(nextConfig),
                        reason = failure.message ?: failure.javaClass.simpleName,
                    ),
                )
            }
        }
        throw lastFailure ?: IllegalStateException("No failover candidate succeeded")
    }

    private fun displayLabel(config: AgentModelClient.ModelConfig): String {
        val model = config.modelDisplayName.ifBlank { config.model }
        return if (config.providerName.isNotBlank()) "${config.providerName}/$model" else model
    }

    companion object {
        fun isFailoverEligible(
            failure: Throwable,
            emittedOutput: Boolean,
        ): Boolean {
            if (emittedOutput) return false
            if (failure !is AgentModelFailure) return true
            if (failure.retryable) return true
            return failure.code in FAILOVER_CODES ||
                failure.code.startsWith("HTTP_429") ||
                failure.code.startsWith("HTTP_5") ||
                failure.code == "HTTP_401" ||
                failure.code == "HTTP_402" ||
                failure.code == "HTTP_403"
        }

        private val FAILOVER_CODES = setOf(
            "PROVIDER_AUTH_FAILED",
            "MODEL_TIMEOUT",
            "MODEL_CONNECTION_FAILED",
            "MODEL_EMPTY_RESPONSE",
            "MODEL_CONTENT_FILTER",
        )
    }
}
