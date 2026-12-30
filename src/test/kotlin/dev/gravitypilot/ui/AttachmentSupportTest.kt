package dev.gravitypilot.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Path

class AttachmentSupportTest {

    @Test
    fun `detects images and formats sizes`() {
        val img = AttachmentItem(File("/tmp/screenshot.PNG"))
        val doc = AttachmentItem(File("/tmp/report.pdf"))

        assertTrue(img.isImage)
        assertFalse(doc.isImage)
        assertEquals("512B", AttachmentItem.formatSize(512))
        assertEquals("4KB", AttachmentItem.formatSize(4096))
        assertEquals("1.5MB", AttachmentItem.formatSize((1.5 * 1024 * 1024).toLong()))
    }

    @Test
    fun `saves pasted image as png and formats prompt block`(@TempDir tempDir: Path) {
        val img = BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB)
        val saved = AttachmentSupport.saveImageAsPng(img, tempDir.toFile())
        assertNotNull(saved)
        assertTrue(saved!!.isFile && saved.extension == "png" && saved.length() > 0)

        val item = AttachmentItem(saved)
        val block = AttachmentSupport.formatPromptBlock(listOf(item))
        assertTrue(block.contains("## Attached Files"))
        assertTrue(block.contains("[image]"))
        assertTrue(block.contains(saved.absolutePath))
    }

    @Test
    fun `formats display summary cleanly`() {
        val items = listOf(
            AttachmentItem(File("/tmp/a.png")),
            AttachmentItem(File("/tmp/notes.txt"))
        )
        assertEquals("🖼 a.png, 📄 notes.txt", AttachmentSupport.formatDisplaySummary(items))
        assertEquals("", AttachmentSupport.formatPromptBlock(emptyList()))
    }
}
