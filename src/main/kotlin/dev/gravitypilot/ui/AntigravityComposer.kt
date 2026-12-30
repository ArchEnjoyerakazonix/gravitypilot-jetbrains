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
import java.awt.RenderingHints
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Ellipse2D
import java.awt.geom.RoundRectangle2D
import java.io.File
import javax.imageio.ImageIO
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JMenu
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JProgressBar
import javax.swing.JSeparator
import javax.swing.SwingUtilities
import javax.swing.UIManager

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
 * - Thumbnail strip with overlaid circular × buttons for attached images/files/folders.
 * - Borderless transparent prompt input with placeholder `Ask anything, @ to mention, / for actions`.
 * - Ghost flat bottom toolbar: `+` Add Context popup | Model selector (real `agy models` + `agy usage`) | Permission shield pill | circular blue `→` send button.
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
    private var selectedModelLabel: String = "Default Model"
    private var selectedPermission: PermissionPreset = PermissionPreset.REVIEW

    private val cardBg = JBColor(Color(0xFFFFFF), Color(0x18191C))
    private val cardBorder = JBColor(Color(0xD0D7DE), Color(0x32353B))
    private val subtleText = JBColor(Color(0x656D76), Color(0x8B949E))
    private val mainText = JBColor(Color(0x1F2328), Color(0xE6EDF3))
    private val popupBg = JBColor(Color(0xFFFFFF), Color(0x202226))
    private val accentBlue = Color(0x1D9BF0)

    private val attachmentsStrip = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4)).apply {
        isOpaque = false
        border = JBUI.Borders.empty(6, 8, 0, 8)
        isVisible = false
    }

    val promptInput = JBTextArea(2, 12).apply {
        lineWrap = true
        wrapStyleWord = true
        isOpaque = false
        border = JBUI.Borders.empty(8, 12, 4, 12)
        foreground = mainText
        caretColor = mainText
        emptyText.text = "Ask anything, @ to mention, / for actions"
    }

    private val plusButton = GhostIconButton("+", tooltip = "Add Context").apply {
        font = font.deriveFont(Font.PLAIN, 16f)
        addActionListener { showAddContextMenu() }
    }

    private val modelPill = GhostPillButton("✦ $selectedModelLabel ⌄", tooltip = "Select model (agy models)").apply {
        addActionListener { showModelMenu() }
    }

    private val permissionPill = GhostPillButton("🛡 ${selectedPermission.shortLabel} ⌄", tooltip = "Local Permissions").apply {
        addActionListener { showPermissionMenu() }
    }

    private val sendCircleButton = CircleArrowSendButton(accentBlue).apply {
        toolTipText = "Send (Ctrl+Enter)"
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
                if (e.keyCode == KeyEvent.VK_ENTER && (e.isControlDown || e.isMetaDown)) {
                    e.consume()
                    triggerSend()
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

    fun setModels(models: List<AgyModelOption>) {
        availableModels = models
        if (selectedModelId.isEmpty() && models.isNotEmpty()) {
            val preferred = models.firstOrNull { it.id.contains("helium-medium", ignoreCase = true) }
                ?: models.first()
            selectedModelId = preferred.id
            selectedModelLabel = preferred.displayName
            modelPill.text = "✦ $selectedModelLabel ⌄"
        }
    }

    fun addAttachments(items: List<AttachmentItem>) {
        val existing = pendingAttachments.map { it.file.absolutePath }.toMutableSet()
        for (item in items) {
            if (existing.add(item.file.absolutePath)) {
                pendingAttachments.add(item)
            }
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
            if (item.isImage) {
                attachmentsStrip.add(buildImageThumbnailChip(item))
            } else {
                attachmentsStrip.add(buildFilePillChip(item))
            }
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
            private val sizePx = 46
            init {
                preferredSize = Dimension(sizePx, sizePx)
                minimumSize = preferredSize
                maximumSize = preferredSize
                toolTipText = "${item.displayName} (${item.sizeLabel}) — click × to remove"
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                addMouseListener(object : MouseAdapter() {
                    override fun mouseClicked(e: MouseEvent) {
                        // Top-right corner removes attachment
                        if (e.x >= width - 18 && e.y <= 18) {
                            removeAttachment(item)
                        }
                    }
                })
            }

            override fun paintComponent(g: Graphics) {
                val g2 = g.create() as Graphics2D
                try {
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                    val clip = RoundRectangle2D.Float(1f, 3f, 42f, 42f, 8f, 8f)
                    g2.clip(clip)
                    if (thumbImage != null) {
                        g2.drawImage(thumbImage, 1, 3, 42, 42, null)
                    } else {
                        g2.color = Color(0x2F3238)
                        g2.fill(clip)
                    }
                    g2.clip = null
                    g2.color = cardBorder
                    g2.draw(clip)

                    // Circular × badge in top-right corner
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
        val pill = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
            isOpaque = true
            background = JBColor(Color(0xEBEEF2), Color(0x262930))
            border = BorderFactory.createLineBorder(cardBorder, 1, true)
            add(JBLabel("$icon ${item.displayName}").apply {
                font = font.deriveFont(11f)
                foreground = mainText
            })
            val removeLbl = JBLabel("×").apply {
                font = font.deriveFont(Font.BOLD, 11f)
                foreground = subtleText
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                addMouseListener(object : MouseAdapter() {
                    override fun mouseClicked(e: MouseEvent) {
                        removeAttachment(item)
                    }
                })
            }
            add(removeLbl)
        }
        return pill
    }

    private fun removeAttachment(item: AttachmentItem) {
        pendingAttachments.removeAll { it.file.absolutePath == item.file.absolutePath }
        rebuildAttachmentStrip()
    }

    private fun showAddContextMenu() {
        val menu = styledPopup()
        menu.add(headerItem("Add Context"))
        menu.add(styledItem("Files", AllIcons.Actions.Attach) { onOpenFiles() })
        menu.add(styledItem("Folder", AllIcons.Nodes.Folder) { onOpenFolder() })
        menu.add(styledItem("Paste from Clipboard", AllIcons.Actions.MenuPaste) { pasteFromClipboard() })

        val mentions = JMenu("Mentions").apply {
            icon = null
            foreground = mainText
            background = popupBg
            isOpaque = true
            for (toggle in ContextToggle.entries) {
                val activeMark = if (isContextEnabled(toggle)) "✓ " else "   "
                add(styledItem("$activeMark${toggle.mention} — ${toggle.label}", null) {
                    onToggleContext(toggle)
                    promptInput.requestFocusInWindow()
                })
            }
        }
        menu.add(mentions)

        val actions = JMenu("Actions").apply {
            foreground = mainText
            background = popupBg
            isOpaque = true
            add(styledItem("Explain active code", AllIcons.Actions.QuickfixBulb) {
                onQuickAction("Explain the active code clearly and concisely.", null)
            })
            add(styledItem("Fix IDE problems", AllIcons.Actions.Lightning) {
                onQuickAction("Fix the current IDE errors/warnings.", ContextToggle.PROBLEMS)
            })
            add(styledItem("Review Git diff", AllIcons.Actions.Diff) {
                onQuickAction("Review my current Git diff for bugs and edge cases.", ContextToggle.GIT)
            })
            add(styledItem("Write unit tests", AllIcons.Nodes.Test) {
                onQuickAction("Write focused unit tests for the active code.", null)
            })
        }
        menu.add(actions)

        showAbove(menu, plusButton)
    }

    private fun showModelMenu() {
        val menu = styledPopup()
        val headerRow = JPanel(BorderLayout(8, 0)).apply {
            isOpaque = false
            border = JBUI.Borders.empty(4, 10, 4, 8)
            add(JBLabel("Model").apply {
                font = font.deriveFont(11f)
                foreground = subtleText
            }, BorderLayout.WEST)
            val refreshLbl = JBLabel("↻").apply {
                font = font.deriveFont(13f)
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
            }
            add(refreshLbl, BorderLayout.EAST)
        }
        menu.add(headerRow)

        if (availableModels.isEmpty()) {
            menu.add(styledItem("Load models from agy…", null) {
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
                if (options.size == 1) {
                    val opt = options.first()
                    val mark = if (opt.id == selectedModelId) "✓ " else ""
                    menu.add(styledItem("$mark✦ ${opt.displayName}", null) {
                        selectedModelId = opt.id
                        selectedModelLabel = opt.displayName
                        modelPill.text = "✦ $selectedModelLabel ⌄"
                    })
                } else {
                    val sub = JMenu("✦ $family").apply {
                        foreground = mainText
                        background = popupBg
                        isOpaque = true
                        for (opt in options) {
                            val mark = if (opt.id == selectedModelId) "✓ " else ""
                            add(styledItem("$mark${opt.displayName}", null) {
                                selectedModelId = opt.id
                                selectedModelLabel = opt.displayName
                                modelPill.text = "✦ $selectedModelLabel ⌄"
                            })
                        }
                    }
                    menu.add(sub)
                }
            }
        }

        menu.add(JSeparator())
        menu.add(styledItem("View Usage", AllIcons.General.InspectionsOK) {
            showUsagePopup()
        })

        showAbove(menu, modelPill)
    }

    private fun showUsagePopup() {
        val loadingPopup = styledPopup()
        loadingPopup.add(headerItem("Usage Quota (loading…)"))
        showAbove(loadingPopup, modelPill)

        onLoadUsage { quotas ->
            SwingUtilities.invokeLater {
                loadingPopup.isVisible = false
                val popup = styledPopup()
                popup.add(headerItem("Account Usage Quota"))
                if (quotas.isEmpty()) {
                    popup.add(headerItem("No quota data returned by agy usage"))
                } else {
                    for (q in quotas) {
                        val row = JPanel(BorderLayout(6, 2)).apply {
                            isOpaque = false
                            border = JBUI.Borders.empty(4, 10, 4, 10)
                            add(JBLabel("${q.group} · ${q.window}").apply {
                                font = font.deriveFont(11f)
                                foreground = mainText
                            }, BorderLayout.NORTH)
                            val bar = JProgressBar(0, 100).apply {
                                value = q.percentRemaining.coerceIn(0, 100)
                                isStringPainted = true
                                string = "${q.percentRemaining}% left"
                                preferredSize = Dimension(220, 16)
                            }
                            add(bar, BorderLayout.CENTER)
                        }
                        popup.add(row)
                    }
                }
                showAbove(popup, modelPill)
            }
        }
    }

    private fun showPermissionMenu() {
        val menu = styledPopup()
        menu.add(headerItem("Local Permissions"))
        for (preset in PermissionPreset.entries) {
            val item = JPanel(BorderLayout(8, 1)).apply {
                isOpaque = true
                background = popupBg
                border = JBUI.Borders.empty(6, 10, 6, 10)
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)

                val textCol = JPanel().apply {
                    layout = BoxLayout(this, BoxLayout.Y_AXIS)
                    isOpaque = false
                    add(JBLabel(preset.title).apply {
                        font = font.deriveFont(Font.BOLD, 12f)
                        foreground = mainText
                    })
                    add(JBLabel(preset.subtitle).apply {
                        font = font.deriveFont(10.5f)
                        foreground = subtleText
                    })
                }
                add(textCol, BorderLayout.CENTER)
                if (preset == selectedPermission) {
                    add(JBLabel("✓").apply { foreground = accentBlue }, BorderLayout.EAST)
                }
                addMouseListener(object : MouseAdapter() {
                    override fun mouseEntered(e: MouseEvent) {
                        background = JBColor(Color(0xEAECEF), Color(0x2D3138))
                    }
                    override fun mouseExited(e: MouseEvent) {
                        background = popupBg
                    }
                    override fun mouseClicked(e: MouseEvent) {
                        selectedPermission = preset
                        permissionPill.text = "🛡 ${preset.shortLabel} ⌄"
                        menu.isVisible = false
                    }
                })
            }
            menu.add(item)
        }
        showAbove(menu, permissionPill)
    }

    private fun pasteFromClipboard() {
        val files = AttachmentSupport.readClipboardAttachments()
        if (files.isNotEmpty()) {
            addAttachments(files)
            return
        }
        val text = AttachmentSupport.readClipboardText()
        if (!text.isNullOrBlank()) {
            val cur = promptInput.text
            promptInput.text = if (cur.isBlank()) text else "$cur\n$text"
            promptInput.requestFocusInWindow()
        }
    }

    private fun styledPopup(): JPopupMenu = JPopupMenu().apply {
        background = popupBg
        border = BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(cardBorder, 1, true),
            JBUI.Borders.empty(4, 0)
        )
    }

    private fun headerItem(text: String): JComponent = JBLabel(text).apply {
        font = font.deriveFont(11f)
        foreground = subtleText
        border = JBUI.Borders.empty(4, 10, 4, 10)
    }

    private fun styledItem(text: String, icon: javax.swing.Icon?, action: () -> Unit): JMenuItem =
        JMenuItem(text, icon).apply {
            foreground = mainText
            background = popupBg
            isOpaque = true
            border = JBUI.Borders.empty(5, 10, 5, 12)
            addActionListener { action() }
        }

    private fun showAbove(menu: JPopupMenu, anchor: Component) {
        val h = menu.preferredSize.height
        menu.show(anchor, 0, -h - 4)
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

    private class GhostPillButton(text: String, tooltip: String) : JButton(text) {
        private var hovered = false
        init {
            toolTipText = tooltip
            isOpaque = false
            isContentAreaFilled = false
            isBorderPainted = false
            isFocusPainted = false
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            font = UIUtil.getLabelFont().deriveFont(11.5f)
            foreground = JBColor(Color(0x424A53), Color(0xB1BAC4))
            border = JBUI.Borders.empty(3, 6, 3, 6)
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
                    g2.color = JBColor(Color(0, 0, 0, 20), Color(255, 255, 255, 20))
                    g2.fill(RoundRectangle2D.Float(0f, 0f, width.toFloat(), height.toFloat(), 10f, 10f))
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
