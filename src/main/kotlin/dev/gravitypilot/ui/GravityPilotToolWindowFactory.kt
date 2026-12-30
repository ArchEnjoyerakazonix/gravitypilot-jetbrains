package dev.gravitypilot.ui

import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.content.ContentFactory
import dev.gravitypilot.platform.CompatServices
import java.util.WeakHashMap

class GravityPilotToolWindowFactory : ToolWindowFactory, DumbAware {

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = GravityPilotMainPanel(project, toolWindow.disposable)
        Disposer.register(toolWindow.disposable, panel)
        Disposer.register(toolWindow.disposable) {
            synchronized(panels) {
                panels.remove(project, panel)
            }
        }
        synchronized(panels) {
            panels[project] = panel
        }
        val content = ContentFactory.getInstance().createContent(panel, "", false)
        toolWindow.contentManager.addContent(content)
    }

    companion object {
        const val TOOL_WINDOW_ID = "GravityPilot"
        private val panels = WeakHashMap<Project, GravityPilotMainPanel>()

        fun openAndSend(project: Project, displayPrompt: String, fullPrompt: String) {
            val tw = CompatServices.toolWindowManager(project).getToolWindow(TOOL_WINDOW_ID) ?: return
            tw.activate {
                val panel = synchronized(panels) { panels[project] }
                panel?.dispatchExternalPrompt(displayPrompt, fullPrompt)
            }
        }
    }
}
