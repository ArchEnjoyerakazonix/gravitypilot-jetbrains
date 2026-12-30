package dev.gravitypilot.ui

import com.intellij.icons.AllIcons
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.gravitypilot.backend.AgyModelOption
import dev.gravitypilot.backend.AgyUsageQuota
import dev.gravitypilot.protocol.AgyUsage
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
import java.awt.Image
import java.awt.RadialGradientPaint
import java.awt.RenderingHints
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Arc2D
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import javax.imageio.ImageIO
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JMenu
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.SwingUtilities

enum class PermissionPreset(
    val shortLabel: String,
    val title: String,
    val subtitle: String,
    val cliMode: String,
    val skipPermissions: Boolean
) {
    REVIEW(
        shortLabel = "Review",
        title = "Request Review",
        subtitle = "Ask before sensitive operations.",
        cliMode = "",
        skipPermissions = false
    ),
    AUTO(
        shortLabel = "Auto",
        title = "Auto",
        subtitle = "Automatically decide if commands run.",
        cliMode = "auto",
        skipPermissions = false
    ),
    TURBO(
        shortLabel = "Turbo",
        title = "Turbo",
        subtitle = "Run all commands without restrictions.",
        cliMode = "",
        skipPermissions = true
    ),
    ACCEPT_EDITS(
        shortLabel = "Edits",
        title = "Accept Edits",
        subtitle = "Auto-accept file edits only.",
        cliMode = "accept-edits",
        skipPermissions = false
    ),
    PLAN(
        shortLabel = "Plan",
        title = "Plan",
        subtitle = "Plan steps without modifying files.",
        cliMode = "plan",
        skipPermissions = false
    )
}

/**
 * Antigravity-styled rounded composer card matching the desktop UI:
 * - Rounded dark card (`18px`), proportional sans-serif input font, borderless hover pills.
 * - Image thumbnail strip with circular × removal badges.
 * - Custom vector Gemini sparkle & Claude starburst icons, circular quota ring (`agy usage`).
 * - Custom rounded Model selector popup with family + dim effort label, `#2B2E35` hover pill, and effort submenus.
 */
