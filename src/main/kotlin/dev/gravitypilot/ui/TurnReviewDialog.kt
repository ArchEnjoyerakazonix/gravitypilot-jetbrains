package dev.gravitypilot.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.gravitypilot.checkpoint.ChangedFileEntry
import dev.gravitypilot.checkpoint.CheckpointService
import dev.gravitypilot.checkpoint.DiffLineKind
import dev.gravitypilot.checkpoint.LineDiff
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.RoundRectangle2D
import javax.swing.Action
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Antigravity-style unified diff review dialog for the latest turn's file changes.
 */
class TurnReviewDialog(
    project: Project,
    private val turnSummary: String,
    initialEntries: List<ChangedFileEntry>,
    private val checkpointService: CheckpointService,
    private val onChanged: () -> Unit
) : DialogWrapper(project, true) {

    private var entries: List<ChangedFileEntry> = initialEntries
    private val listContainer = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
        border = JBUI.Borders.empty(6, 10, 10, 10)
    }

    private val panelBg = JBColor(Color(0xF6F8FA), Color(0x14161A))
    private val cardBg = JBColor(Color(0xFFFFFF), Color(0x191B20))
    private val cardBorder = JBColor(Color(0xD0D7DE), Color(0x2D3138))
    private val headerBg = JBColor(Color(0xF0F2F5), Color(0x1E2026))
    private val subtleText = JBColor(Color(0x57606A), Color(0x8B949E))
    private val mainText = JBColor(Color(0x1F2328), Color(0xE6EDF3))
    private val addColor = JBColor(Color(0x1A7F37), Color(0x3FB950))
    private val removeColor = JBColor(Color(0xCF222E), Color(0xF85149))
    private val addBg = JBColor(Color(0xE6FFEC), Color(0x153121))
    private val removeBg = JBColor(Color(0xFFEBE9), Color(0x381B1D))
    private val contextBg = JBColor(Color(0xFFFFFF), Color(0x16181C))
    private val pillBg = JBColor(Color(0xE8ECF0), Color(0x262930))

    init {
        title = "Review Changes"
        setOKButtonText("Close")
        init()
        rebuildCards()
    }

    override fun createActions(): Array<Action> = arrayOf(okAction)

    override fun createCenterPanel(): JComponent {
        val root = JPanel(BorderLayout(0, 0)).apply {
            background = panelBg
            preferredSize = Dimension(880, 620)
        }

        // Top "For Turn" bar
        val topBar = JPanel(BorderLayout(8, 0)).apply {
            background = headerBg
            isOpaque = true
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, cardBorder),
                JBUI.Borders.empty(8, 12)
            )

            val left = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
                isOpaque = false
                add(JBLabel("For Turn").apply {
                    font = UIUtil.getLabelFont().deriveFont(Font.BOLD, 11f)
                    foreground = mainText
                    isOpaque = true
                    background = pillBg
                    border = BorderFactory.createCompoundBorder(
                        BorderFactory.createLineBorder(cardBorder, 1, true),
                        JBUI.Borders.empty(2, 7)
                    )
                })
                val summary = turnSummary.replace(Regex("\\s+"), " ").trim().take(90)
                add(JBLabel(summary.ifEmpty { "Latest changes" }).apply {
                    font = UIUtil.getLabelFont().deriveFont(12f)
                    foreground = subtleText
                })
            }
            add(left, BorderLayout.CENTER)

            val undoAll = JButton("Undo All").apply {
                addActionListener {
                    checkpointService.rollbackEntireCheckpoint()
                    entries = emptyList()
                    onChanged()
                    rebuildCards()
                }
            }
            add(undoAll, BorderLayout.EAST)
        }

        val scroll = JBScrollPane(listContainer).apply {
            border = BorderFactory.createEmptyBorder()
            background = panelBg
            viewport.background = panelBg
            verticalScrollBar.unitIncrement = 18
        }

        root.add(topBar, BorderLayout.NORTH)
        root.add(scroll, BorderLayout.CENTER)
        return root
    }

    private fun rebuildCards() {
        listContainer.removeAll()
        if (entries.isEmpty()) {
            listContainer.add(Box.createVerticalStrut(40))
            listContainer.add(JBLabel("No changed files remaining in this turn.").apply {
                foreground = subtleText
                alignmentX = Component.CENTER_ALIGNMENT
            })
        } else {
            for (entry in entries) {
                listContainer.add(buildFileCard(entry))
                listContainer.add(Box.createVerticalStrut(10))
            }
        }
        listContainer.revalidate()
        listContainer.repaint()
    }

    private fun buildFileCard(entry: ChangedFileEntry): JComponent {
        val stats = LineDiff.computeStats(entry.beforeText, entry.afterText)
        val hunks = LineDiff.computeHunks(entry.beforeText, entry.afterText, contextLines = 3)
        val slash = entry.relativePath.lastIndexOf('/')
        val fileName = if (slash >= 0) entry.relativePath.substring(slash + 1) else entry.relativePath
        val dirPath = if (slash >= 0) entry.relativePath.substring(0, slash) else ""

        val bodyPanel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            background = contextBg
            isOpaque = true
            isVisible = true
        }

        val mono = JBUI.Fonts.create(Font.MONOSPACED, 12)
        if (hunks.isEmpty()) {
            bodyPanel.add(JBLabel("No textual differences").apply {
                foreground = subtleText
                border = JBUI.Borders.empty(8, 12)
            })
        } else {
            for (hunk in hunks) {
                if (hunk.skippedBefore > 0) {
                    val skippedRow = JPanel(FlowLayout(FlowLayout.CENTER, 0, 4)).apply {
                        background = headerBg
                        isOpaque = true
                        border = BorderFactory.createMatteBorder(1, 0, 1, 0, cardBorder)
                        add(JBLabel("+${hunk.skippedBefore} more lines").apply {
                            font = UIUtil.getLabelFont().deriveFont(11f)
                            foreground = subtleText
                            isOpaque = true
                            background = pillBg
                            border = BorderFactory.createCompoundBorder(
                                BorderFactory.createLineBorder(cardBorder, 1, true),
                                JBUI.Borders.empty(1, 8)
                            )
                        })
                    }
                    bodyPanel.add(skippedRow)
                }

                for (line in hunk.lines) {
                    val rowBg = when (line.kind) {
                        DiffLineKind.ADD -> addBg
                        DiffLineKind.REMOVE -> removeBg
                        DiffLineKind.CONTEXT -> contextBg
                    }
                    val numText = when (line.kind) {
                        DiffLineKind.ADD -> line.newLine?.toString().orEmpty()
                        DiffLineKind.REMOVE -> line.oldLine?.toString().orEmpty()
                        DiffLineKind.CONTEXT -> line.newLine?.toString().orEmpty()
                    }
                    val prefix = when (line.kind) {
                        DiffLineKind.ADD -> "+"
                        DiffLineKind.REMOVE -> "-"
                        DiffLineKind.CONTEXT -> " "
                    }
                    val prefixColor = when (line.kind) {
                        DiffLineKind.ADD -> addColor
                        DiffLineKind.REMOVE -> removeColor
                        DiffLineKind.CONTEXT -> subtleText
                    }

                    val row = JPanel(BorderLayout(8, 0)).apply {
                        background = rowBg
                        isOpaque = true
                        border = JBUI.Borders.empty(1, 8, 1, 8)

                        val gutter = JBLabel(numText.padStart(4, ' ')).apply {
                            font = mono
                            foreground = subtleText
                        }
                        val code = JBLabel("$prefix ${line.text.replace("\t", "    ")}").apply {
                            font = mono
                            foreground = if (line.kind == DiffLineKind.CONTEXT) mainText else prefixColor
                        }
                        add(gutter, BorderLayout.WEST)
                        add(code, BorderLayout.CENTER)
                        maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
                    }
                    bodyPanel.add(row)
                }
            }
        }

        val chevron = JBLabel("⌄").apply {
            font = UIUtil.getLabelFont().deriveFont(13f)
            foreground = subtleText
        }

        val card = object : JPanel(BorderLayout()) {
            override fun paintComponent(g: Graphics) {
                val g2 = g.create() as Graphics2D
                try {
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                    val rr = RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, 10f, 10f)
                    g2.color = cardBg
                    g2.fill(rr)
                    g2.color = cardBorder
                    g2.stroke = BasicStroke(1f)
                    g2.draw(rr)
                } finally {
                    g2.dispose()
                }
            }
        }.apply {
            isOpaque = false
            border = JBUI.Borders.empty(1)
            alignmentX = Component.LEFT_ALIGNMENT
        }

        val fileHeader = JPanel(BorderLayout(8, 0)).apply {
            background = headerBg
            isOpaque = true
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, cardBorder),
                JBUI.Borders.empty(6, 12)
            )
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)

            val left = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0)).apply {
                isOpaque = false
                if (entry.isNewlyCreated) {
                    add(JBLabel("NEW").apply {
                        font = UIUtil.getLabelFont().deriveFont(Font.BOLD, 10f)
                        foreground = addColor
                    })
                }
                add(JBLabel(fileName).apply {
                    font = UIUtil.getLabelFont().deriveFont(Font.BOLD, 12f)
                    foreground = mainText
                })
                if (dirPath.isNotEmpty()) {
                    add(JBLabel(dirPath).apply {
                        font = UIUtil.getLabelFont().deriveFont(11f)
                        foreground = subtleText
                    })
                }
            }

            val right = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0)).apply {
                isOpaque = false
                if (stats.added > 0) {
                    add(JBLabel("+${stats.added}").apply {
                        font = UIUtil.getLabelFont().deriveFont(Font.BOLD, 11.5f)
                        foreground = addColor
                    })
                }
                if (stats.removed > 0) {
                    add(JBLabel("-${stats.removed}").apply {
                        font = UIUtil.getLabelFont().deriveFont(Font.BOLD, 11.5f)
                        foreground = removeColor
                    })
                }
                add(JButton("Side-by-Side").apply {
                    font = UIUtil.getLabelFont().deriveFont(11f)
                    addActionListener { checkpointService.openNativeDiff(entry) }
                })
                add(JButton("Revert").apply {
                    font = UIUtil.getLabelFont().deriveFont(11f)
                    addActionListener {
                        if (checkpointService.revertSingleFile(entry)) {
                            entries = checkpointService.lastChangedFiles
                            onChanged()
                            rebuildCards()
                        }
                    }
                })
                add(chevron)
            }

            add(left, BorderLayout.CENTER)
            add(right, BorderLayout.EAST)

            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    bodyPanel.isVisible = !bodyPanel.isVisible
                    chevron.text = if (bodyPanel.isVisible) "⌄" else "›"
                    card.revalidate()
                    listContainer.revalidate()
                    listContainer.repaint()
                }
            })
        }

        card.add(fileHeader, BorderLayout.NORTH)
        card.add(bodyPanel, BorderLayout.CENTER)
        return card
    }
}
