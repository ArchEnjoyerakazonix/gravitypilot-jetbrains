package dev.gravitypilot.checkpoint

enum class DiffLineKind {
    CONTEXT,
    ADD,
    REMOVE
}

data class DiffLine(
    val kind: DiffLineKind,
    val oldLine: Int?,
    val newLine: Int?,
    val text: String
)

data class DiffHunk(
    val skippedBefore: Int,
    val lines: List<DiffLine>
)

data class LineDiffStats(
    val added: Int,
    val removed: Int
)

object LineDiff {

    private const val MAX_LCS_CELLS = 1_440_000L

    fun splitLines(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val lines = normalized.split('\n')
        return if (lines.size > 1 && lines.last().isEmpty()) lines.dropLast(1) else lines
    }

    fun computeStats(beforeText: String, afterText: String): LineDiffStats {
        val diff = computeRawDiff(splitLines(beforeText), splitLines(afterText))
        var added = 0
        var removed = 0
        for (line in diff) {
            when (line.kind) {
                DiffLineKind.ADD -> added++
                DiffLineKind.REMOVE -> removed++
                DiffLineKind.CONTEXT -> Unit
            }
        }
        return LineDiffStats(added = added, removed = removed)
    }

    fun computeHunks(beforeText: String, afterText: String, contextLines: Int = 3): List<DiffHunk> {
        val raw = computeRawDiff(splitLines(beforeText), splitLines(afterText))
        if (raw.isEmpty()) return emptyList()

        val changeIndices = raw.indices.filter { raw[it].kind != DiffLineKind.CONTEXT }
        if (changeIndices.isEmpty()) return emptyList()

        val ranges = ArrayList<IntRange>()
        var start = (changeIndices.first() - contextLines).coerceAtLeast(0)
        var end = (changeIndices.first() + contextLines).coerceAtMost(raw.lastIndex)

        for (idx in changeIndices.drop(1)) {
            val s = (idx - contextLines).coerceAtLeast(0)
            val e = (idx + contextLines).coerceAtMost(raw.lastIndex)
            if (s <= end + 1) {
                end = maxOf(end, e)
            } else {
                ranges.add(start..end)
                start = s
                end = e
            }
        }
        ranges.add(start..end)

        val hunks = ArrayList<DiffHunk>(ranges.size)
        var prevEnd = -1
        for (r in ranges) {
            val skipped = if (prevEnd < 0) r.first else (r.first - prevEnd - 1).coerceAtLeast(0)
            hunks.add(DiffHunk(skippedBefore = skipped, lines = raw.subList(r.first, r.last + 1)))
            prevEnd = r.last
        }
        return hunks
    }

    private fun computeRawDiff(before: List<String>, after: List<String>): List<DiffLine> {
        var prefix = 0
        while (prefix < before.size && prefix < after.size && before[prefix] == after[prefix]) {
            prefix++
        }

        var suffix = 0
        while (
            suffix < before.size - prefix &&
            suffix < after.size - prefix &&
            before[before.size - 1 - suffix] == after[after.size - 1 - suffix]
        ) {
            suffix++
        }

        val out = ArrayList<DiffLine>(maxOf(before.size, after.size) + 8)
        for (i in 0 until prefix) {
            out.add(DiffLine(DiffLineKind.CONTEXT, i + 1, i + 1, before[i]))
        }

        val midBefore = before.subList(prefix, before.size - suffix)
        val midAfter = after.subList(prefix, after.size - suffix)

        if (midBefore.isEmpty()) {
            midAfter.forEachIndexed { idx, line ->
                out.add(DiffLine(DiffLineKind.ADD, null, prefix + idx + 1, line))
            }
        } else if (midAfter.isEmpty()) {
            midBefore.forEachIndexed { idx, line ->
                out.add(DiffLine(DiffLineKind.REMOVE, prefix + idx + 1, null, line))
            }
        } else if (midBefore.size.toLong() * midAfter.size.toLong() <= MAX_LCS_CELLS) {
            val n = midBefore.size
            val m = midAfter.size
            val dp = Array(n + 1) { IntArray(m + 1) }
            for (i in n - 1 downTo 0) {
                for (j in m - 1 downTo 0) {
                    dp[i][j] = if (midBefore[i] == midAfter[j]) {
                        dp[i + 1][j + 1] + 1
                    } else {
                        maxOf(dp[i + 1][j], dp[i][j + 1])
                    }
                }
            }
            var i = 0
            var j = 0
            while (i < n && j < m) {
                if (midBefore[i] == midAfter[j]) {
                    out.add(DiffLine(DiffLineKind.CONTEXT, prefix + i + 1, prefix + j + 1, midBefore[i]))
                    i++
                    j++
                } else if (dp[i + 1][j] >= dp[i][j + 1]) {
                    out.add(DiffLine(DiffLineKind.REMOVE, prefix + i + 1, null, midBefore[i]))
                    i++
                } else {
                    out.add(DiffLine(DiffLineKind.ADD, null, prefix + j + 1, midAfter[j]))
                    j++
                }
            }
            while (i < n) {
                out.add(DiffLine(DiffLineKind.REMOVE, prefix + i + 1, null, midBefore[i]))
                i++
            }
            while (j < m) {
                out.add(DiffLine(DiffLineKind.ADD, null, prefix + j + 1, midAfter[j]))
                j++
            }
        } else {
            // Safe fallback for very large changed blocks so EDT never stalls or OOMs
            midBefore.forEachIndexed { idx, line ->
                out.add(DiffLine(DiffLineKind.REMOVE, prefix + idx + 1, null, line))
            }
            midAfter.forEachIndexed { idx, line ->
                out.add(DiffLine(DiffLineKind.ADD, null, prefix + idx + 1, line))
            }
        }

        val bSuffixStart = before.size - suffix
        val aSuffixStart = after.size - suffix
        for (k in 0 until suffix) {
            out.add(
                DiffLine(
                    DiffLineKind.CONTEXT,
                    bSuffixStart + k + 1,
                    aSuffixStart + k + 1,
                    before[bSuffixStart + k]
                )
            )
        }
        return out
    }
}
