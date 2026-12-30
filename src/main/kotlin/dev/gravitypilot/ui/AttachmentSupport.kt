package dev.gravitypilot.ui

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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.imageio.ImageIO
import javax.swing.JComponent

data class AttachmentItem(
    val file: File,
    val displayName: String = file.name
) {
    val isImage: Boolean
        get() = file.extension.lowercase(Locale.ROOT) in IMAGE_EXTENSIONS

    val sizeLabel: String
        get() = formatSize(if (file.isFile) file.length() else 0L)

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

        // 2. Copied screenshot / image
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

        return emptyList()
    }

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

    fun formatPromptBlock(attachments: List<AttachmentItem>): String {
        if (attachments.isEmpty()) return ""
        return buildString {
            appendLine("## Attached Files")
            appendLine("The user attached the following local file(s). Inspect images/documents directly with your file-reading tool:")
            for (item in attachments) {
                val kind = if (item.isImage) "image" else "file"
                appendLine("- [$kind] `${item.file.absolutePath}` (${item.sizeLabel})")
            }
        }.trim()
    }

    fun formatDisplaySummary(attachments: List<AttachmentItem>): String {
        if (attachments.isEmpty()) return ""
        return attachments.joinToString(", ") { (if (it.isImage) "🖼 " else "📄 ") + it.displayName }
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
