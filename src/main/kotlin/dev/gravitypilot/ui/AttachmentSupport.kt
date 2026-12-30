package dev.gravitypilot.ui

import dev.gravitypilot.platform.CrossPlatformProcess
import dev.gravitypilot.platform.OsFamily
import java.awt.Graphics2D
import java.awt.Image
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetAdapter
import java.awt.dnd.DropTargetDropEvent
import java.awt.image.BufferedImage
import java.io.File
import java.net.URI
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import javax.swing.JComponent

data class AttachmentItem(
    val file: File,
    val displayName: String = file.name
) {
    val isFolder: Boolean
        get() = file.isDirectory

    val isImage: Boolean
        get() = !isFolder && file.extension.lowercase(Locale.ROOT) in IMAGE_EXTENSIONS

    val sizeLabel: String
        get() = if (isFolder) "folder" else formatSize(if (file.isFile) file.length() else 0L)

    companion object {
        val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "svg")

        fun formatSize(bytes: Long): String = when {
            bytes < 1024L -> "${bytes}B"
            bytes < 1024L * 1024L -> "${bytes / 1024L}KB"
            else -> "${"%.1f".format(Locale.ROOT, bytes / (1024.0 * 1024.0))}MB"
        }
    }
}

object AttachmentSupport {

    fun attachmentsDir(): File {
        val home = System.getProperty("user.home").orEmpty()
        val dir = if (home.isNotBlank()) {
            File(home, ".gravitypilot/attachments")
        } else {
            File(System.getProperty("java.io.tmpdir"), "gravitypilot-attachments")
        }
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /**
     * Reads an image or file list from the system clipboard if present.
     * Returns empty list when clipboard holds plain text (so normal paste proceeds).
     */
    fun readClipboardAttachments(): List<AttachmentItem> {
        val clipboard = runCatching { Toolkit.getDefaultToolkit().systemClipboard }.getOrNull() ?: return emptyList()
        val contents = runCatching { clipboard.getContents(null) }.getOrNull() ?: return emptyList()

        // 1. Copied files from file manager
        if (contents.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
            val files = runCatching {
                @Suppress("UNCHECKED_CAST")
                contents.getTransferData(DataFlavor.javaFileListFlavor) as? List<File>
            }.getOrNull().orEmpty().filter { it.isFile }
            if (files.isNotEmpty()) {
                return files.map { AttachmentItem(it) }
            }
        }

        // 2. Copied screenshot / image via Java AWT clipboard
        if (contents.isDataFlavorSupported(DataFlavor.imageFlavor)) {
            val image = runCatching {
                contents.getTransferData(DataFlavor.imageFlavor) as? Image
            }.getOrNull()
            if (image != null) {
                val saved = saveImageAsPng(image)
                if (saved != null) {
                    return listOf(AttachmentItem(saved))
                }
            }
        }

        // 3. Linux Wayland / X11 fallback (Java Swing clipboard often misses wl-copy/screenshot images)
        if (CrossPlatformProcess.currentOs() == OsFamily.LINUX) {
            readLinuxNativeClipboardAttachments().takeIf { it.isNotEmpty() }?.let { return it }
        }

        return emptyList()
    }

    private fun readLinuxNativeClipboardAttachments(): List<AttachmentItem> {
        val types = runCommandOutput(listOf("wl-paste", "--list-types"))
            ?.lines()
            ?.map { it.trim().lowercase(Locale.ROOT) }
            ?.filter { it.isNotEmpty() }
            .orEmpty()

        if (types.isNotEmpty()) {
            if ("text/uri-list" in types) {
                val rawUris = runCommandOutput(listOf("wl-paste", "--type", "text/uri-list"))
                val files = parseUriList(rawUris)
                if (files.isNotEmpty()) return files.map { AttachmentItem(it) }
            }
            val imgMime = types.firstOrNull { it == "image/png" || it == "image/jpeg" || it == "image/webp" }
            if (imgMime != null) {
                val ext = imgMime.substringAfter('/').replace("jpeg", "jpg")
                val saved = saveCommandBinary(listOf("wl-paste", "--type", imgMime), ext)
                if (saved != null) return listOf(AttachmentItem(saved))
            }
        }

        // X11 xclip fallback
        val xTypes = runCommandOutput(listOf("xclip", "-selection", "clipboard", "-t", "TARGETS", "-o"))
            ?.lines()
            ?.map { it.trim().lowercase(Locale.ROOT) }
            .orEmpty()
        if ("text/uri-list" in xTypes) {
            val rawUris = runCommandOutput(listOf("xclip", "-selection", "clipboard", "-t", "text/uri-list", "-o"))
            val files = parseUriList(rawUris)
            if (files.isNotEmpty()) return files.map { AttachmentItem(it) }
        }
        val xImgMime = xTypes.firstOrNull { it == "image/png" || it == "image/jpeg" }
        if (xImgMime != null) {
            val ext = xImgMime.substringAfter('/').replace("jpeg", "jpg")
            val saved = saveCommandBinary(listOf("xclip", "-selection", "clipboard", "-t", xImgMime, "-o"), ext)
            if (saved != null) return listOf(AttachmentItem(saved))
        }

        return emptyList()
    }

    private fun parseUriList(raw: String?): List<File> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("file://") }
            .mapNotNull { line ->
                runCatching { File(URI(line)) }.getOrNull()?.takeIf { it.exists() }
            }
            .toList()
    }

    private fun runCommandOutput(cmd: List<String>): String? = runCatching {
        val proc = ProcessBuilder(cmd).redirectErrorStream(false).start()
        val out = proc.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
        if (!proc.waitFor(2, TimeUnit.SECONDS)) {
            CrossPlatformProcess.killTree(proc)
            return null
        }
        if (proc.exitValue() == 0) out else null
    }.getOrNull()

    private fun saveCommandBinary(cmd: List<String>, ext: String): File? = runCatching {
        val targetDir = attachmentsDir()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT).format(Date())
        val outFile = File(targetDir, "clipboard-$stamp.$ext")
        val proc = ProcessBuilder(cmd).redirectErrorStream(false).start()
        val bytes = proc.inputStream.readBytes()
        if (!proc.waitFor(3, TimeUnit.SECONDS)) {
            CrossPlatformProcess.killTree(proc)
            return null
        }
        if (proc.exitValue() != 0 || bytes.isEmpty()) return null
        outFile.writeBytes(bytes)
        outFile
    }.getOrNull()

    fun saveImageAsPng(image: Image, targetDir: File = attachmentsDir()): File? = runCatching {
        if (!targetDir.exists()) targetDir.mkdirs()
        val buffered = toBufferedImage(image)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT).format(Date())
        val outFile = File(targetDir, "clipboard-$stamp.png")
        ImageIO.write(buffered, "png", outFile)
        outFile
    }.getOrNull()

    fun installFileDropTarget(component: JComponent, onFilesDropped: (List<File>) -> Unit) {
        DropTarget(component, object : DropTargetAdapter() {
            override fun drop(dtde: DropTargetDropEvent) {
                runCatching {
                    if (!dtde.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                        dtde.rejectDrop()
                        return
                    }
                    dtde.acceptDrop(DnDConstants.ACTION_COPY)
                    @Suppress("UNCHECKED_CAST")
                    val files = (dtde.transferable.getTransferData(DataFlavor.javaFileListFlavor) as? List<File>)
                        .orEmpty()
                        .filter { it.isFile }
                    if (files.isNotEmpty()) {
                        onFilesDropped(files)
                    }
                    dtde.dropComplete(true)
                }.onFailure {
                    runCatching { dtde.dropComplete(false) }
                }
            }
        })
    }

    fun readClipboardText(): String? {
        val clipboard = runCatching { Toolkit.getDefaultToolkit().systemClipboard }.getOrNull() ?: return null
        val contents = runCatching { clipboard.getContents(null) }.getOrNull() ?: return null
        if (!contents.isDataFlavorSupported(DataFlavor.stringFlavor)) return null
        return runCatching { contents.getTransferData(DataFlavor.stringFlavor) as? String }.getOrNull()
    }

    fun formatPromptBlock(attachments: List<AttachmentItem>): String {
        if (attachments.isEmpty()) return ""
        return buildString {
            appendLine("## Attached Files")
            appendLine("The user attached the following local file(s)/folder(s). Inspect them directly with your file-reading/search tools:")
            for (item in attachments) {
                val kind = when {
                    item.isFolder -> "folder"
                    item.isImage -> "image"
                    else -> "file"
                }
                appendLine("- [$kind] `${item.file.absolutePath}` (${item.sizeLabel})")
            }
        }.trim()
    }

    fun formatDisplaySummary(attachments: List<AttachmentItem>): String {
        if (attachments.isEmpty()) return ""
        return attachments.joinToString(", ") {
            val icon = when {
                it.isFolder -> "📁 "
                it.isImage -> "🖼 "
                else -> "📄 "
            }
            icon + it.displayName
        }
    }

    private fun toBufferedImage(image: Image): BufferedImage {
        if (image is BufferedImage) return image
        val width = image.getWidth(null).coerceAtLeast(1)
        val height = image.getHeight(null).coerceAtLeast(1)
        val buffered = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val g2: Graphics2D = buffered.createGraphics()
        try {
            g2.drawImage(image, 0, 0, null)
        } finally {
            g2.dispose()
        }
        return buffered
    }
}
