package dev.gravitypilot.ui

import com.intellij.ide.BrowserUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.gravitypilot.checkpoint.ChangedFileEntry
import dev.gravitypilot.checkpoint.CheckpointService
import dev.gravitypilot.checkpoint.LineDiff
import dev.gravitypilot.context.ContextOptions
import dev.gravitypilot.context.IdeContextCollector
import dev.gravitypilot.platform.CompatServices
import dev.gravitypilot.platform.CrossPlatformProcess
import dev.gravitypilot.protocol.AgyStreamEvent
import dev.gravitypilot.service.AgyHubService
import dev.gravitypilot.service.AgySessionListener
import dev.gravitypilot.service.AgyStreamSessionService
import dev.gravitypilot.service.ChatMessageRecord
import dev.gravitypilot.service.CliHealth
import dev.gravitypilot.service.ConversationStore
import dev.gravitypilot.service.SavedConversation
import dev.gravitypilot.settings.GravityPilotConfigurable
import dev.gravitypilot.settings.GravityPilotSettings
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GradientPaint
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.datatransfer.StringSelection
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.RoundRectangle2D
import java.io.File
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.ScrollPaneConstants
import javax.swing.Scrollable
import javax.swing.SwingUtilities
import javax.swing.Timer

class GravityPilotMainPanel(
    private val project: Project,
    private val parentDisposable: Disposable
) : JBPanel<GravityPilotMainPanel>(BorderLayout()), AgySessionListener, Disposable {

    private val sessionService = AgyStreamSessionService.getInstance(project)
    private val checkpointService = CheckpointService.getInstance(project)
    private val hubService = AgyHubService.getInstance(project)
    private val conversationStore = ConversationStore()

    private var currentConversation: SavedConversation = SavedConversation()

    // Single sleek top header with side-by-side Chats Here / All Chats + bigger + New Chat
    private val chatsHereButton = JButton("Chats Here ⌄").apply {
        font = UIUtil.getLabelFont().deriveFont(11.5f)
        margin = JBUI.insets(3, 7)
        toolTipText = "Conversations opened in this GravityPilot panel"
    }
    private val allChatsButton = JButton("All Chats ⌄").apply {
        font = UIUtil.getLabelFont().deriveFont(11.5f)
        margin = JBUI.insets(3, 7)
        toolTipText = "All local agy CLI conversations"
    }
    private val statusLabel = JBLabel("").apply {
        font = UIUtil.getLabelFont().deriveFont(10.5f)
        foreground = UIUtil.getContextHelpForeground()
    }
    private val newChatButton = JButton("+  New Chat").apply {
        font = UIUtil.getLabelFont().deriveFont(Font.BOLD, 12.5f)
        margin = JBUI.insets(4, 10)
        toolTipText = "Start a new chat (keeps current chat in history)"
    }
    private val stopButton = JButton("Stop").apply {
        font = UIUtil.getLabelFont().deriveFont(11.5f)
        margin = JBUI.insets(3, 8)
        isEnabled = false
        isVisible = false
    }
    private val webButton = JButton("↗").apply {
        font = UIUtil.getLabelFont().deriveFont(12f)
        margin = JBUI.insets(3, 6)
        toolTipText = "Open Antigravity Web UI (--hub) in external browser"
    }

    // Onboarding banner (shown only when agy is missing or not signed in)
    private val onboardingBanner = JPanel(BorderLayout(4, 4)).apply {
        border = BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 0, 0, 0, JBColor.border()),
            JBUI.Borders.empty(6, 8)
        )
        background = JBColor(Color(0xFFF8E1), Color(0x3A321F))
        isVisible = false
    }
    private val onboardingLabel = JBLabel("")
    private val onboardingButtons = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
        isOpaque = false
    }

    // Context toggle states (controlled via + → Mentions menu)
    private val enabledContexts = LinkedHashSet<AntigravityComposer.ContextToggle>().apply {
        if (GravityPilotSettings.getInstance().autoAttachActiveSelection) {
            add(AntigravityComposer.ContextToggle.SELECTION)
        }
        add(AntigravityComposer.ContextToggle.NOTEBOOK)
    }

    private val contextPillsRow = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
        isOpaque = false
        border = JBUI.Borders.empty(2, 8, 0, 8)
    }

    // Transcript (Scrollable with tracksViewportWidth=true prevents horizontal clipping)
    private val transcriptContainer = object : JPanel(), Scrollable {
        init {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(8)
            background = UIUtil.getPanelBackground()
        }
        override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
        override fun getScrollableUnitIncrement(visibleRect: Rectangle?, orientation: Int, direction: Int): Int = 16
        override fun getScrollableBlockIncrement(visibleRect: Rectangle?, orientation: Int, direction: Int): Int = 64
        override fun getScrollableTracksViewportWidth(): Boolean = true
        override fun getScrollableTracksViewportHeight(): Boolean = false
    }
    private val transcriptScroll = JBScrollPane(transcriptContainer).apply {
        border = BorderFactory.createEmptyBorder()
        horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        verticalScrollBar.unitIncrement = 16
    }

    private var activeAssistantArea: JBTextArea? = null
    private var activeToolPanel: JPanel? = null
    private val activeToolLabels = LinkedHashMap<Int, JBLabel>()
    private var activeWorkingLabel: WorkingShimmerLabel? = null

    // Changed Files checkpoint bar (Antigravity-style summary card)
    private var lastTurnPrompt: String = ""
    private var currentChangedFiles: List<ChangedFileEntry> = emptyList()
    private var changedFilesExpanded: Boolean = false
    private val changedFilesSummaryLabel = JBLabel("").apply {
        font = UIUtil.getLabelFont().deriveFont(12f)
        foreground = JBColor(Color(0x57606A), Color(0xA6AEB8))
    }
    private val changedFilesAddedLabel = JBLabel("").apply {
        font = UIUtil.getLabelFont().deriveFont(Font.BOLD, 12f)
        foreground = JBColor(Color(0x1A7F37), Color(0x3FB950))
    }
    private val changedFilesRemovedLabel = JBLabel("").apply {
        font = UIUtil.getLabelFont().deriveFont(Font.BOLD, 12f)
        foreground = JBColor(Color(0xCF222E), Color(0xF85149))
    }
    private val changedFilesChevronLabel = JBLabel("›").apply {
        font = UIUtil.getLabelFont().deriveFont(13f)
        foreground = JBColor(Color(0x656D76), Color(0x8B949E))
    }
    private val checkpointBar = object : JPanel(BorderLayout(0, 0)) {
        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                val x = 8f
                val y = 4f
                val w = (width - 16).coerceAtLeast(1).toFloat()
                val h = (height - 6).coerceAtLeast(1).toFloat()
                val rr = java.awt.geom.RoundRectangle2D.Float(x, y, w, h, 14f, 14f)
                g2.color = JBColor(Color(0xF6F8FA), Color(0x16181C))
                g2.fill(rr)
                g2.color = JBColor(Color(0xD0D7DE), Color(0x30333A))
                g2.stroke = BasicStroke(1f)
                g2.draw(rr)
            } finally {
                g2.dispose()
            }
        }
    }.apply {
        isOpaque = false
        border = JBUI.Borders.empty(8, 18, 6, 16)
        isVisible = false
    }
    private val changedFilesList = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
        border = JBUI.Borders.empty(6, 0, 2, 0)
        isVisible = false
    }

    private val composer = AntigravityComposer(
        onSend = { text, attachments, modelId, permission ->
            sendMessage(text, attachments, modelId, permission)
        },
        onOpenFiles = { openAttachmentChooser(folders = false) },
        onOpenFolder = { openAttachmentChooser(folders = true) },
        onToggleContext = { toggle ->
            if (!enabledContexts.add(toggle)) enabledContexts.remove(toggle)
            refreshContextPills()
        },
        isContextEnabled = { toggle -> toggle in enabledContexts },
        onQuickAction = { prompt, extraToggle ->
            if (extraToggle != null) {
                enabledContexts.add(extraToggle)
                refreshContextPills()
            }
            sendMessage(prompt, emptyList(), selectedModel(), selectedPermission())
        },
        onRefreshModels = { onLoaded ->
            ApplicationManager.getApplication().executeOnPooledThread {
                onLoaded(sessionService.listModels())
            }
        },
        onLoadUsage = { onLoaded ->
            ApplicationManager.getApplication().executeOnPooledThread {
                onLoaded(sessionService.getUsage())
            }
        }
    )

    init {
        add(buildMainView(), BorderLayout.CENTER)
        sessionService.addListener(this)
        refreshContextPills()

        // Restore most recent conversation if one exists, otherwise show welcome card
        val latest = conversationStore.list().firstOrNull()
        if (latest != null && latest.messages.isNotEmpty()) {
            loadConversation(latest)
        } else {
            addWelcomeCard()
        }
        refreshCliHealthAsync()
    }

    private fun selectedModel(): String = composer.getSelectedModelId()
    private fun selectedPermission(): PermissionPreset = composer.getSelectedPermission()

    private fun buildMainView(): JComponent {
        val panel = JPanel(BorderLayout())

        val leftHeader = JPanel(FlowLayout(FlowLayout.LEFT, 3, 0)).apply {
            isOpaque = false
            add(chatsHereButton)
            add(allChatsButton)
            add(statusLabel)
        }
        val rightHeader = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
            isOpaque = false
            add(stopButton)
            add(newChatButton)
            add(webButton)
        }
        val topRow = JPanel(BorderLayout(4, 0)).apply {
            border = JBUI.Borders.empty(5, 6, 5, 6)
            add(leftHeader, BorderLayout.WEST)
            add(rightHeader, BorderLayout.EAST)
        }

        chatsHereButton.addActionListener { showChatsHereMenu() }
        allChatsButton.addActionListener { showAllChatsMenu() }
        newChatButton.addActionListener { startNewConversation() }
        stopButton.addActionListener { sessionService.cancelCurrentTurn() }
        webButton.addActionListener { openWebHubInBrowser() }

        val header = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = BorderFactory.createMatteBorder(0, 0, 1, 0, JBColor.border())
            add(topRow)
            onboardingBanner.add(onboardingLabel, BorderLayout.NORTH)
            onboardingBanner.add(onboardingButtons, BorderLayout.CENTER)
            add(onboardingBanner)
        }

        val cpSummaryLeft = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0)).apply {
            isOpaque = false
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            add(changedFilesSummaryLabel)
            add(changedFilesAddedLabel)
            add(changedFilesRemovedLabel)
            add(changedFilesChevronLabel)
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    changedFilesExpanded = !changedFilesExpanded
                    changedFilesList.isVisible = changedFilesExpanded
                    changedFilesChevronLabel.text = if (changedFilesExpanded) "⌄" else "›"
                    checkpointBar.revalidate()
                    checkpointBar.repaint()
                }
            })
        }
        val reviewBtn = object : JButton("Review") {
            private var hovered = false
            init {
                icon = ReviewDocIcon(JBColor(Color(0x1F2328), Color(0xD8DEE9)))
                iconTextGap = 5
                font = UIUtil.getLabelFont().deriveFont(12f)
                foreground = JBColor(Color(0x1F2328), Color(0xE6EDF3))
                isOpaque = false
                isContentAreaFilled = false
                isBorderPainted = false
                isFocusPainted = false
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                border = JBUI.Borders.empty(4, 10, 4, 10)
                addMouseListener(object : MouseAdapter() {
                    override fun mouseEntered(e: MouseEvent) { hovered = true; repaint() }
                    override fun mouseExited(e: MouseEvent) { hovered = false; repaint() }
                })
                addActionListener {
                    if (currentChangedFiles.isNotEmpty()) {
                        TurnReviewDialog(
                            project = project,
                            turnSummary = lastTurnPrompt,
                            initialEntries = currentChangedFiles,
                            checkpointService = checkpointService,
                            onChanged = { refreshChangedFilesBar(checkpointService.lastChangedFiles) }
                        ).show()
                    }
                }
            }
            override fun paintComponent(g: Graphics) {
                val g2 = g.create() as Graphics2D
                try {
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                    val rr = java.awt.geom.RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, 10f, 10f)
                    g2.color = if (hovered) JBColor(Color(0xE4E8EC), Color(0x2B2E35)) else JBColor(Color(0xECEFF2), Color(0x1F2228))
                    g2.fill(rr)
                    g2.color = JBColor(Color(0xC8D0D8), Color(0x3A3E46))
                    g2.stroke = BasicStroke(1f)
                    g2.draw(rr)
                } finally {
                    g2.dispose()
                }
                super.paintComponent(g)
            }
        }
        val cpHeader = JPanel(BorderLayout(8, 0)).apply {
            isOpaque = false
            add(cpSummaryLeft, BorderLayout.CENTER)
            add(reviewBtn, BorderLayout.EAST)
        }
        checkpointBar.add(cpHeader, BorderLayout.NORTH)
        checkpointBar.add(changedFilesList, BorderLayout.CENTER)

        val bottomDock = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
            add(checkpointBar)
            add(contextPillsRow)
            add(composer)
        }

        panel.add(header, BorderLayout.NORTH)
        panel.add(transcriptScroll, BorderLayout.CENTER)
        panel.add(bottomDock, BorderLayout.SOUTH)
        return panel
    }

    private fun startNewConversation() {
        // Save current chat before opening a fresh one so it stays in history
        if (currentConversation.messages.isNotEmpty()) {
            currentConversation.agyConversationId = sessionService.getConversationId() ?: currentConversation.agyConversationId
            conversationStore.upsert(currentConversation)
        }
        stopWorkingIndicator()
        currentConversation = SavedConversation()
        sessionService.switchConversation(null)
        composer.setSendEnabled(true)
        stopButton.isEnabled = false
        stopButton.isVisible = false
        activeAssistantArea = null
        activeToolPanel = null
        activeToolLabels.clear()
        refreshChangedFilesBar(emptyList())
        addWelcomeCard()
        updateChatsButtonLabel()
    }

    private fun loadConversation(conv: SavedConversation) {
        stopWorkingIndicator()
        currentConversation = conv
        sessionService.switchConversation(conv.agyConversationId)
        composer.setSendEnabled(true)
        stopButton.isEnabled = false
        stopButton.isVisible = false
        activeAssistantArea = null
        activeToolPanel = null
        activeToolLabels.clear()
        refreshChangedFilesBar(emptyList())

        transcriptContainer.removeAll()
        if (conv.messages.isEmpty()) {
            addWelcomeCard()
        } else {
            for (msg in conv.messages) {
                when (msg.role) {
                    "user" -> addUserCard(msg.text)
                    "assistant" -> {
                        addAssistantCard(showWorking = false)
                        activeAssistantArea?.text = msg.text
                    }
                    else -> {
                        addAssistantCard(showWorking = false)
                        activeAssistantArea?.text = "⚠ ${msg.text}"
                    }
                }
            }
        }
        updateChatsButtonLabel()
        scrollToBottom()
    }

    private fun updateChatsButtonLabel() {
        val count = conversationStore.list().size
        chatsHereButton.text = if (count > 0) "Chats Here ($count) ⌄" else "Chats Here ⌄"
    }

    private fun showChatsHereMenu() {
        showConversationsPopup(
            anchor = chatsHereButton,
            headerTitle = "Chats Here (GravityPilot)",
            items = conversationStore.list(),
            allowDelete = true,
            emptyText = "No conversations opened here yet"
        )
    }

    private fun showAllChatsMenu() {
        ApplicationManager.getApplication().executeOnPooledThread {
            val all = ConversationStore.listAllAgyConversations(30)
            invokeEdt {
                showConversationsPopup(
                    anchor = allChatsButton,
                    headerTitle = "All Chats (agy CLI)",
                    items = all,
                    allowDelete = false,
                    emptyText = "No local agy conversations found"
                )
            }
        }
    }

    private fun showConversationsPopup(
        anchor: Component,
        headerTitle: String,
        items: List<SavedConversation>,
        allowDelete: Boolean,
        emptyText: String
    ) {
        val popupBg = JBColor(Color(0xFFFFFF), Color(0x1C1E22))
        val borderCol = JBColor(Color(0xD0D7DE), Color(0x30333A))
        val hoverBg = JBColor(Color(0xEAECEF), Color(0x2B2E35))
        val mainText = JBColor(Color(0x1F2328), Color(0xE6EDF3))
        val subtle = JBColor(Color(0x656D76), Color(0x8B949E))

        val menu = object : JPopupMenu() {
            override fun paintComponent(g: Graphics) {
                val g2 = g.create() as Graphics2D
                try {
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                    val rr = RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, 14f, 14f)
                    g2.color = popupBg
                    g2.fill(rr)
                    g2.color = borderCol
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

        val header = JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.empty(4, 12, 4, 12)
            add(JBLabel(headerTitle).apply {
                font = UIUtil.getLabelFont().deriveFont(11f)
                foreground = subtle
            }, BorderLayout.WEST)
        }
        menu.add(header)

        if (items.isEmpty()) {
            menu.add(JBLabel(emptyText).apply {
                font = UIUtil.getLabelFont().deriveFont(11.5f)
                foreground = subtle
                border = JBUI.Borders.empty(6, 12, 6, 12)
            })
        } else {
            for (conv in items.take(20)) {
                val isActive = conv.localId == currentConversation.localId ||
                    (conv.agyConversationId != null && conv.agyConversationId == currentConversation.agyConversationId)
                val row = object : JPanel(BorderLayout(8, 0)) {
                    private var hovered = false
                    init {
                        isOpaque = false
                        border = JBUI.Borders.empty(5, 10, 5, 8)
                        preferredSize = Dimension(265, 28)
                        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)

                        val prefix = if (isActive) "✓ " else ""
                        add(JBLabel("$prefix${conv.title}").apply {
                            font = UIUtil.getLabelFont().deriveFont(if (isActive) Font.BOLD else Font.PLAIN, 12f)
                            foreground = mainText
                        }, BorderLayout.CENTER)

                        val right = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
                            isOpaque = false
                            add(JBLabel(ConversationStore.formatRelativeTime(conv.updatedAtMs)).apply {
                                font = UIUtil.getLabelFont().deriveFont(10.5f)
                                foreground = subtle
                            })
                            if (allowDelete) {
                                val del = JBLabel("×").apply {
                                    font = UIUtil.getLabelFont().deriveFont(Font.BOLD, 12f)
                                    foreground = subtle
                                    toolTipText = "Delete conversation"
                                    addMouseListener(object : MouseAdapter() {
                                        override fun mouseClicked(e: MouseEvent) {
                                            e.consume()
                                            conversationStore.delete(conv.localId)
                                            menu.isVisible = false
                                            if (conv.localId == currentConversation.localId) {
                                                startNewConversation()
                                            } else {
                                                updateChatsButtonLabel()
                                            }
                                        }
                                    })
                                }
                                add(del)
                            }
                        }
                        add(right, BorderLayout.EAST)

                        addMouseListener(object : MouseAdapter() {
                            override fun mouseEntered(e: MouseEvent) { hovered = true; repaint() }
                            override fun mouseExited(e: MouseEvent) { hovered = false; repaint() }
                            override fun mouseClicked(e: MouseEvent) {
                                menu.isVisible = false
                                if (allowDelete) {
                                    loadConversation(conv)
                                } else {
                                    // Resume external agy CLI conversation inside this panel & track it in Chats Here
                                    val existing = conversationStore.list().firstOrNull {
                                        it.agyConversationId == conv.agyConversationId
                                    }
                                    val target = existing ?: SavedConversation(
                                        title = conv.title,
                                        agyConversationId = conv.agyConversationId
                                    ).also { conversationStore.upsert(it) }
                                    loadConversation(target)
                                }
                            }
                        })
                    }

                    override fun paintComponent(g: Graphics) {
                        if (hovered || isActive) {
                            val g2 = g.create() as Graphics2D
                            try {
                                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                                g2.color = hoverBg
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
        }

        menu.show(anchor, 0, anchor.height + 4)
    }

    private fun openWebHubInBrowser() {
        val existing = hubService.currentUrl
        if (existing != null && hubService.isRunning()) {
            BrowserUtil.browse(existing)
            return
        }
        statusLabel.text = "Starting hub…"
        hubService.startOrRestart(
            onStatus = { },
            onReady = { url ->
                invokeEdt {
                    statusLabel.text = "Hub :${hubService.currentPort}"
                    BrowserUtil.browse(url)
                }
            },
            onError = { err ->
                invokeEdt {
                    statusLabel.text = "Hub error"
                    statusLabel.toolTipText = err
                }
            }
        )
    }

    private fun refreshContextPills() {
        contextPillsRow.removeAll()
        for (ctx in enabledContexts) {
            val pill = JBLabel(" ${ctx.mention} × ").apply {
                font = font.deriveFont(10.5f)
                foreground = JBColor(Color(0x1E56B5), Color(0x90B4FF))
                isOpaque = true
                background = JBColor(Color(0xE8F0FE), Color(0x213047))
                border = BorderFactory.createLineBorder(JBColor(Color(0xC2D7FA), Color(0x314A70)), 1, true)
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                addMouseListener(object : MouseAdapter() {
                    override fun mouseClicked(e: MouseEvent) {
                        enabledContexts.remove(ctx)
                        refreshContextPills()
                    }
                })
            }
            contextPillsRow.add(pill)
        }
        contextPillsRow.isVisible = enabledContexts.isNotEmpty()
        contextPillsRow.revalidate()
        contextPillsRow.repaint()
    }

    fun dispatchExternalPrompt(displayPrompt: String, fullPrompt: String) {
        val perm = selectedPermission()
        sessionService.sendPrompt(
            displayPrompt = displayPrompt,
            fullPromptWithContext = fullPrompt,
            mode = perm.cliMode,
            model = selectedModel(),
            skipPermissions = perm.skipPermissions
        )
    }

    private fun openAttachmentChooser(folders: Boolean) {
        val descriptor = if (folders) {
            FileChooserDescriptor(false, true, false, false, false, false).withTitle("Attach Folder")
        } else {
            FileChooserDescriptor(true, false, false, false, false, true).withTitle("Attach Images or Files")
        }
        val selected = FileChooser.chooseFiles(descriptor, project, null)
        val items = selected
            .map { AttachmentItem(File(it.path)) }
            .filter { if (folders) it.file.isDirectory else it.file.isFile }
        if (items.isNotEmpty()) composer.addAttachments(items)
    }

    private fun sendMessage(
        text: String,
        attachments: List<AttachmentItem>,
        modelId: String,
        permission: PermissionPreset
    ) {
        if ((text.isEmpty() && attachments.isEmpty()) || sessionService.isRunningTurn()) return
        composer.clearAfterSend()

        val effectivePrompt = text.ifEmpty { "Analyze the attached file(s)/image(s)." }
        val displayPrompt = if (attachments.isEmpty()) {
            effectivePrompt
        } else {
            val attLine = AttachmentSupport.formatDisplaySummary(attachments)
            if (text.isEmpty()) attLine else "$text\n[$attLine]"
        }
        val attachmentBlock = AttachmentSupport.formatPromptBlock(attachments)

        val opts = ContextOptions(
            includeSelectionOrFile = AntigravityComposer.ContextToggle.SELECTION in enabledContexts,
            includeIdeProblems = AntigravityComposer.ContextToggle.PROBLEMS in enabledContexts,
            includeGitDiff = AntigravityComposer.ContextToggle.GIT in enabledContexts,
            smartNotebook = AntigravityComposer.ContextToggle.NOTEBOOK in enabledContexts
        )

        ApplicationManager.getApplication().executeOnPooledThread {
            val basePrompt = IdeContextCollector.buildPromptWithContext(project, effectivePrompt, opts)
            val fullPrompt = if (attachmentBlock.isBlank()) basePrompt else "$attachmentBlock\n\n$basePrompt"
            invokeEdt {
                sessionService.sendPrompt(
                    displayPrompt = displayPrompt,
                    fullPromptWithContext = fullPrompt,
                    mode = permission.cliMode,
                    model = modelId,
                    skipPermissions = permission.skipPermissions
                )
            }
        }
    }

    private fun refreshCliHealthAsync() {
        ApplicationManager.getApplication().executeOnPooledThread {
            val health = sessionService.checkCliHealth()
            invokeEdt {
                statusLabel.text = when {
                    health.installed && health.authenticated -> "v${health.version ?: ""}".trim()
                    health.installed -> "⚠ Auth"
                    else -> "✗ No agy"
                }
                statusLabel.foreground = when {
                    health.installed && health.authenticated -> UIUtil.getContextHelpForeground()
                    health.installed -> JBColor(Color(0xB26A00), Color(0xFFD43B))
                    else -> JBColor(Color(0xC62828), Color(0xFF6B6B))
                }
                statusLabel.toolTipText = health.message
                updateOnboardingBanner(health)
            }
            if (health.installed && health.authenticated) {
                val models = sessionService.listModels()
                if (models.isNotEmpty()) invokeEdt { composer.setModels(models) }
                val quotas = sessionService.getUsage()
                quotas.firstOrNull()?.let { q -> invokeEdt { composer.setQuotaPercent(q.percentRemaining) } }
            }
        }
    }

    private fun updateOnboardingBanner(health: CliHealth) {
        onboardingButtons.removeAll()
        when {
            !health.installed -> {
                val installCmd = CrossPlatformProcess.officialInstallCommand()
                onboardingLabel.text = "<html><b>agy CLI not found.</b> Install it in one click or point to an existing binary:</html>"
                onboardingButtons.add(JButton("Install Guide & Terminal").apply {
                    addActionListener {
                        CopyPasteManager.getInstance().setContents(StringSelection(installCmd))
                        val launched = runCatching {
                            IdeTerminalLauncher.tryRunCommand(project, "Install agy CLI", installCmd)
                        }.getOrDefault(false)
                        if (!launched) statusLabel.text = "Copied"
                    }
                })
                onboardingButtons.add(JButton("Configure Path…").apply {
                    addActionListener {
                        ShowSettingsUtil.getInstance().showSettingsDialog(project, GravityPilotConfigurable::class.java)
                    }
                })
                onboardingButtons.add(JButton("Re-check").apply {
                    addActionListener { refreshCliHealthAsync() }
                })
                onboardingBanner.isVisible = true
            }
            !health.authenticated -> {
                onboardingLabel.text = "<html><b>Sign in required</b> to start using Antigravity CLI.</html>"
                onboardingButtons.add(JButton("Sign In (agy login)").apply {
                    addActionListener {
                        val exe = health.path ?: "agy"
                        val loginCmd = if (exe.contains(' ')) "\"$exe\" login" else "$exe login"
                        CopyPasteManager.getInstance().setContents(StringSelection(loginCmd))
                        val launched = runCatching {
                            IdeTerminalLauncher.tryRunCommand(project, "agy login", loginCmd)
                        }.getOrDefault(false)
                        if (!launched) statusLabel.text = "Copied"
                    }
                })
                onboardingButtons.add(JButton("Re-check").apply {
                    addActionListener { refreshCliHealthAsync() }
                })
                onboardingBanner.isVisible = true
            }
            else -> onboardingBanner.isVisible = false
        }
        onboardingBanner.revalidate()
        onboardingBanner.repaint()
    }

    private fun addWelcomeCard() {
        transcriptContainer.removeAll()
        val card = JPanel(BorderLayout(6, 6)).apply {
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(JBColor.border(), 1, true),
                JBUI.Borders.empty(10)
            )
            alignmentX = Component.LEFT_ALIGNMENT
            val title = JBLabel("GravityPilot for Antigravity").apply {
                font = font.deriveFont(Font.BOLD, 12.5f)
            }
            val body = JBTextArea(
                "Direct native bridge to agy CLI (no JetBrains AI required).\n\n" +
                    "• ☰ Chats → switch between saved conversations\n" +
                    "• + menu → Files, Folder, Clipboard, Mentions, Actions\n" +
                    "• Alt+Enter on an error → Fix / Explain\n" +
                    "• Auto Local History checkpoints with Diff & Undo"
            ).apply {
                isEditable = false
                isOpaque = false
                lineWrap = true
                wrapStyleWord = true
                font = UIUtil.getLabelFont()
            }
            add(title, BorderLayout.NORTH)
            add(body, BorderLayout.CENTER)
        }
        transcriptContainer.add(card)
        transcriptContainer.add(Box.createVerticalStrut(8))
        transcriptContainer.revalidate()
        transcriptContainer.repaint()
    }

    private fun addUserCard(prompt: String) {
        val card = JPanel(BorderLayout(4, 4)).apply {
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(JBColor(Color(0xBBD3F8), Color(0x3B5BDB)), 1, true),
                JBUI.Borders.empty(6, 8)
            )
            background = JBColor(Color(0xEEF4FF), Color(0x26324A))
            alignmentX = Component.LEFT_ALIGNMENT
            val header = JBLabel("You").apply {
                font = font.deriveFont(Font.BOLD, 11f)
                foreground = JBColor(Color(0x1E56B5), Color(0x90B4FF))
            }
            val area = JBTextArea(prompt).apply {
                isEditable = false
                isOpaque = false
                lineWrap = true
                wrapStyleWord = true
            }
            add(header, BorderLayout.NORTH)
            add(area, BorderLayout.CENTER)
        }
        transcriptContainer.add(card)
        transcriptContainer.add(Box.createVerticalStrut(6))
        scrollToBottom()
    }

    private fun addAssistantCard(showWorking: Boolean = true) {
        stopWorkingIndicator()
        activeToolLabels.clear()
        val toolsPanel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
        }
        activeToolPanel = toolsPanel

        val workingLabel = WorkingShimmerLabel("Working").apply {
            isVisible = showWorking
            border = JBUI.Borders.empty(2, 0, 2, 0)
        }
        activeWorkingLabel = workingLabel
        if (showWorking) workingLabel.start()

        val area = JBTextArea("").apply {
            isEditable = false
            isOpaque = false
            lineWrap = true
            wrapStyleWord = true
            font = Font(Font.MONOSPACED, Font.PLAIN, font.size)
        }
        activeAssistantArea = area

        val copyBtn = JButton("Copy").apply {
            addActionListener { CopyPasteManager.getInstance().setContents(StringSelection(area.text)) }
        }
        val insertBtn = JButton("Insert at Caret").apply {
            addActionListener {
                val editor = CompatServices.fileEditorManager(project).selectedTextEditor ?: return@addActionListener
                val text = area.text
                if (text.isBlank()) return@addActionListener
                val codeOnly = extractFirstCodeBlockOrRaw(text)
                WriteCommandAction.runWriteCommandAction(project) {
                    val doc = editor.document
                    val sel = editor.selectionModel
                    if (sel.hasSelection()) doc.replaceString(sel.selectionStart, sel.selectionEnd, codeOnly)
                    else doc.insertString(editor.caretModel.offset, codeOnly)
                }
            }
        }

        val actionBar = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
            isOpaque = false
            add(copyBtn)
            add(insertBtn)
        }

        val topHeader = JPanel(BorderLayout()).apply {
            isOpaque = false
            add(JBLabel("GravityPilot").apply { font = font.deriveFont(Font.BOLD, 11f) }, BorderLayout.WEST)
            add(actionBar, BorderLayout.EAST)
        }

        val statusAndTools = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
            add(workingLabel)
            add(toolsPanel)
        }

        val center = JPanel(BorderLayout(0, 4)).apply {
            isOpaque = false
            add(statusAndTools, BorderLayout.NORTH)
            add(area, BorderLayout.CENTER)
        }

        val card = JPanel(BorderLayout(4, 4)).apply {
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(JBColor.border(), 1, true),
                JBUI.Borders.empty(6, 8)
            )
            alignmentX = Component.LEFT_ALIGNMENT
            add(topHeader, BorderLayout.NORTH)
            add(center, BorderLayout.CENTER)
        }

        transcriptContainer.add(card)
        transcriptContainer.add(Box.createVerticalStrut(8))
        scrollToBottom()
    }

    private fun refreshChangedFilesBar(files: List<ChangedFileEntry>) {
        currentChangedFiles = files
        changedFilesList.removeAll()
        if (files.isEmpty()) {
            changedFilesExpanded = false
            changedFilesList.isVisible = false
            checkpointBar.isVisible = false
            checkpointBar.revalidate()
            return
        }

        var totalAdded = 0
        var totalRemoved = 0
        val statsList = files.map { entry ->
            val st = LineDiff.computeStats(entry.beforeText, entry.afterText)
            totalAdded += st.added
            totalRemoved += st.removed
            entry to st
        }

        val noun = if (files.size == 1) "file" else "files"
        changedFilesSummaryLabel.text = "${files.size} $noun changed"
        changedFilesAddedLabel.text = if (totalAdded > 0) "+$totalAdded" else ""
        changedFilesAddedLabel.isVisible = totalAdded > 0
        changedFilesRemovedLabel.text = if (totalRemoved > 0) "-$totalRemoved" else ""
        changedFilesRemovedLabel.isVisible = totalRemoved > 0
        changedFilesChevronLabel.text = if (changedFilesExpanded) "⌄" else "›"

        for ((entry, st) in statsList) {
            val row = JPanel(BorderLayout(6, 0)).apply {
                isOpaque = false
                border = JBUI.Borders.empty(2, 0)
                val badge = if (entry.isNewlyCreated) "[new] " else ""
                val left = JPanel(FlowLayout(FlowLayout.LEFT, 5, 0)).apply {
                    isOpaque = false
                    add(JBLabel("$badge${entry.relativePath}").apply {
                        font = UIUtil.getLabelFont().deriveFont(11.5f)
                    })
                    if (st.added > 0) {
                        add(JBLabel("+${st.added}").apply {
                            font = UIUtil.getLabelFont().deriveFont(Font.BOLD, 11f)
                            foreground = JBColor(Color(0x1A7F37), Color(0x3FB950))
                        })
                    }
                    if (st.removed > 0) {
                        add(JBLabel("-${st.removed}").apply {
                            font = UIUtil.getLabelFont().deriveFont(Font.BOLD, 11f)
                            foreground = JBColor(Color(0xCF222E), Color(0xF85149))
                        })
                    }
                }
                add(left, BorderLayout.CENTER)
                val btns = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
                    isOpaque = false
                    add(JButton("Diff").apply { addActionListener { checkpointService.openNativeDiff(entry) } })
                    add(JButton("Revert").apply {
                        addActionListener {
                            checkpointService.revertSingleFile(entry)
                            refreshChangedFilesBar(checkpointService.lastChangedFiles)
                        }
                    })
                }
                add(btns, BorderLayout.EAST)
            }
            changedFilesList.add(row)
        }
        val undoRow = JPanel(FlowLayout(FlowLayout.RIGHT, 0, 2)).apply {
            isOpaque = false
            add(JButton("Undo Task").apply {
                addActionListener {
                    checkpointService.rollbackEntireCheckpoint()
                    refreshChangedFilesBar(emptyList())
                }
            })
        }
        changedFilesList.add(undoRow)
        changedFilesList.isVisible = changedFilesExpanded
        checkpointBar.isVisible = true
        checkpointBar.revalidate()
        checkpointBar.repaint()
    }

    private class ReviewDocIcon(private val color: Color) : javax.swing.Icon {
        override fun getIconWidth(): Int = 13
        override fun getIconHeight(): Int = 13
        override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = color
                g2.stroke = BasicStroke(1.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g2.drawRoundRect(x + 2, y + 1, 9, 11, 2, 2)
                g2.drawLine(x + 4, y + 5, x + 9, y + 5)
                g2.drawLine(x + 6, y + 4, x + 6, y + 7)
                g2.drawLine(x + 4, y + 9, x + 9, y + 9)
            } finally {
                g2.dispose()
            }
        }
    }

    private fun scrollToBottom() {
        SwingUtilities.invokeLater {
            val bar = transcriptScroll.verticalScrollBar
            bar.value = bar.maximum
            transcriptContainer.revalidate()
            transcriptContainer.repaint()
        }
    }

    private fun extractFirstCodeBlockOrRaw(text: String): String {
        val m = Regex("```[a-zA-Z0-9_-]*\\r?\\n([\\s\\S]*?)```").find(text)
        return m?.groupValues?.get(1)?.trimEnd() ?: text
    }

    private fun stopWorkingIndicator() {
        activeWorkingLabel?.stop()
        activeWorkingLabel?.isVisible = false
        activeWorkingLabel = null
    }

    private fun persistCurrentConversation() {
        currentConversation.agyConversationId = sessionService.getConversationId() ?: currentConversation.agyConversationId
        conversationStore.upsert(currentConversation)
        updateChatsButtonLabel()
    }

    // --- AgySessionListener ---

    override fun onTurnStarted(prompt: String) {
        lastTurnPrompt = prompt
        invokeEdt {
            if (currentConversation.messages.isEmpty()) {
                currentConversation.title = ConversationStore.makeTitle(prompt)
            }
            currentConversation.messages.add(ChatMessageRecord("user", prompt))
            persistCurrentConversation()

            composer.setSendEnabled(false)
            stopButton.isEnabled = true
            stopButton.isVisible = true
            addUserCard(prompt)
            addAssistantCard(showWorking = true)
        }
    }

    override fun onStepUpdate(event: AgyStreamEvent.StepUpdate) {
        if (event.stepType == "user_input" || event.stepType == "agent_response") return
        invokeEdt {
            val panel = activeToolPanel ?: return@invokeEdt
            val rawName = event.toolName?.takeIf { it.isNotBlank() } ?: when (event.stepType.lowercase()) {
                "thinking", "reasoning" -> "Thinking"
                else -> event.stepType.replace('_', ' ').replaceFirstChar { it.uppercase() }
            }
            val durationSuffix = event.durationSeconds?.takeIf { it > 0.0 }?.let {
                " (${"%.1f".format(it)}s)"
            }.orEmpty()
            val labelText = when (event.state) {
                "ACTIVE" -> "⟳ $rawName…"
                "DONE" -> "✓ $rawName$durationSuffix"
                else -> "• $rawName (${event.state})$durationSuffix"
            }
            val existing = activeToolLabels[event.stepIndex]
            if (existing != null) existing.text = labelText
            else {
                val lbl = JBLabel(labelText).apply {
                    font = font.deriveFont(11f)
                    foreground = UIUtil.getContextHelpForeground()
                }
                activeToolLabels[event.stepIndex] = lbl
                panel.add(lbl)
            }
            scrollToBottom()
        }
    }

    override fun onTextDelta(delta: String) {
        invokeEdt {
            activeAssistantArea?.append(delta)
            scrollToBottom()
        }
    }

    override fun onTurnCompleted(
        finalText: String,
        event: AgyStreamEvent.Result?,
        changedFiles: List<ChangedFileEntry>
    ) {
        invokeEdt {
            stopWorkingIndicator()
            composer.setSendEnabled(true)
            stopButton.isEnabled = false
            stopButton.isVisible = false
            val area = activeAssistantArea
            val resolvedText = if (finalText.isNotBlank()) finalText else area?.text.orEmpty()
            if (area != null && finalText.isNotBlank() && area.text.trim() != finalText.trim()) {
                area.text = finalText
            }
            if (resolvedText.isNotBlank()) {
                currentConversation.messages.add(ChatMessageRecord("assistant", resolvedText))
                persistCurrentConversation()
            }
            event?.usage?.let { composer.updateContextUsage(it) }
            if (changedFiles.isNotEmpty()) refreshChangedFilesBar(changedFiles)
            scrollToBottom()
        }
    }

    override fun onError(message: String) {
        invokeEdt {
            stopWorkingIndicator()
            composer.setSendEnabled(true)
            stopButton.isEnabled = false
            stopButton.isVisible = false
            currentConversation.messages.add(ChatMessageRecord("error", message))
            persistCurrentConversation()
            val area = activeAssistantArea
            if (area != null) {
                area.append(if (area.text.isBlank()) "⚠ $message" else "\n\n⚠ $message")
            } else {
                addAssistantCard(showWorking = false)
                activeAssistantArea?.text = "⚠ $message"
            }
            scrollToBottom()
        }
    }

    override fun onConversationReset() {
        invokeEdt {
            startNewConversation()
        }
    }

    private fun invokeEdt(block: () -> Unit) {
        if (SwingUtilities.isEventDispatchThread()) block()
        else ApplicationManager.getApplication().invokeLater(block)
    }

    override fun dispose() {
        stopWorkingIndicator()
        sessionService.removeListener(this)
    }

    private class WorkingShimmerLabel(private val baseText: String) : JComponent() {
        private var phase = -0.3f
        private val startedAtMs = System.currentTimeMillis()
        private val timer = Timer(60) {
            phase += 0.055f
            if (phase > 1.35f) phase = -0.35f
            repaint()
        }

        init {
            isOpaque = false
            alignmentX = Component.LEFT_ALIGNMENT
            font = UIUtil.getLabelFont().deriveFont(12f)
        }

        fun start() { if (!timer.isRunning) timer.start() }
        fun stop() { timer.stop() }

        override fun getPreferredSize(): Dimension {
            val fm = getFontMetrics(font)
            return Dimension(fm.stringWidth("$baseText (999s)") + 8, fm.height + 4)
        }

        override fun getMaximumSize(): Dimension = Dimension(Int.MAX_VALUE, preferredSize.height)

        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
                g2.font = font
                val elapsedSec = ((System.currentTimeMillis() - startedAtMs) / 1000L).coerceAtLeast(0L)
                val label = if (elapsedSec >= 2L) "$baseText (${elapsedSec}s)" else baseText
                val fm = g2.fontMetrics
                val textWidth = fm.stringWidth(label).coerceAtLeast(1)
                val dim = JBColor(Color(0x6E737D), Color(0x6E737D))
                val bright = JBColor(Color(0x1F2328), Color(0xD7DBE0))
                val centerX = phase * textWidth
                val band = (textWidth * 0.35f).coerceAtLeast(18f)
                g2.paint = GradientPaint(centerX - band, 0f, dim, centerX, 0f, bright, true)
                g2.drawString(label, 0, fm.ascent + 2)
            } finally {
                g2.dispose()
            }
        }
    }
}
