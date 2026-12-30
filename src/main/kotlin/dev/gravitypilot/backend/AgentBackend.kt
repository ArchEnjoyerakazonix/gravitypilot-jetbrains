package dev.gravitypilot.backend

import dev.gravitypilot.protocol.AgyStreamEvent
import dev.gravitypilot.service.CliHealth

data class AgyModelOption(
    val id: String,
    val displayName: String,
    val family: String
)

data class AgyUsageQuota(
    val group: String,
    val window: String,
    val percentRemaining: Int,
    val resetIso: String
)

data class AgentSessionConfig(
    val mode: String = "",
    val effort: String = "",
    val model: String = "",
    val conversationId: String? = null,
    val skipPermissions: Boolean = false
)

interface AgentBackendEvents {
    fun onInit(conversationId: String) {}
    fun onStepUpdate(event: AgyStreamEvent.StepUpdate) {}
    fun onTextDelta(delta: String) {}
    fun onResult(event: AgyStreamEvent.Result, accumulatedText: String) {}
    fun onError(message: String) {}
}

/**
 * Pluggable transport layer for talking to the Antigravity CLI (or any compatible backend).
 * Decouples IDE orchestration, Local History checkpoints, and UI from the CLI wire protocol.
 */
interface AgentBackend {
    fun checkHealth(): CliHealth

    fun listModels(): List<AgyModelOption> = emptyList()

    fun getUsage(): List<AgyUsageQuota> = emptyList()

    fun sendPrompt(
        prompt: String,
        config: AgentSessionConfig,
        events: AgentBackendEvents
    )

    fun runOneShotPrompt(
        prompt: String,
        timeoutSec: Long = 45
    ): Result<String>

    fun cancelActiveTurn()

    fun resetSession()

    fun dispose()
}
