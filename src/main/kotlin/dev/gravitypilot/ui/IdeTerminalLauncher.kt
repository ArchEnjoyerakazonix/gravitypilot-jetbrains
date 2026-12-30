package dev.gravitypilot.ui

import com.intellij.openapi.project.Project
import org.jetbrains.plugins.terminal.TerminalToolWindowManager

/**
 * Isolated wrapper around the optional `org.jetbrains.plugins.terminal` plugin.
 * Calling [tryRunCommand] inside `runCatching` ensures GravityPilot still loads cleanly
 * if the user disables the bundled Terminal plugin.
 */
object IdeTerminalLauncher {

    @Suppress("DEPRECATION") // Kept for binary compatibility across JetBrains IDEs 2024.3–2026.3+
    fun tryRunCommand(
        project: Project,
        tabName: String,
        command: String
    ): Boolean = runCatching {
        val manager = TerminalToolWindowManager.getInstance(project)
        val widget = manager.createShellWidget(project.basePath, tabName, true, false)
        widget.sendCommandToExecute(command)
        true
    }.getOrDefault(false)
}
