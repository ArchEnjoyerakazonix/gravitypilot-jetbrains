package dev.gravitypilot

import dev.gravitypilot.checkpoint.DiffLineKind
import dev.gravitypilot.checkpoint.LineDiff
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LineDiffTest {

    @Test
    fun identicalFilesHaveZeroStatsAndNoHunks() {
        val text = "line1\nline2\nline3\n"
        val stats = LineDiff.computeStats(text, text)
        assertEquals(0, stats.added)
        assertEquals(0, stats.removed)
        assertTrue(LineDiff.computeHunks(text, text).isEmpty())
    }

    @Test
    fun newlyCreatedFileCountsAllLinesAdded() {
        val stats = LineDiff.computeStats("", "a\nb\nc\n")
        assertEquals(3, stats.added)
        assertEquals(0, stats.removed)
        val hunks = LineDiff.computeHunks("", "a\nb\nc\n")
        assertEquals(1, hunks.size)
        assertEquals(3, hunks.first().lines.count { it.kind == DiffLineKind.ADD })
    }

    @Test
    fun modifiedMiddleProducesContextAndSkippedLines() {
        val before = (1..20).joinToString("\n") { "line $it" }
        val after = (1..20).joinToString("\n") { if (it == 12) "LINE TWELVE" else "line $it" }

        val stats = LineDiff.computeStats(before, after)
        assertEquals(1, stats.added)
        assertEquals(1, stats.removed)

        val hunks = LineDiff.computeHunks(before, after, contextLines = 2)
        assertEquals(1, hunks.size)
        assertEquals(9, hunks.first().skippedBefore)
        assertEquals(1, hunks.first().lines.count { it.kind == DiffLineKind.REMOVE })
        assertEquals(1, hunks.first().lines.count { it.kind == DiffLineKind.ADD })
    }

    @Test
    fun deletedLinesCountAsRemoved() {
        val stats = LineDiff.computeStats("a\nb\nc\n", "a\n")
        assertEquals(0, stats.added)
        assertEquals(2, stats.removed)
    }
}
