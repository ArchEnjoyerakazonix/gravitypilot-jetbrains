package dev.gravitypilot.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path

class ConversationStoreTest {

    @Test
    fun `persists and reloads multiple conversations`(@TempDir tempDir: Path) {
        val file = File(tempDir.toFile(), "conversations.json")
        val store = ConversationStore(file)

        val c1 = SavedConversation(
            title = "First chat",
            agyConversationId = "agy-1",
            messages = mutableListOf(
                ChatMessageRecord("user", "Hello"),
                ChatMessageRecord("assistant", "Hi there!")
            )
        )
        val c2 = SavedConversation(
            title = "Second chat",
            agyConversationId = "agy-2",
            messages = mutableListOf(ChatMessageRecord("user", "Fix bug"))
        )
        store.upsert(c1)
        store.upsert(c2)

        val reloaded = ConversationStore(file)
        assertEquals(2, reloaded.list().size)
        assertEquals("agy-1", reloaded.get(c1.localId)?.agyConversationId)
        assertEquals(2, reloaded.get(c1.localId)?.messages?.size)

        reloaded.delete(c1.localId)
        assertEquals(1, reloaded.list().size)
        assertEquals("Second chat", reloaded.list().first().title)
    }

    @Test
    fun `formats relative time and truncates titles`() {
        val now = 1_000_000L
        assertEquals("now", ConversationStore.formatRelativeTime(now - 5_000L, now))
        assertEquals("7m", ConversationStore.formatRelativeTime(now - 7 * 60_000L, now))
        assertEquals("2h", ConversationStore.formatRelativeTime(now - 2 * 3600_000L, now))
        assertEquals("3d", ConversationStore.formatRelativeTime(now - 3 * 86400_000L, now))
        assertTrue(ConversationStore.makeTitle("a".repeat(60)).endsWith("…"))
    }
}
