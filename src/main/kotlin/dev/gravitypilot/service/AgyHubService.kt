package dev.gravitypilot.service

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import dev.gravitypilot.platform.CrossPlatformProcess
import dev.gravitypilot.protocol.HubUrlParser
import dev.gravitypilot.settings.GravityPilotSettings
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

@Service(Service.Level.PROJECT)
class AgyHubService(private val project: Project) : Disposable {

    @Volatile
    private var hubProcess: Process? = null

    @Volatile
    var currentUrl: String? = null
        private set

    @Volatile
    var currentPort: Int = 0
        private set

    fun isRunning(): Boolean = hubProcess?.isAlive == true

    fun startOrRestart(
        onStatus: (String) -> Unit,
        onReady: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        stop()

        val exe = GravityPilotSettings.getInstance().resolveAgyExecutable()
        if (exe == null) {
            onError("Antigravity CLI ('agy') not found. Configure path in Settings → Tools → GravityPilot for Antigravity.")
            return
        }

        val port = findFreePort()
        currentPort = port
        onStatus("Starting agy --hub on port $port…")

        Thread({
            try {
                val cmd = CrossPlatformProcess.buildCommand(exe, listOf("--hub", "--hub-port", port.toString()))
                val workDir = project.basePath?.let(::File)?.takeIf { it.isDirectory }
                val proc = startWithPtyFallback(cmd, workDir)
                hubProcess = proc

                val foundUrl = AtomicBoolean(false)
                val recentOutput = StringBuilder()

                BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8)).useLines { lines ->
                    for (line in lines) {
                        if (recentOutput.length < 3000) recentOutput.appendLine(line)
                        val url = HubUrlParser.extractBootstrapUrl(line)
                        if (url != null && foundUrl.compareAndSet(false, true)) {
                            currentUrl = url
                            onReady(url)
                        }
                    }
                }

                if (!foundUrl.get()) {
                    val code = runCatching { proc.exitValue() }.getOrNull()
                    onError("agy --hub exited (code $code) before printing a URL.\n${recentOutput.toString().trim()}")
                }
            } catch (e: Exception) {
                onError("Failed to launch agy --hub: ${e.message}")
            }
        }, "GravityPilot-Hub").apply { isDaemon = true; start() }
    }

    fun stop() {
        CrossPlatformProcess.killTree(hubProcess)
        hubProcess = null
        currentUrl = null
        currentPort = 0
    }

    /**
     * `agy --hub` only prints its bootstrap `http://localhost:<port>/#t=<token>` banner
     * when attached to a real PTY. We invoke IntelliJ's bundled `com.pty4j.PtyProcessBuilder`
     * via reflection so we work cross-platform (Linux/macOS/Windows ConPTY) with zero extra
     * compile dependencies and full 2024.3–2026.3+ Plugin Verifier compatibility.
     */
    private fun startWithPtyFallback(cmd: List<String>, workDir: File?): Process {
        val env = LinkedHashMap<String, String>(System.getenv())
        CrossPlatformProcess.mergePathEnvironment(env, CrossPlatformProcess.defaultExtraBinaryDirs(env = env))

        val ptyProc = runCatching {
            val builderClass = Class.forName("com.pty4j.PtyProcessBuilder")
            val ctor = builderClass.getConstructor(Array<String>::class.java)
            val builder = ctor.newInstance(cmd.toTypedArray())
            builderClass.getMethod("setEnvironment", Map::class.java).invoke(builder, env)
            if (workDir != null) {
                builderClass.getMethod("setDirectory", String::class.java).invoke(builder, workDir.absolutePath)
            }
            builderClass.getMethod("setRedirectErrorStream", Boolean::class.javaPrimitiveType).invoke(builder, true)
            builderClass.getMethod("start").invoke(builder) as Process
        }.getOrNull()

        if (ptyProc != null) return ptyProc

        return CrossPlatformProcess.configureProcessBuilder(cmd, workDir)
            .redirectErrorStream(true)
            .start()
    }

    private fun findFreePort(): Int =
        ServerSocket(0).use { it.localPort }

    override fun dispose() {
        stop()
    }

    companion object {
        fun getInstance(project: Project): AgyHubService =
            project.getService(AgyHubService::class.java)
    }
}