class AntigravityComposer(
    private val onSend: (text: String, attachments: List<AttachmentItem>, modelId: String, permission: PermissionPreset) -> Unit,
    private val onOpenFiles: () -> Unit,
    private val onOpenFolder: () -> Unit,
    private val onToggleContext: (ContextToggle) -> Unit,
    private val isContextEnabled: (ContextToggle) -> Boolean,
    private val onQuickAction: (String, ContextToggle?) -> Unit,
    private val onRefreshModels: (onLoaded: (List<AgyModelOption>) -> Unit) -> Unit,
    private val onLoadUsage: (onLoaded: (List<AgyUsageQuota>) -> Unit) -> Unit
) : JPanel(BorderLayout()) {

    enum class ContextToggle(val mention: String, val label: String) {
        SELECTION("@file", "Active selection / file"),
        PROBLEMS("@problems", "IDE diagnostics"),
        GIT("@git", "Current Git diff"),
        NOTEBOOK("@ipynb", "Smart .ipynb extraction")
    }

    private val pendingAttachments = ArrayList<AttachmentItem>()
    private var availableModels: List<AgyModelOption> = emptyList()
    private var selectedModelId: String = ""
    private var selectedFamily: String = "Default"
    private var selectedEffortText: String = ""
    private var selectedPermission: PermissionPreset = PermissionPreset.REVIEW
    private var contextUsage: AgyUsage? = null
    private var contextWindowLimit: Long = 512_000L

    private val cardBg = JBColor(Color(0xFFFFFF), Color(0x16181C))
    private val cardBorder = JBColor(Color(0xD0D7DE), Color(0x30333A))
    private val popupBg = JBColor(Color(0xFFFFFF), Color(0x1C1E22))
    private val hoverRowBg = JBColor(Color(0xEAECEF), Color(0x2B2E35))
    private val dividerColor = JBColor(Color(0xE1E4E8), Color(0x2C2F36))
    private val subtleText = JBColor(Color(0x656D76), Color(0x8B949E))
    private val mainText = JBColor(Color(0x1F2328), Color(0xE6EDF3))
    private val accentBlue = Color(0x1D9BF0)

    private val attachmentsStrip = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4)).apply {
        isOpaque = false
        border = JBUI.Borders.empty(6, 10, 0, 10)
        isVisible = false
    }

    val promptInput = JBTextArea(2, 12).apply {
        lineWrap = true
        wrapStyleWord = true
        isOpaque = false
        font = UIUtil.getLabelFont().deriveFont(13f)
        border = JBUI.Borders.empty(9, 12, 4, 12)
        foreground = mainText
        caretColor = mainText
        emptyText.text = "Ask anything, @ to mention, / for actions"
    }

    private val plusButton = GhostIconButton("+", tooltip = "Add Context").apply {
        font = UIUtil.getLabelFont().deriveFont(17f)
        addActionListener { showAddContextMenu() }
    }

    private val modelPill = ModelPillButton().apply {
        toolTipText = "Select model (agy models)"
        addActionListener { showModelMenu() }
    }

    private val permissionPill = ShieldPillButton().apply {
        toolTipText = "Local Permissions"
        addActionListener { showPermissionMenu() }
    }

    private val quotaRing = QuotaRingButton().apply {
        toolTipText = "View Usage Quota (agy usage)"
        addActionListener { showUsagePopup() }
    }

    private val sendCircleButton = CircleArrowSendButton(accentBlue).apply {
        toolTipText = "Send (Enter) • New line (Shift+Enter)"
        addActionListener { triggerSend() }
    }

    private val inputScroll = JBScrollPane(promptInput).apply {
        border = BorderFactory.createEmptyBorder()
        isOpaque = false
        viewport.isOpaque = false
        preferredSize = Dimension(0, 56)
    }

    init {
        isOpaque = false
        border = JBUI.Borders.empty(6, 8, 8, 8)

        val inner = object : JPanel(BorderLayout(0, 0)) {
            override fun paintComponent(g: Graphics) {
                val g2 = g.create() as Graphics2D
                try {
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                    val rr = RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, 18f, 18f)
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
            border = JBUI.Borders.empty(2, 2, 2, 2)
        }

        val leftBar = JPanel(FlowLayout(FlowLayout.LEFT, 2, 0)).apply {
            isOpaque = false
            add(plusButton)
            add(modelPill)
        }

        val rightBar = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
            isOpaque = false
            add(permissionPill)
            add(quotaRing)
            add(sendCircleButton)
        }

        val bottomBar = JPanel(BorderLayout(4, 0)).apply {
            isOpaque = false
            border = JBUI.Borders.empty(0, 6, 5, 6)
            add(leftBar, BorderLayout.WEST)
            add(rightBar, BorderLayout.EAST)
        }

        inner.add(attachmentsStrip, BorderLayout.NORTH)
        inner.add(inputScroll, BorderLayout.CENTER)
        inner.add(bottomBar, BorderLayout.SOUTH)
        add(inner, BorderLayout.CENTER)

        promptInput.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode == KeyEvent.VK_ENTER) {
                    if (!e.isShiftDown && !e.isAltDown) {
                        e.consume()
                        triggerSend()
                    }
                } else if (e.keyCode == KeyEvent.VK_V && (e.isControlDown || e.isMetaDown)) {
                    val pasted = AttachmentSupport.readClipboardAttachments()
                    if (pasted.isNotEmpty()) {
                        e.consume()
                        addAttachments(pasted)
                    }
                }
            }
        })

        AttachmentSupport.installFileDropTarget(promptInput) { files ->
            SwingUtilities.invokeLater { addAttachments(files.map { AttachmentItem(it) }) }
        }
        AttachmentSupport.installFileDropTarget(this) { files ->
            SwingUtilities.invokeLater { addAttachments(files.map { AttachmentItem(it) }) }
        }
    }

    fun getSelectedModelId(): String = selectedModelId
    fun getSelectedPermission(): PermissionPreset = selectedPermission

    fun setSendEnabled(enabled: Boolean) {
        sendCircleButton.isEnabled = enabled
        sendCircleButton.repaint()
    }

    fun updateContextUsage(usage: AgyUsage?) {
        contextUsage = usage
        contextWindowLimit = if (selectedModelId.contains("claude", ignoreCase = true)) 200_000L else 512_000L
        quotaRing.repaint()
    }

    fun getContextUsedPercent(): Int {
        val u = contextUsage ?: return 0
        val used = (u.inputTokens + u.cacheReadTokens + u.outputTokens).takeIf { it > 0L } ?: u.totalTokens
        return ((used * 100L) / contextWindowLimit.coerceAtLeast(1L)).toInt().coerceIn(0, 100)
    }

    fun setQuotaPercent(@Suppress("UNUSED_PARAMETER") percent: Int) {
        quotaRing.repaint()
    }

    fun setModels(models: List<AgyModelOption>) {
        availableModels = models
        if (selectedModelId.isEmpty() && models.isNotEmpty()) {
            val preferred = models.firstOrNull { it.id.contains("helium-medium", ignoreCase = true) }
                ?: models.first()
            applySelectedModel(preferred)
        }
    }

    private fun applySelectedModel(opt: AgyModelOption) {
        selectedModelId = opt.id
        selectedFamily = opt.family
        selectedEffortText = extractEffort(opt.displayName)
        modelPill.revalidate()
        modelPill.repaint()
    }

    private fun extractEffort(displayName: String): String {
        val m = Regex("\\(([^)]+)\\)").find(displayName)
        return m?.groupValues?.get(1)?.trim().orEmpty()
    }

    fun addAttachments(items: List<AttachmentItem>) {
        val existing = pendingAttachments.map { it.file.absolutePath }.toMutableSet()
        for (item in items) {
            if (existing.add(item.file.absolutePath)) pendingAttachments.add(item)
        }
        rebuildAttachmentStrip()
    }

    fun clearAfterSend() {
        promptInput.text = ""
        pendingAttachments.clear()
        rebuildAttachmentStrip()
    }

    private fun triggerSend() {
        if (!sendCircleButton.isEnabled) return
        val text = promptInput.text.trim()
        val snapshot = pendingAttachments.toList()
        if (text.isEmpty() && snapshot.isEmpty()) return
        onSend(text, snapshot, selectedModelId, selectedPermission)
    }

    private fun rebuildAttachmentStrip() {
        attachmentsStrip.removeAll()
        if (pendingAttachments.isEmpty()) {
            attachmentsStrip.isVisible = false
            revalidate()
            repaint()
            return
        }
        for (item in pendingAttachments.toList()) {
            attachmentsStrip.add(if (item.isImage) buildImageThumbnailChip(item) else buildFilePillChip(item))
        }
        attachmentsStrip.isVisible = true
        revalidate()
        repaint()
    }

    private fun buildImageThumbnailChip(item: AttachmentItem): JComponent {
        val thumbImage = runCatching {
            val img = ImageIO.read(item.file) ?: return@runCatching null
            img.getScaledInstance(44, 44, Image.SCALE_SMOOTH)
        }.getOrNull()

        return object : JComponent() {
            init {
                preferredSize = Dimension(46, 46)
                minimumSize = preferredSize
                maximumSize = preferredSize
                toolTipText = "${item.displayName} (${item.sizeLabel}) — click × to remove"
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                addMouseListener(object : MouseAdapter() {
                    override fun mouseClicked(e: MouseEvent) {
                        if (e.x >= width - 18 && e.y <= 18) removeAttachment(item)
                    }
                })
            }

            override fun paintComponent(g: Graphics) {
                val g2 = g.create() as Graphics2D
                try {
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                    val clip = RoundRectangle2D.Float(1f, 3f, 42f, 42f, 8f, 8f)
                    g2.clip(clip)
                    if (thumbImage != null) g2.drawImage(thumbImage, 1, 3, 42, 42, null)
                    else { g2.color = Color(0x2F3238); g2.fill(clip) }
                    g2.clip = null
                    g2.color = cardBorder
                    g2.draw(clip)

                    val badge = Ellipse2D.Float(width - 15f, 1f, 14f, 14f)
                    g2.color = Color(0x16181C)
                    g2.fill(badge)
                    g2.color = Color(0x5A5F68)
                    g2.draw(badge)
                    g2.color = Color(0xE6EDF3)
                    g2.stroke = BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    val cx = width - 8
                    val cy = 8
                    g2.drawLine(cx - 3, cy - 3, cx + 3, cy + 3)
                    g2.drawLine(cx + 3, cy - 3, cx - 3, cy + 3)
                } finally {
                    g2.dispose()
                }
            }
        }
    }

    private fun buildFilePillChip(item: AttachmentItem): JComponent {
        val icon = if (item.isFolder) "📁" else "📄"
        return JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
            isOpaque = true
            background = JBColor(Color(0xEBEEF2), Color(0x262930))
            border = BorderFactory.createLineBorder(cardBorder, 1, true)
            add(JBLabel("$icon ${item.displayName}").apply {
                font = font.deriveFont(11f)
                foreground = mainText
            })
            add(JBLabel("×").apply {
                font = font.deriveFont(Font.BOLD, 11f)
                foreground = subtleText
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                addMouseListener(object : MouseAdapter() {
                    override fun mouseClicked(e: MouseEvent) { removeAttachment(item) }
                })
            })
        }
    }

    private fun removeAttachment(item: AttachmentItem) {
        pendingAttachments.removeAll { it.file.absolutePath == item.file.absolutePath }
        rebuildAttachmentStrip()
    }

    private fun showAddContextMenu() {
        val menu = roundedPopup()
        menu.add(headerItem("Add Context"))
        menu.add(menuRow(PaperclipIcon(subtleText), "Files", null, false, null) {
            menu.isVisible = false
            onOpenFiles()
        })
        menu.add(menuRow(AllIcons.Nodes.Folder, "Folder", null, false, null) {
            menu.isVisible = false
            onOpenFolder()
        })
        menu.add(menuRow(AllIcons.Actions.MenuPaste, "Paste from Clipboard", null, false, null) {
            menu.isVisible = false
            pasteFromClipboard()
        })

        val mentions = JMenu("Mentions").apply {
            foreground = mainText
            background = popupBg
            isOpaque = true
            border = JBUI.Borders.empty(5, 10, 5, 10)
            for (toggle in ContextToggle.entries) {
                val activeMark = if (isContextEnabled(toggle)) "✓ " else "   "
                add(JMenuItem("$activeMark${toggle.mention} — ${toggle.label}").apply {
                    foreground = mainText
                    background = popupBg
                    isOpaque = true
                    addActionListener {
                        onToggleContext(toggle)
                        promptInput.requestFocusInWindow()
                    }
                })
            }
        }
        menu.add(mentions)

        val actions = JMenu("Actions").apply {
            foreground = mainText
            background = popupBg
            isOpaque = true
            border = JBUI.Borders.empty(5, 10, 5, 10)
            add(simpleActionItem("Explain active code") {
                onQuickAction("Explain the active code clearly and concisely.", null)
            })
            add(simpleActionItem("Fix IDE problems") {
                onQuickAction("Fix the current IDE errors/warnings.", ContextToggle.PROBLEMS)
            })
            add(simpleActionItem("Review Git diff") {
                onQuickAction("Review my current Git diff for bugs and edge cases.", ContextToggle.GIT)
            })
            add(simpleActionItem("Write unit tests") {
                onQuickAction("Write focused unit tests for the active code.", null)
            })
        }
        menu.add(actions)

        showAbove(menu, plusButton)
    }

    private fun simpleActionItem(text: String, action: () -> Unit): JMenuItem = JMenuItem(text).apply {
        foreground = mainText
        background = popupBg
        isOpaque = true
        addActionListener { action() }
    }

    private fun showModelMenu() {
        val menu = roundedPopup()
        val headerRow = JPanel(BorderLayout(8, 0)).apply {
            isOpaque = false
            border = JBUI.Borders.empty(4, 12, 6, 10)
            add(JBLabel("Model").apply {
                font = UIUtil.getLabelFont().deriveFont(11.5f)
                foreground = subtleText
            }, BorderLayout.WEST)
            add(JBLabel("↻").apply {
                font = UIUtil.getLabelFont().deriveFont(14f)
                foreground = subtleText
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                toolTipText = "Refresh models from agy"
                addMouseListener(object : MouseAdapter() {
                    override fun mouseClicked(e: MouseEvent) {
                        menu.isVisible = false
                        onRefreshModels { loaded ->
                            SwingUtilities.invokeLater {
                                setModels(loaded)
                                showModelMenu()
                            }
                        }
                    }
                })
            }, BorderLayout.EAST)
        }
        menu.add(headerRow)

        if (availableModels.isEmpty()) {
            menu.add(menuRow(null, "Load models from agy…", null, false, null) {
                menu.isVisible = false
                onRefreshModels { loaded ->
                    SwingUtilities.invokeLater {
                        setModels(loaded)
                        showModelMenu()
                    }
                }
            })
        } else {
            val grouped = LinkedHashMap<String, MutableList<AgyModelOption>>()
            for (m in availableModels) {
                grouped.getOrPut(m.family) { ArrayList() }.add(m)
            }
            for ((family, options) in grouped) {
                val isSelectedFamily = options.any { it.id == selectedModelId }
                val activeOpt = options.firstOrNull { it.id == selectedModelId }
                    ?: options.firstOrNull { it.displayName.contains("Medium", true) }
                    ?: options.first()
                val effortLabel = extractEffort(activeOpt.displayName)
                val brandIcon = modelBrandIcon(family)

                menu.add(
                    menuRow(
                        icon = brandIcon,
                        title = family,
                        dimSuffix = effortLabel.ifEmpty { null },
                        selected = isSelectedFamily,
                        trailing = if (options.size > 1) "›" else null
                    ) {
                        menu.isVisible = false
                        if (options.size == 1) {
                            applySelectedModel(options.first())
                        } else {
                            showEffortSubmenu(family, options)
                        }
                    }
                )
            }
        }

        menu.add(thinDivider())
        menu.add(
            menuRow(
                icon = GaugeIcon(subtleText),
                title = "View Usage",
                dimSuffix = null,
                selected = false,
                trailing = "›"
            ) {
                menu.isVisible = false
                showUsagePopup()
            }
        )

        showAbove(menu, modelPill)
    }

    private fun showEffortSubmenu(family: String, options: List<AgyModelOption>) {
        val menu = roundedPopup()
        val isOrchestrator = family.equals("Orchestrator", ignoreCase = true)
        menu.add(headerItem(if (isOrchestrator) "Orchestrator — Planner Model" else "$family — Reasoning Effort"))
        for (opt in options) {
            val rawLabel = extractEffort(opt.displayName).ifEmpty { opt.displayName }
            val displayTitle = if (isOrchestrator) {
                if (rawLabel.contains("Claude", true) || rawLabel.contains("Gemini", true)) rawLabel else "Gemini $rawLabel"
            } else {
                rawLabel
            }
            val itemIcon = if (isOrchestrator) {
                if (rawLabel.contains("Claude", true)) ClaudeStarburstIcon() else GeminiSparkleIcon()
            } else {
                modelBrandIcon(family)
            }
            menu.add(
                menuRow(
                    icon = itemIcon,
                    title = displayTitle,
                    dimSuffix = null,
                    selected = opt.id == selectedModelId,
                    trailing = null
                ) {
                    applySelectedModel(opt)
                    menu.isVisible = false
                }
            )
        }
        showAbove(menu, modelPill)
    }

    private fun showUsagePopup() {
        val loadingPopup = roundedPopup()
        loadingPopup.add(buildContextWindowSection())
        loadingPopup.add(thinDivider())
        loadingPopup.add(headerItem("Usage (loading…)"))
        showAboveRightAligned(loadingPopup, quotaRing)

        onLoadUsage { quotas ->
            SwingUtilities.invokeLater {
                loadingPopup.isVisible = false
                val popup = roundedPopup()
                popup.add(buildContextWindowSection())
                popup.add(thinDivider())
                popup.add(headerItem("Usage"))
                if (quotas.isEmpty()) {
                    popup.add(headerItem("No quota data returned by agy usage"))
                } else {
                    quotas.firstOrNull()?.let { setQuotaPercent(it.percentRemaining) }
                    val grouped = LinkedHashMap<String, MutableList<AgyUsageQuota>>()
                    for (q in quotas) {
                        grouped.getOrPut(q.group) { ArrayList() }.add(q)
                    }
                    grouped.entries.forEachIndexed { idx, (groupName, rows) ->
                        if (idx > 0) popup.add(Box.createVerticalStrut(4))
                        popup.add(leftAlignedHeader(groupName, bold = true))
                        for (q in rows) {
                            popup.add(buildUsageRow(q))
                        }
                    }
                }
                showAboveRightAligned(popup, quotaRing)
            }
        }
    }

    private fun buildContextWindowSection(): JComponent {
        val u = contextUsage
        val maxTokens = contextWindowLimit.coerceAtLeast(1L)
        val inputUsed = (u?.inputTokens ?: 0L) + (u?.cacheReadTokens ?: 0L)
        val outputUsed = u?.outputTokens ?: 0L
        val used = (inputUsed + outputUsed).takeIf { it > 0L } ?: (u?.totalTokens ?: 0L)
        val free = (maxTokens - used).coerceAtLeast(0L)
        val pct = ((used * 100L) / maxTokens).toInt().coerceIn(0, 100)
        val fillColor = when {
            pct >= 90 -> Color(0xE5534B)
            pct >= 70 -> Color(0xE5B53F)
            else -> Color(0x8B949E)
        }

        return JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
            border = JBUI.Borders.empty(0, 0, 4, 0)

            add(leftAlignedHeader("Context Window", bold = false))

            val summaryRow = JPanel(BorderLayout(8, 0)).apply {
                isOpaque = false
                border = JBUI.Borders.empty(0, 14, 4, 14)
                add(JBLabel("$pct% used").apply {
                    font = UIUtil.getLabelFont().deriveFont(Font.BOLD, 11.5f)
                    foreground = mainText
                }, BorderLayout.WEST)
                add(JBLabel("${formatTokens(used)} of ${formatTokens(maxTokens)} tokens").apply {
                    font = UIUtil.getLabelFont().deriveFont(11f)
                    foreground = subtleText
                }, BorderLayout.EAST)
            }
            add(summaryRow)

            val bar = object : JComponent() {
                init {
                    preferredSize = Dimension(248, 10)
                    maximumSize = Dimension(Int.MAX_VALUE, 10)
                    border = JBUI.Borders.empty(2, 14, 2, 14)
                }
                override fun paintComponent(g: Graphics) {
                    val g2 = g.create() as Graphics2D
                    try {
                        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                        val x = 14f
                        val w = (width - 28).coerceAtLeast(1).toFloat()
                        val h = 5f
                        val y = (height - h) / 2f
                        g2.color = JBColor(Color(0xD0D7DE), Color(0x2F323A))
                        g2.fill(RoundRectangle2D.Float(x, y, w, h, h, h))
                        if (used > 0L) {
                            val usedW = (w * (used.toFloat() / maxTokens.toFloat())).coerceIn(h, w)
                            g2.color = fillColor
                            g2.fill(RoundRectangle2D.Float(x, y, usedW, h, h, h))
                        }
                    } finally {
                        g2.dispose()
                    }
                }
            }
            add(bar)

            add(contextLegendRow("●", Color(0x9BA1AA), "Input & cache", formatTokens(inputUsed)))
            add(contextLegendRow("●", Color(0x6E7681), "Output", formatTokens(outputUsed)))
            add(contextLegendRow("○", subtleText, "Free", formatTokens(free)))
        }
    }

    private fun contextLegendRow(dot: String, dotColor: Color, label: String, value: String): JComponent =
        JPanel(BorderLayout(6, 0)).apply {
            isOpaque = false
            border = JBUI.Borders.empty(1, 14, 1, 14)
            val left = JPanel(FlowLayout(FlowLayout.LEFT, 5, 0)).apply {
                isOpaque = false
                add(JBLabel(dot).apply {
                    font = UIUtil.getLabelFont().deriveFont(10f)
                    foreground = dotColor
                })
                add(JBLabel(label).apply {
                    font = UIUtil.getLabelFont().deriveFont(11f)
                    foreground = mainText
                })
            }
            add(left, BorderLayout.WEST)
            add(JBLabel(value).apply {
                font = UIUtil.getLabelFont().deriveFont(11f)
                foreground = subtleText
            }, BorderLayout.EAST)
        }

    private fun formatTokens(tokens: Long): String = when {
        tokens >= 1_000_000L -> "${"%.1f".format(tokens / 1_000_000.0)}M"
        tokens >= 1_000L -> {
            val k = tokens / 1_000.0
            if (k >= 100.0 || k % 1.0 == 0.0) "${k.toInt()}K" else "${"%.1f".format(k)}K"
        }
        else -> "$tokens"
    }

    private fun buildUsageRow(q: AgyUsageQuota): JComponent {
        val shortWindow = when {
            q.window.contains("Weekly", ignoreCase = true) -> "Weekly limit"
            q.window.contains("Five Hour", ignoreCase = true) || q.window.contains("5h", ignoreCase = true) -> "5h limit"
            else -> q.window.replace("Remaining", "").trim()
        }
        val resetText = formatResetCountdown(q.resetIso)
        return JPanel(BorderLayout(12, 0)).apply {
            isOpaque = false
            border = JBUI.Borders.empty(4, 14, 5, 14)
            preferredSize = Dimension(248, if (resetText != null) 38 else 24)

            val left = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                isOpaque = false
                add(JBLabel(shortWindow).apply {
                    font = UIUtil.getLabelFont().deriveFont(11.5f)
                    foreground = subtleText
                })
                if (resetText != null) {
                    add(JBLabel(resetText).apply {
                        font = UIUtil.getLabelFont().deriveFont(11f)
                        foreground = JBColor(Color(0x8B949E), Color(0x6E7681))
                    })
                }
            }
            add(left, BorderLayout.CENTER)

            val right = JPanel(FlowLayout(FlowLayout.RIGHT, 7, 0)).apply {
                isOpaque = false
                add(JBLabel("${q.percentRemaining}% left").apply {
                    font = UIUtil.getLabelFont().deriveFont(11.5f)
                    foreground = subtleText
                })
                add(JBLabel(GreenQuotaRingIcon(q.percentRemaining)))
            }
            add(right, BorderLayout.EAST)
        }
    }

    private fun formatResetCountdown(resetIso: String): String? {
        if (resetIso.isBlank()) return null
        return runCatching {
            val target = java.time.Instant.parse(resetIso)
            val now = java.time.Instant.now()
            val secs = java.time.Duration.between(now, target).seconds
            if (secs <= 0L) return null
            val days = secs / 86400L
            val hours = (secs % 86400L) / 3600L
            val mins = (secs % 3600L) / 60L
            when {
                days > 0L -> "Resets in ${days}d ${hours}h"
                hours > 0L -> "Resets in ${hours}h ${mins}m"
                else -> "Resets in ${mins.coerceAtLeast(1L)}m"
            }
        }.getOrNull()
    }

    private fun showAboveRightAligned(menu: JPopupMenu, anchor: Component) {
        val pref = menu.preferredSize
        menu.show(anchor, anchor.width - pref.width, -pref.height - 6)
    }

    private class GreenQuotaRingIcon(private val percent: Int) : Icon {
        override fun getIconWidth(): Int = 16
        override fun getIconHeight(): Int = 16
        override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                val pct = percent.coerceIn(0, 100)
                g2.stroke = BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g2.color = JBColor(Color(0xD0D7DE), Color(0x32363E))
                g2.drawOval(x + 1, y + 1, 13, 13)
                g2.color = when {
                    pct <= 15 -> Color(0xE5534B)
                    pct <= 35 -> Color(0xD29922)
                    else -> Color(0x56C271)
                }
                g2.draw(Arc2D.Float(x + 1f, y + 1f, 13f, 13f, 90f, -360f * (pct / 100f), Arc2D.OPEN))
            } finally {
                g2.dispose()
            }
        }
    }

    private fun showPermissionMenu() {
        val menu = roundedPopup()
        menu.add(headerItem("Local Permissions"))
        for (preset in PermissionPreset.entries) {
            val row = object : JPanel(BorderLayout(8, 1)) {
                private var hovered = false
                init {
                    isOpaque = false
                    border = JBUI.Borders.empty(6, 12, 6, 12)
                    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                    val textCol = JPanel().apply {
                        layout = BoxLayout(this, BoxLayout.Y_AXIS)
                        isOpaque = false
                        add(JBLabel(preset.title).apply {
                            font = UIUtil.getLabelFont().deriveFont(Font.BOLD, 12f)
                            foreground = mainText
                        })
                        add(JBLabel(preset.subtitle).apply {
                            font = UIUtil.getLabelFont().deriveFont(10.5f)
                            foreground = subtleText
                        })
                    }
                    add(ShieldIconLabel(subtleText, preset == PermissionPreset.TURBO), BorderLayout.WEST)
                    add(textCol, BorderLayout.CENTER)
                    if (preset == selectedPermission) {
                        add(JBLabel("✓").apply { foreground = mainText }, BorderLayout.EAST)
                    }
                    addMouseListener(object : MouseAdapter() {
                        override fun mouseEntered(e: MouseEvent) { hovered = true; repaint() }
                        override fun mouseExited(e: MouseEvent) { hovered = false; repaint() }
                        override fun mouseClicked(e: MouseEvent) {
                            selectedPermission = preset
                            permissionPill.repaint()
                            menu.isVisible = false
                        }
                    })
                }

                override fun paintComponent(g: Graphics) {
                    if (hovered) {
                        val g2 = g.create() as Graphics2D
                        try {
                            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                            g2.color = hoverRowBg
                            g2.fill(RoundRectangle2D.Float(4f, 1f, width - 8f, height - 2f, 8f, 8f))
                        } finally {
                            g2.dispose()
                        }
                    }
                    super.paintComponent(g)
                }
            }
            menu.add(row)
        }
        showAbove(menu, permissionPill)
    }

    private fun pasteFromClipboard() {
        val files = AttachmentSupport.readClipboardAttachments()
        if (files.isNotEmpty()) { addAttachments(files); return }
        val text = AttachmentSupport.readClipboardText()
        if (!text.isNullOrBlank()) {
            val cur = promptInput.text
            promptInput.text = if (cur.isBlank()) text else "$cur\n$text"
            promptInput.requestFocusInWindow()
        }
    }

    private fun modelBrandIcon(family: String): Icon? = when {
        family.contains("Claude", ignoreCase = true) -> ClaudeStarburstIcon()
        family.contains("Orchestrator", ignoreCase = true) -> null
        else -> GeminiSparkleIcon()
    }

    private fun roundedPopup(): JPopupMenu = object : JPopupMenu() {
        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                val rr = RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, 14f, 14f)
                g2.color = popupBg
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
        border = JBUI.Borders.empty(6, 2, 6, 2)
    }

    private fun thinDivider(): JComponent = object : JComponent() {
        init {
            preferredSize = Dimension(240, 9)
            maximumSize = Dimension(Int.MAX_VALUE, 9)
        }
        override fun paintComponent(g: Graphics) {
            g.color = dividerColor
            g.drawLine(10, height / 2, width - 10, height / 2)
        }
    }

    private fun headerItem(text: String): JComponent = leftAlignedHeader(text, bold = false)

    private fun leftAlignedHeader(text: String, bold: Boolean): JComponent = JPanel(BorderLayout()).apply {
        isOpaque = false
        border = JBUI.Borders.empty(if (bold) 5 else 4, 14, if (bold) 3 else 4, 14)
        add(JBLabel(text).apply {
            font = UIUtil.getLabelFont().deriveFont(if (bold) Font.BOLD else Font.PLAIN, if (bold) 12f else 11.5f)
            foreground = if (bold) mainText else subtleText
        }, BorderLayout.WEST)
    }

    private fun menuRow(
        icon: Icon?,
        title: String,
        dimSuffix: String?,
        selected: Boolean,
        trailing: String?,
        onClick: () -> Unit
    ): JComponent = object : JPanel(BorderLayout(8, 0)) {
        private var hovered = false
        init {
            isOpaque = false
            border = JBUI.Borders.empty(6, 12, 6, 12)
            preferredSize = Dimension(250, 30)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)

            val left = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0)).apply {
                isOpaque = false
                if (icon != null) {
                    add(JBLabel(icon))
                } else {
                    add(Box.createHorizontalStrut(14))
                }
                add(JBLabel(title).apply {
                    font = UIUtil.getLabelFont().deriveFont(12f)
                    foreground = mainText
                })
                if (!dimSuffix.isNullOrBlank()) {
                    add(JBLabel(dimSuffix).apply {
                        font = UIUtil.getLabelFont().deriveFont(11.5f)
                        foreground = subtleText
                    })
                }
            }
            add(left, BorderLayout.CENTER)

            val rightText = when {
                selected -> "✓"
                trailing != null -> trailing
                else -> ""
            }
            if (rightText.isNotEmpty()) {
                add(JBLabel(rightText).apply {
                    font = UIUtil.getLabelFont().deriveFont(if (selected) 12f else 13f)
                    foreground = if (selected) mainText else subtleText
                }, BorderLayout.EAST)
            }

            addMouseListener(object : MouseAdapter() {
                override fun mouseEntered(e: MouseEvent) { hovered = true; repaint() }
                override fun mouseExited(e: MouseEvent) { hovered = false; repaint() }
                override fun mouseClicked(e: MouseEvent) { onClick() }
            })
        }

        override fun paintComponent(g: Graphics) {
            if (hovered) {
                val g2 = g.create() as Graphics2D
                try {
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                    g2.color = hoverRowBg
                    g2.fill(RoundRectangle2D.Float(4f, 1f, width - 8f, height - 2f, 8f, 8f))
                } finally {
                    g2.dispose()
                }
            }
            super.paintComponent(g)
        }
    }

    private fun showAbove(menu: JPopupMenu, anchor: Component) {
        val h = menu.preferredSize.height
        menu.show(anchor, 0, -h - 6)
    }

    // --- Custom composer pills & vector icons ---

    private inner class ModelPillButton : JButton() {
        private var hovered = false
        init {
            isOpaque = false
            isContentAreaFilled = false
            isBorderPainted = false
            isFocusPainted = false
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            border = JBUI.Borders.empty(3, 6, 3, 6)
            addMouseListener(object : MouseAdapter() {
                override fun mouseEntered(e: MouseEvent) { hovered = true; repaint() }
                override fun mouseExited(e: MouseEvent) { hovered = false; repaint() }
            })
        }

        override fun getPreferredSize(): Dimension {
            val fm = getFontMetrics(UIUtil.getLabelFont().deriveFont(11.5f))
            val suffix = if (selectedEffortText.isNotEmpty()) " $selectedEffortText" else ""
            val icon = modelBrandIcon(selectedFamily)
            val lead = if (icon != null) 21 else 6
            val w = lead + fm.stringWidth(selectedFamily) + fm.stringWidth(suffix) + 18
            return Dimension(w, 24)
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
                if (hovered) {
                    g2.color = hoverRowBg
                    g2.fill(RoundRectangle2D.Float(0f, 0f, width.toFloat(), height.toFloat(), 10f, 10f))
                }
                val icon = modelBrandIcon(selectedFamily)
                if (icon != null) {
                    icon.paintIcon(this, g2, 4, (height - icon.iconHeight) / 2)
                }

                val f = UIUtil.getLabelFont().deriveFont(11.5f)
                g2.font = f
                val fm = g2.fontMetrics
                val baseY = (height + fm.ascent - fm.descent) / 2
                var x = if (icon != null) 21 else 6
                g2.color = mainText
                g2.drawString(selectedFamily, x, baseY)
                x += fm.stringWidth(selectedFamily)
                if (selectedEffortText.isNotEmpty()) {
                    g2.color = subtleText
                    g2.drawString(" $selectedEffortText", x, baseY)
                    x += fm.stringWidth(" $selectedEffortText")
                }
                // Down chevron
                g2.color = subtleText
                g2.stroke = BasicStroke(1.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                val cx = x + 7
                val cy = height / 2 - 1
                g2.drawLine(cx - 3, cy, cx, cy + 3)
                g2.drawLine(cx, cy + 3, cx + 3, cy)
            } finally {
                g2.dispose()
            }
        }
    }

    private inner class ShieldPillButton : JButton() {
        private var hovered = false
        init {
            isOpaque = false
            isContentAreaFilled = false
            isBorderPainted = false
            isFocusPainted = false
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addMouseListener(object : MouseAdapter() {
                override fun mouseEntered(e: MouseEvent) { hovered = true; repaint() }
                override fun mouseExited(e: MouseEvent) { hovered = false; repaint() }
            })
        }

        override fun getPreferredSize(): Dimension {
            val fm = getFontMetrics(UIUtil.getLabelFont().deriveFont(11.5f))
            return Dimension(18 + fm.stringWidth(selectedPermission.shortLabel) + 18, 24)
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
                if (hovered) {
                    g2.color = hoverRowBg
                    g2.fill(RoundRectangle2D.Float(0f, 0f, width.toFloat(), height.toFloat(), 10f, 10f))
                }
                ShieldIcon(subtleText, selectedPermission == PermissionPreset.TURBO)
                    .paintIcon(this, g2, 4, (height - 13) / 2)
                g2.font = UIUtil.getLabelFont().deriveFont(11.5f)
                val fm = g2.fontMetrics
                g2.color = subtleText
                val label = selectedPermission.shortLabel
                val baseY = (height + fm.ascent - fm.descent) / 2
                g2.drawString(label, 20, baseY)
                val cx = 20 + fm.stringWidth(label) + 7
                val cy = height / 2 - 1
                g2.stroke = BasicStroke(1.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g2.drawLine(cx - 3, cy, cx, cy + 3)
                g2.drawLine(cx, cy + 3, cx + 3, cy)
            } finally {
                g2.dispose()
            }
        }
    }

    private inner class QuotaRingButton : JButton() {
        init {
            preferredSize = Dimension(22, 22)
            isOpaque = false
            isContentAreaFilled = false
            isBorderPainted = false
            isFocusPainted = false
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                val pct = getContextUsedPercent()
                g2.stroke = BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g2.color = JBColor(Color(0xD0D7DE), Color(0x363A42))
                g2.drawOval(4, 4, 14, 14)
                val ringColor = when {
                    pct >= 90 -> Color(0xE5534B)
                    pct >= 70 -> Color(0xE5B53F)
                    pct > 0 -> subtleText
                    else -> JBColor(Color(0xD0D7DE), Color(0x363A42))
                }
                if (pct > 0) {
                    val arc = Arc2D.Float(4f, 4f, 14f, 14f, 90f, -360f * (pct / 100f), Arc2D.OPEN)
                    g2.color = ringColor
                    g2.draw(arc)
                }
            } finally {
                g2.dispose()
            }
        }
    }

    private class GeminiSparkleIcon : Icon {
        override fun getIconWidth(): Int = 14
        override fun getIconHeight(): Int = 14
        override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                val cx = x + 7f
                val cy = y + 7f
                val path = Path2D.Float().apply {
                    moveTo(cx, y + 0.5f)
                    quadTo(cx + 1.1f, cy - 1.1f, x + 13.5f, cy)
                    quadTo(cx + 1.1f, cy + 1.1f, cx, y + 13.5f)
                    quadTo(cx - 1.1f, cy + 1.1f, x + 0.5f, cy)
                    quadTo(cx - 1.1f, cy - 1.1f, cx, y + 0.5f)
                    closePath()
                }
                g2.clip(path)
                g2.color = Color(0x4285F4)
                g2.fill(path)

                val lobes = arrayOf(
                    Triple(cx, y + 1f, Color(0xEA4335)),
                    Triple(x + 1f, cy, Color(0xFBBC04)),
                    Triple(cx, y + 13f, Color(0x34A853)),
                    Triple(x + 13f, cy, Color(0x4285F4))
                )
                for ((lx, ly, color) in lobes) {
                    val transparent = Color(color.red, color.green, color.blue, 0)
                    g2.paint = RadialGradientPaint(
                        lx, ly, 8.5f,
                        floatArrayOf(0f, 1f),
                        arrayOf(color, transparent)
                    )
                    g2.fill(path)
                }
            } finally {
                g2.dispose()
            }
        }
    }

    private class ClaudeStarburstIcon : Icon {
        override fun getIconWidth(): Int = 14
        override fun getIconHeight(): Int = 14
        override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = Color(0xE07A5F)
                g2.stroke = BasicStroke(1.35f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                val cx = x + 7.0
                val cy = y + 7.0
                for (i in 0 until 8) {
                    val angle = i * Math.PI / 4.0
                    val x2 = cx + Math.cos(angle) * 5.2
                    val y2 = cy + Math.sin(angle) * 5.2
                    g2.drawLine(cx.toInt(), cy.toInt(), x2.toInt(), y2.toInt())
                }
            } finally {
                g2.dispose()
            }
        }
    }

    private class ShieldIcon(private val color: Color, private val alert: Boolean) : Icon {
        override fun getIconWidth(): Int = 13
        override fun getIconHeight(): Int = 13
        override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = color
                g2.stroke = BasicStroke(1.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                val path = Path2D.Float().apply {
                    moveTo(x + 6.5f, y + 1f)
                    lineTo(x + 11.5f, y + 3f)
                    lineTo(x + 11f, y + 7.2f)
                    quadTo(x + 9.5f, y + 10.6f, x + 6.5f, y + 12f)
                    quadTo(x + 3.5f, y + 10.6f, x + 2f, y + 7.2f)
                    lineTo(x + 1.5f, y + 3f)
                    closePath()
                }
                g2.draw(path)
                if (alert) {
                    g2.drawLine(x + 6, y + 4, x + 6, y + 7)
                    g2.fillOval(x + 6, y + 9, 1, 1)
                }
            } finally {
                g2.dispose()
            }
        }
    }

    private class ShieldIconLabel(color: Color, alert: Boolean) : JBLabel(ShieldIcon(color, alert))

    private class PaperclipIcon(private val color: Color) : Icon {
        override fun getIconWidth(): Int = 14
        override fun getIconHeight(): Int = 14
        override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = color
                g2.stroke = BasicStroke(1.25f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                val path = Path2D.Float().apply {
                    moveTo(x + 9.5f, y + 4.5f)
                    lineTo(x + 5f, y + 9f)
                    curveTo(x + 3.5f, y + 10.5f, x + 6f, y + 13f, x + 7.5f, y + 11.5f)
                    lineTo(x + 11.5f, y + 7.5f)
                    curveTo(x + 13.5f, y + 5.5f, x + 10.5f, y + 2.5f, x + 8.5f, y + 4.5f)
                    lineTo(x + 4.5f, y + 8.5f)
                }
                g2.draw(path)
            } finally {
                g2.dispose()
            }
        }
    }

    private class GaugeIcon(private val color: Color) : Icon {
        override fun getIconWidth(): Int = 14
        override fun getIconHeight(): Int = 14
        override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = color
                g2.stroke = BasicStroke(1.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g2.draw(Arc2D.Float(x + 1.5f, y + 2f, 11f, 11f, 210f, -240f, Arc2D.OPEN))
                g2.drawLine(x + 7, y + 8, x + 10, y + 5)
            } finally {
                g2.dispose()
            }
        }
    }

    private class GhostIconButton(text: String, tooltip: String) : JButton(text) {
        private var hovered = false
        init {
            toolTipText = tooltip
            isOpaque = false
            isContentAreaFilled = false
            isBorderPainted = false
            isFocusPainted = false
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            foreground = UIUtil.getContextHelpForeground()
            preferredSize = Dimension(26, 26)
            margin = JBUI.emptyInsets()
            addMouseListener(object : MouseAdapter() {
                override fun mouseEntered(e: MouseEvent) { hovered = true; repaint() }
                override fun mouseExited(e: MouseEvent) { hovered = false; repaint() }
            })
        }

        override fun paintComponent(g: Graphics) {
            if (hovered) {
                val g2 = g.create() as Graphics2D
                try {
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                    g2.color = JBColor(Color(0, 0, 0, 24), Color(255, 255, 255, 24))
                    g2.fill(Ellipse2D.Float(1f, 1f, width - 2f, height - 2f))
                } finally {
                    g2.dispose()
                }
            }
            super.paintComponent(g)
        }
    }

    private class CircleArrowSendButton(private val fill: Color) : JButton() {
        init {
            preferredSize = Dimension(28, 28)
            minimumSize = preferredSize
            maximumSize = preferredSize
            isOpaque = false
            isContentAreaFilled = false
            isBorderPainted = false
            isFocusPainted = false
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = if (isEnabled) fill else JBColor(Color(0x9CA3AF), Color(0x454950))
                g2.fill(Ellipse2D.Float(0f, 0f, width.toFloat(), height.toFloat()))
                g2.color = Color.WHITE
                g2.stroke = BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                val cx = width / 2
                val cy = height / 2
                g2.drawLine(cx - 5, cy, cx + 5, cy)
                g2.drawLine(cx + 1, cy - 4, cx + 5, cy)
                g2.drawLine(cx + 1, cy + 4, cx + 5, cy)
            } finally {
                g2.dispose()
            }
        }
    }
}
