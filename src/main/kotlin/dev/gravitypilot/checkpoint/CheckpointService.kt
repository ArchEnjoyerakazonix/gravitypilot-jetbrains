package dev.gravitypilot.checkpoint

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.history.Label
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import dev.gravitypilot.context.IdeContextCollector
import dev.gravitypilot.platform.CompatServices
import dev.gravitypilot.settings.GravityPilotSettings
import java.io.File
import java.nio.charset.StandardCharsets

data class ChangedFileEntry(
    val ioFile: File,
    val relativePath: String,
    val beforeText: String,
    val afterText: String,
    val isNewlyCreated: Boolean
)

data class TaskCheckpoint(
    val label: Label?,
    val summary: String,
    val snapshots: Map<String, String>,
    val trackedFiles: Set<String>
)

@Service(Service.Level.PROJECT)
class CheckpointService(private val project: Project) {

    @Volatile
    var lastCheckpoint: TaskCheckpoint? = null
        private set

    @Volatile
    var lastChangedFiles: List<ChangedFileEntry> = emptyList()
        private set

    private val skippedDirs = setOf(".git", "build", "node_modules", ".gradle", ".idea", "__pycache__", ".venv", "venv", "target", "dist")
    private val maxFiles = 200
    private val maxFileBytes = 1024 * 1024L

    fun captureCheckpoint(promptSummary: String): TaskCheckpoint {
        ApplicationManager.getApplication().invokeAndWait({
            FileDocumentManager.getInstance().saveAllDocuments()
        }, ModalityState.any())

        val label = if (GravityPilotSettings.getInstance().autoCreateLocalHistoryCheckpoint) {
            runCatching {
                val short = promptSummary.replace(Regex("\\s+"), " ").trim().take(48)
                CompatServices.localHistory().putSystemLabel(project, "GravityPilot: $short")
            }.getOrNull()
        } else null

        val snapshots = LinkedHashMap<String, String>()
        val trackedFiles = LinkedHashSet<String>()
        val basePath = project.basePath

        if (basePath != null) {
            val baseDir = File(basePath)
            // 1. Open editor files
            val openFiles = ApplicationManager.getApplication().runReadAction<Array<VirtualFile>> {
                CompatServices.fileEditorManager(project).openFiles
            }
            for (vf in openFiles) {
                if (snapshots.size >= maxFiles) break
                val ioFile = File(vf.path)
                snapshotFile(ioFile, baseDir, snapshots, trackedFiles)
            }

            // 2. Git-modified & untracked files
            val gitStatus = IdeContextCollector.runGit(baseDir, "status", "--porcelain", "--untracked-files=all")
            for (line in gitStatus.lineSequence()) {
                if (snapshots.size >= maxFiles) break
                if (line.length < 4) continue
                val rel = line.substring(3).substringAfter(" -> ").trim().trim('"')
                snapshotFile(File(baseDir, rel), baseDir, snapshots, trackedFiles)
            }

            // 3. Shallow project walk for quick small text files so newly modified unopened files are caught too
            if (snapshots.size < maxFiles) {
                walkShallow(baseDir, baseDir, depth = 0, maxDepth = 3, snapshots, trackedFiles)
            }
        }

        val cp = TaskCheckpoint(label, promptSummary, snapshots, trackedFiles)
        lastCheckpoint = cp
        return cp
    }

    fun diffAgainstCheckpoint(checkpoint: TaskCheckpoint): List<ChangedFileEntry> {
        val basePath = project.basePath ?: return emptyList()
        val baseDir = File(basePath)
        LocalFileSystem.getInstance().refresh(false)

        val changed = ArrayList<ChangedFileEntry>()
        val seen = HashSet<String>()

        // Check files that existed before
        for ((absPath, beforeText) in checkpoint.snapshots) {
            seen.add(absPath)
            val f = File(absPath)
            if (!f.exists()) continue
            val afterText = readUtf8IfSmall(f) ?: continue
            if (afterText != beforeText) {
                changed.add(
                    ChangedFileEntry(
                        ioFile = f,
                        relativePath = relPath(baseDir, f),
                        beforeText = beforeText,
                        afterText = afterText,
                        isNewlyCreated = false
                    )
                )
            }
        }

        // Check newly created files via git status (including inside new directories)
        val gitStatus = IdeContextCollector.runGit(baseDir, "status", "--porcelain", "--untracked-files=all")
        for (line in gitStatus.lineSequence()) {
            if (line.length < 4) continue
            val code = line.substring(0, 2)
            if (!code.contains('?') && !code.contains('A')) continue
            val rel = line.substring(3).substringAfter(" -> ").trim().trim('"')
            val f = File(baseDir, rel)
            val abs = f.absolutePath
            if (abs in seen || !f.isFile) continue
            val afterText = readUtf8IfSmall(f) ?: continue
            changed.add(
                ChangedFileEntry(
                    ioFile = f,
                    relativePath = relPath(baseDir, f),
                    beforeText = "",
                    afterText = afterText,
                    isNewlyCreated = true
                )
            )
        }

        lastChangedFiles = changed
        return changed
    }

