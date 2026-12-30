package dev.gravitypilot.context

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiTreeUtil
import dev.gravitypilot.platform.CompatServices
import dev.gravitypilot.platform.CrossPlatformProcess
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

data class ContextOptions(
    val includeSelectionOrFile: Boolean = true,
    val includeIdeProblems: Boolean = false,
    val includeGitDiff: Boolean = false,
    val smartNotebook: Boolean = true
)

object IdeContextCollector {

    private val HTML_TAG_REGEX = Regex("<[^>]+>")
    private const val MAX_PROBLEMS = 25
    private const val MAX_FILE_SNIPPET_CHARS = 6000
    private const val MAX_GIT_DIFF_CHARS = 6000

    fun buildPromptWithContext(project: Project, userPrompt: String, options: ContextOptions): String {
        val blocks = ArrayList<String>()

        if (options.includeSelectionOrFile) {
            val activeBlock = collectActiveEditorBlock(project, options.smartNotebook)
            if (!activeBlock.isNullOrBlank()) blocks.add(activeBlock)
        }

        if (options.includeIdeProblems) {
            val problemsBlock = collectIdeProblemsBlock(project)
            if (!problemsBlock.isNullOrBlank()) blocks.add(problemsBlock)
        }

        if (options.includeGitDiff) {
            val gitBlock = collectGitDiffBlock(project)
            if (!gitBlock.isNullOrBlank()) blocks.add(gitBlock)
        }

        if (blocks.isEmpty()) return userPrompt.trim()

        return buildString {
            appendLine("## IDE Context")
            for (b in blocks) {
                appendLine(b)
                appendLine()
            }
            appendLine("## Request")
            append(userPrompt.trim())
        }
    }

    fun collectActiveEditorBlock(project: Project, smartNotebook: Boolean): String? {
        return ApplicationManager.getApplication().runReadAction(Computable<String?> {
            val editor = CompatServices.fileEditorManager(project).selectedTextEditor ?: return@Computable null
            val doc = editor.document
            val file = FileDocumentManager.getInstance().getFile(doc) ?: return@Computable null
            val relPath = relativePath(project, file)
            val caretOffset = editor.caretModel.offset
            val caretLine = doc.getLineNumber(caretOffset) + 1
            val selection = editor.selectionModel.selectedText

            if (smartNotebook && file.extension.equals("ipynb", ignoreCase = true)) {
                val caretHint = selection ?: run {
                    val lineStart = doc.getLineStartOffset(caretLine - 1)
                    val lineEnd = doc.getLineEndOffset(caretLine - 1)
                    doc.text.substring(lineStart, lineEnd)
                }
                return@Computable NotebookContextExtractor.extractCompactMarkdown(doc.text, relPath, caretHint)
            }

            val lang = file.fileType.name.lowercase().replace(" ", "")
            val sb = StringBuilder()
            sb.appendLine("### Active File: `$relPath` (line $caretLine)")
            if (!selection.isNullOrBlank()) {
                val selStart = doc.getLineNumber(editor.selectionModel.selectionStart) + 1
                val selEnd = doc.getLineNumber(editor.selectionModel.selectionEnd) + 1
                sb.appendLine("Selected lines $selStart-$selEnd:")
                sb.appendLine("```$lang")
                sb.appendLine(truncate(selection, MAX_FILE_SNIPPET_CHARS))
                sb.appendLine("```")
            } else {
                val text = doc.text
                sb.appendLine("```$lang")
                sb.appendLine(truncate(text, MAX_FILE_SNIPPET_CHARS))
                sb.appendLine("```")
            }
            sb.toString().trim()
        })
    }

