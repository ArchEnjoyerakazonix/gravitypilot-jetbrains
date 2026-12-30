package dev.gravitypilot.actions

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.execution.actions.ConsoleActionsPostProcessor
import com.intellij.execution.ui.ConsoleView
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFile
import dev.gravitypilot.context.IdeContextCollector
import dev.gravitypilot.context.NotebookContextExtractor
import dev.gravitypilot.ui.GravityPilotToolWindowFactory

private fun dispatchEditorPrompt(project: Project, editor: Editor?, instruction: String) {
    if (editor == null) {
        GravityPilotToolWindowFactory.openAndSend(project, instruction, instruction)
        return
    }
    val doc = editor.document
    val file = FileDocumentManager.getInstance().getFile(doc)
    val relPath = if (file != null) IdeContextCollector.relativePath(project, file) else "active file"
    val line = doc.getLineNumber(editor.caretModel.offset) + 1
    val sel = editor.selectionModel.selectedText

    val context = if (file != null && file.extension.equals("ipynb", ignoreCase = true)) {
        val caretHint = sel ?: run {
            val start = doc.getLineStartOffset(line - 1)
            val end = doc.getLineEndOffset(line - 1)
            doc.text.substring(start, end)
        }
        NotebookContextExtractor.extractCompactMarkdown(doc.text, relPath, caretHint)
    } else {
        val lang = file?.fileType?.name?.lowercase()?.replace(" ", "").orEmpty()
        val body = if (!sel.isNullOrBlank()) sel else doc.text.take(6000)
        "### `$relPath` (line $line)\n```$lang\n$body\n```"
    }

    val full = "$context\n\n## Request\n$instruction"
    val shortTitle = "$instruction ($relPath:$line)"
    GravityPilotToolWindowFactory.openAndSend(project, shortTitle, full)
}

class SendSelectionToAgyAction : DumbAwareAction("Send Selection / File to GravityPilot") {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        dispatchEditorPrompt(project, e.getData(CommonDataKeys.EDITOR), "Review this code and help me with it.")
    }
}

class ExplainSelectionAction : DumbAwareAction("Explain Code with GravityPilot") {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        dispatchEditorPrompt(
            project,
            e.getData(CommonDataKeys.EDITOR),
            "Explain clearly what this code does, step by step, including any subtle edge cases."
        )
    }
}

class RefactorSelectionAction : DumbAwareAction("Refactor / Optimize with GravityPilot") {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        dispatchEditorPrompt(
            project,
            e.getData(CommonDataKeys.EDITOR),
            "Refactor and optimize this code for readability, correctness, and performance."
        )
    }
}

class WriteTestsAction : DumbAwareAction("Generate Unit Tests with GravityPilot") {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        dispatchEditorPrompt(
            project,
            e.getData(CommonDataKeys.EDITOR),
            "Write focused unit tests covering normal cases and edge cases for this code."
        )
    }
}

class FixWithAgyIntention : IntentionAction {
    override fun getText(): String = "Fix with GravityPilot (Antigravity)"
    override fun getFamilyName(): String = "GravityPilot"
    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean {
        if (editor == null || file == null) return false
        return IdeContextCollector.hasProblemOnCaretLine(project, editor)
    }

    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        if (editor == null) return
        val problems = IdeContextCollector.collectIdeProblemsBlock(project).orEmpty()
        val instruction = if (problems.isNotBlank()) {
            "Fix the errors/warnings at the current line.\n\n$problems"
        } else {
            "Inspect and fix any bug, type issue, or error around this line."
        }
        dispatchEditorPrompt(project, editor, instruction)
    }

    override fun startInWriteAction(): Boolean = false
}

class ExplainWithAgyIntention : IntentionAction {
    override fun getText(): String = "Explain with GravityPilot (Antigravity)"
    override fun getFamilyName(): String = "GravityPilot"
    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean =
        editor != null && file != null

    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        dispatchEditorPrompt(project, editor, "Explain this line/block clearly and concisely.")
    }

    override fun startInWriteAction(): Boolean = false
}

class AgyConsoleActionsPostProcessor : ConsoleActionsPostProcessor() {

    override fun postProcess(console: ConsoleView, actions: Array<AnAction>): Array<AnAction> {
        return actions + FixConsoleErrorAction()
    }

    override fun postProcessPopupActions(console: ConsoleView, actions: Array<AnAction>): Array<AnAction> {
        return actions + FixConsoleErrorAction()
    }

    private class FixConsoleErrorAction : DumbAwareAction(
        "Fix Console Error with GravityPilot",
        "Send console output / traceback to GravityPilot for diagnosis and fix",
        AllIcons.Actions.Lightning
    ) {
        override fun actionPerformed(e: AnActionEvent) {
            val project = e.project ?: return
            val editor = e.getData(CommonDataKeys.EDITOR)
            val rawOutput = editor?.selectionModel?.selectedText?.takeIf { it.isNotBlank() }
                ?: editor?.document?.text?.takeIf { it.isNotBlank() }
                ?: ""

            val lines = rawOutput.lines()
            val tail = lines.takeLast(120).joinToString("\n")
            val fullPrompt = if (tail.isNotBlank()) {
                "## Console Output\n```text\n$tail\n```\n\n## Request\nDiagnose the root cause of this error/failure and propose a minimal verified fix."
            } else {
                "Check the latest failure in this project and suggest a fix."
            }
            GravityPilotToolWindowFactory.openAndSend(
                project,
                "⚡ Fix console error",
                fullPrompt
            )
        }
    }
}
