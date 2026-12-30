package dev.gravitypilot.service

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import dev.gravitypilot.backend.AgentBackend
import dev.gravitypilot.backend.AgentBackendEvents
import dev.gravitypilot.backend.AgentSessionConfig
import dev.gravitypilot.backend.AgyModelOption
import dev.gravitypilot.backend.AgyUsageQuota
import dev.gravitypilot.backend.StreamJsonAgyBackend
import dev.gravitypilot.checkpoint.ChangedFileEntry
import dev.gravitypilot.checkpoint.CheckpointService
import dev.gravitypilot.checkpoint.TaskCheckpoint
import dev.gravitypilot.protocol.AgyStreamEvent
import dev.gravitypilot.settings.GravityPilotSettings
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

data class CliHealth(
    val installed: Boolean,
    val path: String?,
    val version: String?,
    val authenticated: Boolean,
    val message: String
)

interface AgySessionListener {
    fun onTurnStarted(prompt: String) {}
    fun onStepUpdate(event: AgyStreamEvent.StepUpdate) {}
    fun onTextDelta(delta: String) {}
    fun onTurnCompleted(finalText: String, event: AgyStreamEvent.Result?, changedFiles: List<ChangedFileEntry>) {}
    fun onError(message: String) {}
    fun onConversationReset() {}
}

@Service(Service.Level.PROJECT)
class AgyStreamSessionService(
    private val project: Project,
    initialBackend: AgentBackend = StreamJsonAgyBackend(project)
) : Disposable {

    constructor(project: Project) : this(project, StreamJsonAgyBackend(project))

    private val listeners = CopyOnWriteArrayList<AgySessionListener>()
    private val isBusy = AtomicBoolean(false)

    @Volatile
    private var backend: AgentBackend = initialBackend

    @Volatile
    private var conversationId: String? = null

    @Volatile
    private var currentCheckpoint: TaskCheckpoint? = null

    fun setBackendForTesting(customBackend: AgentBackend) {
        backend.dispose()
        backend = customBackend
    }

    fun addListener(listener: AgySessionListener) {
        listeners.add(listener)
    }

    fun removeListener(listener: AgySessionListener) {
        listeners.remove(listener)
    }

    fun isRunningTurn(): Boolean = isBusy.get()

    fun getConversationId(): String? = conversationId

    fun checkCliHealth(): CliHealth = backend.checkHealth()

    fun listModels(): List<AgyModelOption> = backend.listModels()

    fun getUsage(): List<AgyUsageQuota> = backend.getUsage()

    fun sendPrompt(
        displayPrompt: String,
        fullPromptWithContext: String,
        mode: String = GravityPilotSettings.getInstance().defaultMode,
        effort: String = GravityPilotSettings.getInstance().defaultEffort,
        model: String = GravityPilotSettings.getInstance().defaultModel,
        skipPermissions: Boolean = false
    ) {
        if (!isBusy.compareAndSet(false, true)) {
            listeners.forEach { it.onError("Another request is still running. Click Stop first.") }
            return
        }

        listeners.forEach { it.onTurnStarted(displayPrompt) }

        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                // Capture pre-turn LocalHistory checkpoint
                currentCheckpoint = CheckpointService.getInstance(project).captureCheckpoint(displayPrompt)

                val config = AgentSessionConfig(
                    mode = mode,
                    effort = effort,
                    model = model,
                    conversationId = conversationId,
                    skipPermissions = skipPermissions
                )

                backend.sendPrompt(fullPromptWithContext, config, backendEvents)
            } catch (e: Exception) {
                isBusy.set(false)
                listeners.forEach { it.onError(e.message ?: "Failed to send prompt to agy") }
            }
        }
    }

    fun cancelCurrentTurn() {
        val wasBusy = isBusy.getAndSet(false)
        backend.cancelActiveTurn()
        if (wasBusy) {
            listeners.forEach {
                it.onError("Turn cancelled. Conversation context is preserved for your next message.")
            }
        }
    }

    fun resetConversation() {
        isBusy.set(false)
        conversationId = null
        backend.resetSession()
        listeners.forEach { it.onConversationReset() }
    }

    /**
     * Switches the active backend session to a previously saved `agy` conversation ID
     * without clearing saved history.
     */
    fun switchConversation(targetConversationId: String?) {
        isBusy.set(false)
        conversationId = targetConversationId?.takeIf { it.isNotBlank() }
        backend.resetSession()
    }

    /**
     * Single-shot prompt invocation via the active [AgentBackend] (stdin stream-json by default,
     * avoiding Windows command-line length limits).
     */
    fun runOneShotJson(prompt: String, timeoutSec: Long = 45): Result<String> =
        backend.runOneShotPrompt(prompt, timeoutSec)

    private val backendEvents = object : AgentBackendEvents {
        override fun onInit(conversationId: String) {
            if (conversationId.isNotBlank()) {
                this@AgyStreamSessionService.conversationId = conversationId
            }
        }

        override fun onStepUpdate(event: AgyStreamEvent.StepUpdate) {
            listeners.forEach { it.onStepUpdate(event) }
        }

        override fun onTextDelta(delta: String) {
            listeners.forEach { it.onTextDelta(delta) }
        }

        override fun onResult(event: AgyStreamEvent.Result, accumulatedText: String) {
            val finalText = event.response.ifBlank { accumulatedText }.trim()
            val cp = currentCheckpoint
            val changed = if (cp != null) {
                runCatching { CheckpointService.getInstance(project).diffAgainstCheckpoint(cp) }
                    .getOrDefault(emptyList())
            } else emptyList()

            isBusy.set(false)
            if (!event.error.isNullOrBlank() && finalText.isBlank()) {
                listeners.forEach { it.onError(event.error) }
            } else {
                listeners.forEach { it.onTurnCompleted(finalText, event, changed) }
            }
        }

        override fun onError(message: String) {
            isBusy.set(false)
            listeners.forEach { it.onError(message) }
        }
    }

    override fun dispose() {
        backend.dispose()
        listeners.clear()
    }

    companion object {
        fun getInstance(project: Project): AgyStreamSessionService =
            project.getService(AgyStreamSessionService::class.java)
    }
}