    /**
     * Collects diagnostics purely via public APIs (PsiErrorElement + MarkupModel RangeHighlighters).
     * Never accesses com.intellij.codeInsight.daemon.impl.* or @ApiStatus.Internal classes.
     */
    fun collectIdeProblemsBlock(project: Project): String? {
        return ApplicationManager.getApplication().runReadAction(Computable<String?> {
            val editor = CompatServices.fileEditorManager(project).selectedTextEditor ?: return@Computable null
            val doc = editor.document
            val file = FileDocumentManager.getInstance().getFile(doc) ?: return@Computable null
            val relPath = relativePath(project, file)
            val findings = LinkedHashSet<String>()

            val psiFile = PsiManager.getInstance(project).findFile(file)
            if (psiFile != null) {
                val psiErrors = PsiTreeUtil.collectElementsOfType(psiFile, PsiErrorElement::class.java)
                for (err in psiErrors) {
                    val line = doc.getLineNumber(err.textOffset.coerceIn(0, doc.textLength)) + 1
                    val desc = err.errorDescription.trim()
                    if (desc.isNotEmpty()) {
                        findings.add("- L$line [PSI error]: $desc")
                    }
                    if (findings.size >= MAX_PROBLEMS) break
                }
            }

            if (findings.size < MAX_PROBLEMS) {
                val docMarkup = DocumentMarkupModel.forDocument(doc, project, true)
                for (hl in docMarkup.allHighlighters) {
                    if (!hl.isValid) continue
                    val tooltipObj = hl.errorStripeTooltip ?: continue
                    val rawTooltip = tooltipObj.toString()
                    val cleaned = stripHtml(rawTooltip).replace(Regex("\\s+"), " ").trim()
                    if (cleaned.isEmpty()) continue
                    val line = doc.getLineNumber(hl.startOffset.coerceIn(0, doc.textLength)) + 1
                    findings.add("- L$line: $cleaned")
                    if (findings.size >= MAX_PROBLEMS) break
                }
            }

            if (findings.isEmpty()) return@Computable null
            buildString {
                appendLine("### IDE Diagnostics in `$relPath`")
                for (f in findings) appendLine(f)
            }.trim()
        })
    }

    fun hasProblemOnCaretLine(project: Project, editor: Editor): Boolean {
        val doc = editor.document
        val line = doc.getLineNumber(editor.caretModel.offset.coerceIn(0, doc.textLength))
        val lineStart = doc.getLineStartOffset(line)
        val lineEnd = doc.getLineEndOffset(line)

        val docMarkup = DocumentMarkupModel.forDocument(doc, project, true)
        for (hl in docMarkup.allHighlighters) {
            if (!hl.isValid || hl.errorStripeTooltip == null) continue
            if (hl.startOffset <= lineEnd && hl.endOffset >= lineStart) {
                return true
            }
        }
        return false
    }

    fun collectGitDiffBlock(project: Project): String? {
        val basePath = project.basePath ?: return null
        val dir = File(basePath)
        if (!dir.isDirectory) return null

        val status = runGit(dir, "status", "--short")
        val stat = runGit(dir, "diff", "--stat")
        val diff = runGit(dir, "diff")

        if (status.isBlank() && stat.isBlank() && diff.isBlank()) return null

        return buildString {
            appendLine("### Git Changes")
            if (status.isNotBlank()) {
                appendLine("```text")
                appendLine(truncate(status.trim(), 1500))
                appendLine("```")
            }
            if (diff.isNotBlank()) {
                appendLine("```diff")
                appendLine(truncate(diff.trim(), MAX_GIT_DIFF_CHARS))
                appendLine("```")
            }
        }.trim()
    }

    fun runGit(workDir: File, vararg args: String): String {
        return try {
            val cmd = listOf("git") + args
            val proc = CrossPlatformProcess.configureProcessBuilder(cmd, workDir)
                .redirectErrorStream(false)
                .start()
            val out = proc.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
            val finished = proc.waitFor(8, TimeUnit.SECONDS)
            if (!finished) {
                CrossPlatformProcess.killTree(proc)
                return ""
            }
            if (proc.exitValue() == 0) out else ""
        } catch (_: Exception) {
            ""
        }
    }

    fun relativePath(project: Project, file: VirtualFile): String {
        val basePath = project.basePath ?: return file.path
        val baseFile = File(basePath)
        val targetFile = VfsUtilCore.virtualToIoFile(file)
        return try {
            targetFile.relativeTo(baseFile).path.replace(File.separatorChar, '/')
        } catch (_: Exception) {
            file.path
        }
    }

    fun stripHtml(input: String): String =
        HTML_TAG_REGEX.replace(input, " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")

    private fun truncate(text: String, maxChars: Int): String =
        if (text.length <= maxChars) text else text.take(maxChars) + "\n… (truncated)"
}