    fun openNativeDiff(entry: ChangedFileEntry) {
        val vf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(entry.ioFile)
        val contentFactory = DiffContentFactory.getInstance()
        val leftContent = if (vf != null) {
            contentFactory.create(project, entry.beforeText, vf.fileType)
        } else {
            contentFactory.create(project, entry.beforeText)
        }
        val rightContent = if (vf != null) {
            contentFactory.create(project, vf)
        } else {
            contentFactory.create(project, entry.afterText)
        }

        val request = SimpleDiffRequest(
            "GravityPilot Diff — ${entry.relativePath}",
            leftContent,
            rightContent,
            "Before GravityPilot",
            if (vf != null) "Current (Editable)" else "After GravityPilot"
        )
        DiffManager.getInstance().showDiff(project, request)
    }

    fun revertSingleFile(entry: ChangedFileEntry): Boolean {
        return try {
            WriteCommandAction.runWriteCommandAction(project) {
                val vf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(entry.ioFile)
                if (entry.isNewlyCreated) {
                    if (vf != null && vf.exists()) {
                        vf.delete(this)
                    } else if (entry.ioFile.exists()) {
                        entry.ioFile.delete()
                    }
                } else {
                    if (vf != null && vf.exists()) {
                        val doc = FileDocumentManager.getInstance().getDocument(vf)
                        if (doc != null) {
                            doc.setText(entry.beforeText)
                            FileDocumentManager.getInstance().saveDocument(doc)
                        } else {
                            vf.setBinaryContent(entry.beforeText.toByteArray(StandardCharsets.UTF_8))
                        }
                    } else {
                        entry.ioFile.parentFile?.mkdirs()
                        entry.ioFile.writeText(entry.beforeText, StandardCharsets.UTF_8)
                    }
                }
            }
            LocalFileSystem.getInstance().refresh(false)
            lastChangedFiles = lastChangedFiles.filterNot { it.ioFile.absolutePath == entry.ioFile.absolutePath }
            notify("Reverted ${entry.relativePath}", NotificationType.INFORMATION)
            true
        } catch (e: Exception) {
            notify("Failed to revert ${entry.relativePath}: ${e.message}", NotificationType.ERROR)
            false
        }
    }

    fun rollbackEntireCheckpoint(): Boolean {
        val cp = lastCheckpoint ?: run {
            notify("No GravityPilot checkpoint available to revert.", NotificationType.WARNING)
            return false
        }
        val basePath = project.basePath ?: return false
        val baseDir = LocalFileSystem.getInstance().findFileByPath(basePath)

        // Prefer JetBrains Local History label revert when available
        val labelReverted = if (cp.label != null && baseDir != null) {
            runCatching {
                WriteCommandAction.runWriteCommandAction(project) {
                    cp.label.revert(project, baseDir)
                }
                true
            }.getOrDefault(false)
        } else false

        if (!labelReverted) {
            // Deterministic fallback: restore captured file snapshots
            val entries = lastChangedFiles.toList()
            for (entry in entries) {
                revertSingleFile(entry)
            }
        } else {
            LocalFileSystem.getInstance().refresh(false)
            lastChangedFiles = emptyList()
            notify("Rolled back workspace to checkpoint: ${cp.summary.take(40)}", NotificationType.INFORMATION)
        }
        return true
    }

    private fun walkShallow(
        dir: File,
        baseDir: File,
        depth: Int,
        maxDepth: Int,
        snapshots: MutableMap<String, String>,
        trackedFiles: MutableSet<String>
    ) {
        if (depth > maxDepth || snapshots.size >= maxFiles) return
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (snapshots.size >= maxFiles) return
            if (child.isDirectory) {
                if (child.name in skippedDirs || child.name.startsWith(".")) continue
                walkShallow(child, baseDir, depth + 1, maxDepth, snapshots, trackedFiles)
            } else {
                snapshotFile(child, baseDir, snapshots, trackedFiles)
            }
        }
    }

    private fun snapshotFile(
        file: File,
        baseDir: File,
        snapshots: MutableMap<String, String>,
        trackedFiles: MutableSet<String>
    ) {
        if (!file.isFile) return
        val abs = file.absolutePath
        if (abs in snapshots) return
        val rel = relPath(baseDir, file)
        if (rel.startsWith("..")) return
        val content = readUtf8IfSmall(file) ?: return
        snapshots[abs] = content
        trackedFiles.add(abs)
    }

    private fun readUtf8IfSmall(file: File): String? {
        if (!file.isFile || file.length() > maxFileBytes) return null
        return try {
            val bytes = file.readBytes()
            if (bytes.any { it == 0.toByte() }) return null // skip binary files
            String(bytes, StandardCharsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun relPath(baseDir: File, file: File): String = try {
        file.relativeTo(baseDir).path.replace(File.separatorChar, '/')
    } catch (_: Exception) {
        file.name
    }

    private fun notify(message: String, type: NotificationType) {
        NotificationGroupManager.getInstance()
            .getNotificationGroup("GravityPilot Notifications")
            .createNotification("GravityPilot", message, type)
            .notify(project)
    }

    companion object {
        fun getInstance(project: Project): CheckpointService =
            project.getService(CheckpointService::class.java)
    }
}
