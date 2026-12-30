package dev.gravitypilot.vcs

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.vcs.VcsDataKeys
import dev.gravitypilot.context.IdeContextCollector
import dev.gravitypilot.service.AgyStreamSessionService
import java.io.File

class GenerateCommitMessageAction : DumbAwareAction() {

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val commitMessageI = e.getData(VcsDataKeys.COMMIT_MESSAGE_CONTROL)
        val basePath = project.basePath ?: return

        ProgressManager.getInstance().run(object : Task.Backgroundable(
            project,
            "GravityPilot: Generating commit message…",
            true
        ) {
            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                val workDir = File(basePath)
                var diff = IdeContextCollector.runGit(workDir, "diff", "--cached")
                if (diff.isBlank()) {
                    diff = IdeContextCollector.runGit(workDir, "diff")
                }
                val status = IdeContextCollector.runGit(workDir, "status", "--short")

                if (diff.isBlank() && status.isBlank()) {
                    notify(project, "No uncommitted Git changes found.", NotificationType.WARNING)
                    return
                }

                val snippet = (if (diff.isNotBlank()) diff else status).take(6000)
                val prompt = """
                    Write a concise Conventional Commit message (one subject line <= 72 chars, optional short body only if needed) for the following Git changes.
                    Return ONLY the commit message text, with no markdown fences, quotes, or commentary.

                    $snippet
                """.trimIndent()

                val result = AgyStreamSessionService.getInstance(project).runOneShotJson(prompt, timeoutSec = 45)
                result.onSuccess { msg ->
                    val cleaned = msg.trim().removePrefix("```").removeSuffix("```").trim()
                    ApplicationManager.getApplication().invokeLater {
                        if (commitMessageI != null) {
                            commitMessageI.setCommitMessage(cleaned)
                        } else {
                            notify(project, "Generated message:\n$cleaned", NotificationType.INFORMATION)
                        }
                    }
                }.onFailure { err ->
                    notify(project, "Failed to generate commit message: ${err.message}", NotificationType.ERROR)
                }
            }
        })
    }

    private fun notify(project: com.intellij.openapi.project.Project, message: String, type: NotificationType) {
        ApplicationManager.getApplication().invokeLater {
            NotificationGroupManager.getInstance()
                .getNotificationGroup("GravityPilot Notifications")
                .createNotification("GravityPilot", message, type)
                .notify(project)
        }
    }
}
