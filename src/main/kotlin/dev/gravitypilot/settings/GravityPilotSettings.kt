package dev.gravitypilot.settings

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import dev.gravitypilot.platform.CrossPlatformProcess
import dev.gravitypilot.platform.OsFamily
import java.io.File

@State(
    name = "GravityPilotSettings",
    storages = [Storage("gravitypilot.xml")]
)
class GravityPilotSettings : PersistentStateComponent<GravityPilotSettings.State> {

    data class State(
        var agyExecutablePath: String = "",
        var defaultMode: String = "",
        var defaultEffort: String = "",
        var defaultModel: String = "",
        var autoCreateLocalHistoryCheckpoint: Boolean = true,
        var autoAttachActiveSelection: Boolean = true
    )

    private var state = State()

    override fun getState(): State = state

    override fun loadState(state: State) {
        this.state = state
    }

    var agyExecutablePath: String
        get() = state.agyExecutablePath
        set(value) { state.agyExecutablePath = value.trim() }

    var defaultMode: String
        get() = state.defaultMode
        set(value) { state.defaultMode = value.trim() }

    var defaultEffort: String
        get() = state.defaultEffort
        set(value) { state.defaultEffort = value.trim() }

    var defaultModel: String
        get() = state.defaultModel
        set(value) { state.defaultModel = value.trim() }

    var autoCreateLocalHistoryCheckpoint: Boolean
        get() = state.autoCreateLocalHistoryCheckpoint
        set(value) { state.autoCreateLocalHistoryCheckpoint = value }

    var autoAttachActiveSelection: Boolean
        get() = state.autoAttachActiveSelection
        set(value) { state.autoAttachActiveSelection = value }

    fun resolveAgyExecutable(): String? {
        val configured = state.agyExecutablePath.trim()
        if (configured.isNotEmpty()) {
            val f = File(configured)
            if (f.isFile && f.canExecute()) return f.absolutePath
        }
        return detectAgyExecutable()
    }

    companion object {
        fun getInstance(): GravityPilotSettings =
            ApplicationManager.getApplication().getService(GravityPilotSettings::class.java)

        fun detectAgyExecutable(): String? {
            val os = CrossPlatformProcess.currentOs()
            val isWindows = os == OsFamily.WINDOWS
            val binaryNames = if (isWindows) {
                val pathExt = System.getenv("PATHEXT")
                    ?.split(';')
                    ?.map { it.trim().lowercase() }
                    ?.filter { it.isNotEmpty() }
                    ?: listOf(".exe", ".cmd", ".bat")
                (listOf(".exe", ".cmd", ".bat") + pathExt)
                    .distinct()
                    .map { "agy$it" } + "agy"
            } else {
                listOf("agy")
            }

            val candidates = ArrayList<File>()
            val dirs = LinkedHashSet<String>()
            dirs.addAll(CrossPlatformProcess.defaultExtraBinaryDirs(os))
            System.getenv().entries
                .firstOrNull { it.key.equals("PATH", ignoreCase = true) }
                ?.value
                ?.split(File.pathSeparatorChar)
                ?.filter { it.isNotBlank() }
                ?.let(dirs::addAll)

            for (dir in dirs) {
                for (name in binaryNames) {
                    candidates.add(File(dir, name))
                }
            }

            val directHit = candidates.firstOrNull { it.isFile && (isWindows || it.canExecute()) }?.absolutePath
            if (directHit != null) return directHit

            return CrossPlatformProcess.detectExecutableViaShellOrWhere("agy", os)
        }
    }
}
