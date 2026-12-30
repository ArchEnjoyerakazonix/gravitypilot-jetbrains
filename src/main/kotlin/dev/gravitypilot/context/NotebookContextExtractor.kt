package dev.gravitypilot.context

import dev.gravitypilot.protocol.MiniJson

/**
 * Extracts a clean, token-efficient summary from a Jupyter (.ipynb) notebook:
 * - Isolates the active cell matching the caret snippet (or last code cell).
 * - Preserves cell error outputs (ename, evalue, ANSI-stripped traceback).
 * - Strips bulky base64 image payloads (image/png, image/jpeg, etc.) to save quota.
 */
object NotebookContextExtractor {

    private val ANSI_ESCAPE = Regex("""\u001B\[[0-9;]*[A-Za-z]""")
    private const val MAX_OUTPUT_CHARS = 1600
    private const val MAX_CELL_SOURCE_CHARS = 2400

    data class CellSummary(
        val index: Int,
        val cellType: String,
        val executionCount: Int?,
        val source: String,
        val textOutputs: List<String>,
        val errorOutputs: List<String>,
        val omittedMediaCount: Int
    )

    @Suppress("UNCHECKED_CAST")
    fun extractCompactMarkdown(
        notebookJson: String,
        relativePath: String,
        caretHint: String? = null
    ): String {
        val root = try {
            MiniJson.parseObject(notebookJson)
        } catch (e: Exception) {
            return "Notebook `$relativePath` (could not parse JSON: ${e.message})"
        }

        val rawCells = root["cells"] as? List<Any?> ?: emptyList()
        if (rawCells.isEmpty()) {
            return "Notebook `$relativePath` (no cells)"
        }

        val summaries = rawCells.mapIndexedNotNull { idx, item ->
            val cell = item as? Map<String, Any?> ?: return@mapIndexedNotNull null
            parseCell(idx, cell)
        }

        val activeIndex = findActiveCellIndex(summaries, caretHint)
        val errorCells = summaries.filter { it.errorOutputs.isNotEmpty() }

        val sb = StringBuilder()
        sb.appendLine("### Jupyter Notebook: `$relativePath` (${summaries.size} cells)")

        val active = summaries.getOrNull(activeIndex)
        if (active != null) {
            appendCell(sb, active, heading = "Active Cell #${active.index + 1} (${active.cellType})")
        }

        val otherErrors = errorCells.filter { it.index != activeIndex }.take(3)
        for (errCell in otherErrors) {
            appendCell(sb, errCell, heading = "Error Cell #${errCell.index + 1} (${errCell.cellType})")
        }

        val totalMediaOmitted = summaries.sumOf { it.omittedMediaCount }
        if (totalMediaOmitted > 0) {
            sb.appendLine("_($totalMediaOmitted embedded media/image payload(s) omitted to save context)_")
        }

        return sb.toString().trim()
    }

    private fun parseCell(idx: Int, cell: Map<String, Any?>): CellSummary {
        val cellType = (cell["cell_type"] as? String) ?: "unknown"
        val execCount = (cell["execution_count"] as? Number)?.toInt()
        val source = joinSource(cell["source"])

        val textOutputs = ArrayList<String>()
        val errorOutputs = ArrayList<String>()
        var omittedMedia = 0

        val outputs = cell["outputs"] as? List<Any?> ?: emptyList()
        for (outItem in outputs) {
            val out = outItem.asStringMap() ?: continue
            when (out["output_type"] as? String) {
                "stream" -> {
                    val txt = stripAnsi(joinSource(out["text"])).trim()
                    if (txt.isNotEmpty()) textOutputs.add(truncate(txt, MAX_OUTPUT_CHARS))
                }
                "execute_result", "display_data" -> {
                    val data = out["data"].asStringMap() ?: emptyMap()
                    var hadMedia = false
                    for ((mime, value) in data) {
                        when {
                            mime.startsWith("image/") || mime == "application/pdf" -> {
                                omittedMedia++
                                hadMedia = true
                            }
                            mime == "text/plain" -> {
                                val txt = stripAnsi(joinSource(value)).trim()
                                if (txt.isNotEmpty()) textOutputs.add(truncate(txt, MAX_OUTPUT_CHARS))
                            }
                        }
                    }
                    if (hadMedia && textOutputs.isEmpty()) {
                        textOutputs.add("[media output omitted]")
                    }
                }
                "error" -> {
                    val ename = (out["ename"] as? String).orEmpty()
                    val evalue = stripAnsi((out["evalue"] as? String).orEmpty())
                    val tbRaw = out["traceback"] as? List<Any?> ?: emptyList()
                    val tb = stripAnsi(tbRaw.mapNotNull { it as? String }.joinToString("\n"))
                    val formatted = buildString {
                        if (ename.isNotBlank() || evalue.isNotBlank()) {
                            appendLine("$ename: $evalue".trim())
                        }
                        if (tb.isNotBlank()) {
                            append(truncate(tb.trim(), MAX_OUTPUT_CHARS))
                        }
                    }.trim()
                    if (formatted.isNotEmpty()) errorOutputs.add(formatted)
                }
            }
        }

        return CellSummary(
            index = idx,
            cellType = cellType,
            executionCount = execCount,
            source = source,
            textOutputs = textOutputs,
            errorOutputs = errorOutputs,
            omittedMediaCount = omittedMedia
        )
    }

    private fun findActiveCellIndex(cells: List<CellSummary>, caretHint: String?): Int {
        if (!caretHint.isNullOrBlank()) {
            val needle = caretHint.trim().lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            if (needle.length >= 3) {
                val matched = cells.firstOrNull { it.source.contains(needle) }
                if (matched != null) return matched.index
            }
        }
        return cells.lastOrNull { it.errorOutputs.isNotEmpty() }?.index
            ?: cells.lastOrNull { it.cellType == "code" && it.source.isNotBlank() }?.index
            ?: 0
    }

    private fun appendCell(sb: StringBuilder, cell: CellSummary, heading: String) {
        val execTag = cell.executionCount?.let { " [In $it]" } ?: ""
        sb.appendLine("#### $heading$execTag")
        val lang = if (cell.cellType == "code") "python" else "markdown"
        sb.appendLine("```$lang")
        sb.appendLine(truncate(cell.source.trim(), MAX_CELL_SOURCE_CHARS))
        sb.appendLine("```")
        if (cell.errorOutputs.isNotEmpty()) {
            sb.appendLine("**Error:**")
            sb.appendLine("```text")
            for (err in cell.errorOutputs) sb.appendLine(err)
            sb.appendLine("```")
        } else if (cell.textOutputs.isNotEmpty()) {
            sb.appendLine("**Output:**")
            sb.appendLine("```text")
            sb.appendLine(truncate(cell.textOutputs.joinToString("\n"), MAX_OUTPUT_CHARS))
            sb.appendLine("```")
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun Any?.asStringMap(): Map<String, Any?>? = this as? Map<String, Any?>

    private fun joinSource(raw: Any?): String = when (raw) {
        is String -> raw
        is List<*> -> raw.joinToString("") { it?.toString().orEmpty() }
        else -> ""
    }

    fun stripAnsi(text: String): String = ANSI_ESCAPE.replace(text, "")

    private fun truncate(text: String, maxChars: Int): String =
        if (text.length <= maxChars) text else text.take(maxChars) + "\n… (truncated)"
}
