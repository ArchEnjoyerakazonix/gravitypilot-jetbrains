package dev.gravitypilot.backend

import com.intellij.openapi.project.Project
import dev.gravitypilot.platform.CrossPlatformProcess
import dev.gravitypilot.protocol.AgyProtocolParser
import dev.gravitypilot.protocol.AgyStreamEvent
import dev.gravitypilot.service.CliHealth
import dev.gravitypilot.settings.GravityPilotSettings
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Default [AgentBackend] communicating with `agy` via persistent bidirectional
 * `--input-format stream-json --output-format stream-json` over UTF-8 stdio.
 *
 * One-shot prompts (e.g., Git commit message generation) also stream through stdin
 * so large diffs never hit Windows' 8,191-character command-line limit.
 */
class StreamJsonAgyBackend(
    private val project: Project
) : AgentBackend {

    private val processLock = Any()
    private val turnInFlight = AtomicBoolean(false)

    @Volatile
    private var activeProcess: Process? = null

    @Volatile
    private var stdinWriter: BufferedWriter? = null

    @Volatile
    private var activeConfig: AgentSessionConfig? = null

    @Volatile
    private var activeEvents: AgentBackendEvents? = null

    @Volatile
    private var currentTurnDeltas = StringBuffer()

    @Volatile
    private var currentTurnStderr = StringBuffer()

    override fun checkHealth(): CliHealth {
        val exe = GravityPilotSettings.getInstance().resolveAgyExecutable()
            ?: return CliHealth(
                installed = false,
                path = null,
                version = null,
                authenticated = false,
                message = "agy CLI not found"
            )

        return try {
            val verCmd = CrossPlatformProcess.buildCommand(exe, listOf("--version"))
            val verProc = CrossPlatformProcess.configureProcessBuilder(verCmd)
                .redirectErrorStream(true)
                .start()
            val verOut = verProc.inputStream.bufferedReader(StandardCharsets.UTF_8).readText().trim()
            val verOk = verProc.waitFor(8, TimeUnit.SECONDS) && verProc.exitValue() == 0
            if (!verOk) CrossPlatformProcess.killTree(verProc)

            val authCmd = CrossPlatformProcess.buildCommand(exe, listOf("login", "--status"))
            val authProc = CrossPlatformProcess.configureProcessBuilder(authCmd)
                .redirectErrorStream(true)
                .start()
            val authFinished = authProc.waitFor(8, TimeUnit.SECONDS)
            if (!authFinished) CrossPlatformProcess.killTree(authProc)
            val authed = authFinished && authProc.exitValue() == 0

            val msg = when {
                !verOk -> "Failed to execute agy"
                authed -> "agy $verOut Ready"
                else -> "agy $verOut (Sign In required)"
            }
            CliHealth(verOk, exe, verOut.ifBlank { null }, authed, msg)
        } catch (e: Exception) {
            CliHealth(false, exe, null, false, "Error: ${e.message}")
        }
    }

    override fun listModels(): List<AgyModelOption> {
        val exe = GravityPilotSettings.getInstance().resolveAgyExecutable() ?: return emptyList()
        return runCatching {
            val cmd = CrossPlatformProcess.buildCommand(exe, listOf("models"))
            val proc = CrossPlatformProcess.configureProcessBuilder(cmd)
                .redirectErrorStream(false)
                .start()
            val out = proc.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
            if (!proc.waitFor(12, TimeUnit.SECONDS)) {
                CrossPlatformProcess.killTree(proc)
                return emptyList()
            }
            out.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("Fetching ") }
                .mapNotNull { line ->
                    val parts = when {
                        line.contains('\t') -> line.split('\t', limit = 2)
                        Regex("\\s{2,}").containsMatchIn(line) -> line.split(Regex("\\s{2,}"), limit = 2)
                        else -> return@mapNotNull null
                    }
                    val id = parts[0].trim()
                    val name = parts.getOrNull(1)?.trim().orEmpty()
                    if (id.isEmpty() || name.isEmpty() || id.contains(' ')) return@mapNotNull null
                    val family = name.substringBefore(" (").trim().ifEmpty { name }
                    AgyModelOption(id = id, displayName = name, family = family)
                }
                .toList()
        }.getOrDefault(emptyList())
    }

    override fun getUsage(): List<AgyUsageQuota> {
        val exe = GravityPilotSettings.getInstance().resolveAgyExecutable() ?: return emptyList()
        return runCatching {
            val cmd = CrossPlatformProcess.buildCommand(exe, listOf("usage"))
            val proc = CrossPlatformProcess.configureProcessBuilder(cmd)
                .redirectErrorStream(false)
                .start()
            val out = proc.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
            if (!proc.waitFor(12, TimeUnit.SECONDS)) {
                CrossPlatformProcess.killTree(proc)
                return emptyList()
            }
            out.lineSequence()
                .map { it.trim() }
                .filter { it.contains('\t') }
                .mapNotNull { line ->
                    val parts = line.split('\t')
                    if (parts.size < 3) return@mapNotNull null
                    val group = parts[0].trim()
                    val window = parts[1].trim()
                    val pct = parts[2].trim().removeSuffix("%").toIntOrNull() ?: return@mapNotNull null
                    val reset = parts.getOrNull(3)?.trim().orEmpty()
                    AgyUsageQuota(group, window, pct, reset)
                }
                .toList()
        }.getOrDefault(emptyList())
    }

    override fun sendPrompt(
        prompt: String,
        config: AgentSessionConfig,
        events: AgentBackendEvents
    ) {
        val exe = GravityPilotSettings.getInstance().resolveAgyExecutable()
            ?: throw IllegalStateException(
                "Antigravity CLI ('agy') was not found. Install it or configure its path in Settings → Tools → GravityPilot for Antigravity."
            )

        activeEvents = events
        currentTurnDeltas = StringBuffer()
        currentTurnStderr = StringBuffer()
        turnInFlight.set(true)

        ensureProcess(exe, config)

        val writer = synchronized(processLock) { stdinWriter }
            ?: run {
                turnInFlight.set(false)
                throw IllegalStateException("Failed to open stdin to agy process.")
            }

        val encoded = AgyProtocolParser.encodeUserPrompt(prompt)
        try {
            synchronized(processLock) {
                writer.write(encoded)
                writer.write("\n")
                writer.flush()
            }
        } catch (e: Exception) {
            turnInFlight.set(false)
            throw e
        }
    }

    override fun runOneShotPrompt(prompt: String, timeoutSec: Long): Result<String> {
        val exe = GravityPilotSettings.getInstance().resolveAgyExecutable()
            ?: return Result.failure(IllegalStateException("Antigravity CLI ('agy') not found."))

        return try {
            val cmd = CrossPlatformProcess.buildCommand(
                exe,
                listOf("--input-format", "stream-json", "--output-format", "stream-json")
            )
            val workDir = project.basePath?.let(::File)?.takeIf { it.isDirectory }
            val pb = CrossPlatformProcess.configureProcessBuilder(cmd, workDir)
                .redirectErrorStream(false)
            val proc = pb.start()

            // Feed prompt over stdin to avoid Windows 8191-char command-line limits
            val encoded = AgyProtocolParser.encodeUserPrompt(prompt)
            BufferedWriter(OutputStreamWriter(proc.outputStream, StandardCharsets.UTF_8)).use { w ->
                w.write(encoded)
                w.write("\n")
                w.flush()
            }

            val stderr = StringBuilder()
            val errThread = Thread({
                runCatching {
                    proc.errorStream.bufferedReader(StandardCharsets.UTF_8).use { r ->
                        stderr.append(r.readText())
                    }
                }
            }, "GravityPilot-OneShot-Stderr").apply { isDaemon = true; start() }

            val deltas = StringBuilder()
            var finalResponse: String? = null
            var protocolError: String? = null

            val outThread = Thread({
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8)).useLines { lines ->
                        for (line in lines) {
                            if (line.isBlank()) continue
                            when (val ev = AgyProtocolParser.parseStreamLine(line)) {
                                is AgyStreamEvent.StepUpdate -> {
                                    if (ev.stepType == "agent_response" && !ev.textDelta.isNullOrEmpty()) {
                                        deltas.append(ev.textDelta)
                                    }
                                }
                                is AgyStreamEvent.Result -> {
                                    finalResponse = ev.response.ifBlank { deltas.toString() }.trim()
                                    if (!ev.error.isNullOrBlank()) protocolError = ev.error
                                }
                                else -> {}
                            }
                        }
                    }
                }
            }, "GravityPilot-OneShot-Stdout").apply { isDaemon = true; start() }

            val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                CrossPlatformProcess.killTree(proc)
                return Result.failure(IllegalStateException("agy timed out after ${timeoutSec}s"))
            }
            outThread.join(3000)
            errThread.join(3000)

            val answer = finalResponse ?: deltas.toString().trim()
            if (answer.isNotBlank()) {
                Result.success(answer)
            } else {
                val errDetail = protocolError
                    ?: stderr.toString().trim().ifEmpty { "agy returned empty output (exit code ${proc.exitValue()})" }
                Result.failure(IllegalStateException(errDetail))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override fun cancelActiveTurn() {
        turnInFlight.set(false)
        synchronized(processLock) {
            CrossPlatformProcess.killTree(activeProcess)
            activeProcess = null
            stdinWriter = null
            activeConfig = null
        }
    }

    override fun resetSession() {
        cancelActiveTurn()
        activeEvents = null
        currentTurnDeltas = StringBuffer()
        currentTurnStderr = StringBuffer()
    }

    override fun dispose() {
        resetSession()
    }

    private fun ensureProcess(exe: String, config: AgentSessionConfig) {
        synchronized(processLock) {
            val alive = activeProcess?.isAlive == true
            val configMatches = activeConfig?.let {
                it.mode == config.mode &&
                    it.effort == config.effort &&
                    it.model == config.model &&
                    it.conversationId == config.conversationId &&
                    it.skipPermissions == config.skipPermissions
            } == true

            if (alive && configMatches && stdinWriter != null) {
                return
            }

            CrossPlatformProcess.killTree(activeProcess)
            activeProcess = null
            stdinWriter = null

            val args = ArrayList<String>().apply {
                add("--input-format")
                add("stream-json")
                add("--output-format")
                add("stream-json")
                if (config.mode.isNotBlank()) {
                    add("--mode")
                    add(config.mode)
                }
                if (config.effort.isNotBlank()) {
                    add("--effort")
                    add(config.effort)
                }
                if (config.model.isNotBlank()) {
                    add("--model")
                    add(config.model)
                }
                if (config.skipPermissions) {
                    add("--dangerously-skip-permissions")
                }
                if (!config.conversationId.isNullOrBlank()) {
                    add("--conversation")
                    add(config.conversationId)
                }
            }

            val cmd = CrossPlatformProcess.buildCommand(exe, args)
            val workDir = project.basePath?.let(::File)?.takeIf { it.isDirectory }
            val pb = CrossPlatformProcess.configureProcessBuilder(cmd, workDir)
                .redirectErrorStream(false)

            val proc = pb.start()
            activeProcess = proc
            stdinWriter = BufferedWriter(OutputStreamWriter(proc.outputStream, StandardCharsets.UTF_8))
            activeConfig = config

            startReaderThreads(proc)
        }
    }

    private fun startReaderThreads(proc: Process) {
        val stderrBuffer = StringBuilder()

        Thread({
            try {
                BufferedReader(InputStreamReader(proc.errorStream, StandardCharsets.UTF_8)).useLines { lines ->
                    for (line in lines) {
                        if (stderrBuffer.length < 4000) {
                            stderrBuffer.appendLine(line)
                        }
                        if (currentTurnStderr.length < 2000) {
                            currentTurnStderr.appendLine(line)
                        }
                    }
                }
            } catch (_: Exception) {
                // Stream closed
            }
        }, "GravityPilot-Stderr").apply { isDaemon = true; start() }

        Thread({
            try {
                BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8)).useLines { lines ->
                    for (line in lines) {
                        if (line.isBlank()) continue
                        handleEvent(AgyProtocolParser.parseStreamLine(line))
                    }
                }
            } catch (_: Exception) {
                // Stream closed on cancel/dispose
            } finally {
                val exitCode = runCatching { proc.exitValue() }.getOrNull()
                if (turnInFlight.getAndSet(false) && activeProcess === proc) {
                    val errText = stderrBuffer.toString().trim()
                    val msg = if (errText.isNotBlank()) {
                        "agy exited (code $exitCode): $errText"
                    } else {
                        "agy process ended unexpectedly (exit code $exitCode)."
                    }
                    activeEvents?.onError(msg)
                }
            }
        }, "GravityPilot-Stdout").apply { isDaemon = true; start() }
    }

    private fun handleEvent(event: AgyStreamEvent) {
        val events = activeEvents ?: return
        when (event) {
            is AgyStreamEvent.Init -> {
                if (event.conversationId.isNotBlank()) {
                    events.onInit(event.conversationId)
                }
            }
            is AgyStreamEvent.StepUpdate -> {
                if (event.conversationId.isNotBlank()) {
                    events.onInit(event.conversationId)
                }
                if (event.stepType == "agent_response" && !event.textDelta.isNullOrEmpty()) {
                    currentTurnDeltas.append(event.textDelta)
                    events.onTextDelta(event.textDelta)
                } else {
                    events.onStepUpdate(event)
                }
            }
            is AgyStreamEvent.Result -> {
                turnInFlight.set(false)
                if (event.conversationId.isNotBlank()) {
                    events.onInit(event.conversationId)
                }
                val stderrNote = currentTurnStderr.toString().trim()
                currentTurnStderr = StringBuffer()
                val isEmptyResponse = event.response.isBlank() && currentTurnDeltas.isBlank()
                val isSoftDeny = stderrNote.isNotBlank() &&
                    Regex("(?i)(denied|permission|unauthorized|not signed in|login required|soft[- ]?deny)").containsMatchIn(stderrNote)
                val enrichedEvent = when {
                    !event.error.isNullOrBlank() -> event
                    isEmptyResponse && stderrNote.isNotBlank() -> event.copy(error = stderrNote)
                    isSoftDeny -> event.copy(error = stderrNote)
                    else -> event
                }
                events.onResult(enrichedEvent, currentTurnDeltas.toString())
            }
            is AgyStreamEvent.Unknown -> {
                // Ignore unrecognized future events cleanly
            }
        }
    }
}
