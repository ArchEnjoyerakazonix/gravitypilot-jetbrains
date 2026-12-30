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
import dev.gravitypilot.platform.CompatServices
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTabbedPane
import com.intellij.ui.components.JBTextArea
import com.intellij.openapi.ui.ComboBox
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.gravitypilot.checkpoint.ChangedFileEntry
import dev.gravitypilot.checkpoint.CheckpointService
import dev.gravitypilot.context.ContextOptions
import dev.gravitypilot.context.IdeContextCollector
import dev.gravitypilot.platform.CrossPlatformProcess
import dev.gravitypilot.protocol.AgyStreamEvent
import dev.gravitypilot.service.AgyHubService
import dev.gravitypilot.service.AgySessionListener
import dev.gravitypilot.service.AgyStreamSessionService
import dev.gravitypilot.service.CliHealth
import dev.gravitypilot.settings.GravityPilotConfigurable
import dev.gravitypilot.settings.GravityPilotSettings
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GradientPaint
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.GridLayout
import java.awt.Rectangle
import java.awt.datatransfer.StringSelection
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JMenu
import javax.swing.JMenuItem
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

    private val tabs = JBTabbedPane()

    // Chat toolbar
    private val statusLabel = JBLabel("Checking agy…")
    private val modeCombo = ComboBox(arrayOf("Review", "Accept Edits", "Auto", "Plan", "Turbo")).apply {
        toolTipText = "Execution / permission mode (Turbo passes --dangerously-skip-permissions)"
    }
    private val effortCombo = ComboBox(arrayOf("Auto", "None", "Low", "Medium", "High", "XHigh", "Max")).apply {
        toolTipText = "Reasoning effort (--effort)"
    }
    private val stopButton = JButton("Stop").apply { isEnabled = false }
    private val newChatButton = JButton("New Chat")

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

    private val modeValues = arrayOf("", "accept-edits", "auto", "plan", "__turbo__")
    private val effortValues = arrayOf("", "none", "low", "medium", "high", "xhigh", "max")

    // Transcript (Scrollable with tracksViewportWidth=true prevents horizontal clipping in narrow sidebars)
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

    // Changed Files checkpoint bar
    private val checkpointBar = JPanel(BorderLayout(4, 4)).apply {
        border = BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 0, 0, 0, JBColor.border()),
            JBUI.Borders.empty(6, 8)
        )
        isVisible = false
    }
    private val changedFilesList = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
    }

    // Context chips (compact labels for narrow sidebars)
    private val includeSelectionChip = JBCheckBox("Selection/File", GravityPilotSettings.getInstance().autoAttachActiveSelection)
    private val includeProblemsChip = JBCheckBox("IDE Problems", false)
    private val includeGitChip = JBCheckBox("Git Diff", false)
    private val smartNotebookChip = JBCheckBox("Smart .ipynb", true)

    // Attachments
    private val pendingAttachments = ArrayList<AttachmentItem>()
    private val attachmentsPanel = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        border = JBUI.Borders.empty(2, 6, 0, 6)
        isVisible = false
    }

    // Composer (Antigravity-style card with + Add Context popup)
    private val promptInput = JBTextArea(3, 12).apply {
        lineWrap = true
        wrapStyleWord = true
        border = JBUI.Borders.empty(6, 8)
        isOpaque = false
        emptyText.text = "Ask anything… (Ctrl+Enter, Ctrl+V image)"
    }
    private val addContextButton = JButton("+").apply {
        font = font.deriveFont(Font.BOLD, 13f)
        margin = JBUI.insets(1, 6)
        toolTipText = "Add Context (Files, Folder, Clipboard, @ Mentions, Actions)"
    }
    private val sendButton = JButton("→").apply {
        font = font.deriveFont(Font.BOLD, 13f)
        margin = JBUI.insets(1, 8)
        toolTipText = "Send (Ctrl+Enter)"
        background = JBColor(Color(0x2F81F7), Color(0x2F81F7))
        foreground = Color.WHITE
        isOpaque = true
        isContentAreaFilled = true
        isBorderPainted = false
    }

    // Web Hub tab
    private val hubStatusLabel = JBLabel("Hub stopped")
    private val hubOpenBrowserBtn = JButton("Open in Browser").apply { isEnabled = false }
    private val hubContainer = JPanel(BorderLayout())
    private var jcefHandle: JcefHubPanelFactory.Handle? = null

    init {
        val s = GravityPilotSettings.getInstance()
        modeCombo.selectedIndex = modeValues.indexOf(s.defaultMode).takeIf { it >= 0 } ?: 0
        effortCombo.selectedIndex = effortValues.indexOf(s.defaultEffort).takeIf { it >= 0 } ?: 0

        tabs.addTab("Agent Chat", buildChatTab())
        tabs.addTab("Web Hub (--hub)", buildHubTab())
        add(tabs, BorderLayout.CENTER)

        sessionService.addListener(this)
        addWelcomeCard()
        refreshCliHealthAsync()
    }

    private fun buildChatTab(): JComponent {
        val panel = JPanel(BorderLayout())

        // Compact top header (Mode/Effort moved into Antigravity-style composer bar)
        val topRow1 = JPanel(BorderLayout(4, 0)).apply {
            border = JBUI.Borders.empty(4, 8, 4, 6)
            statusLabel.font = statusLabel.font.deriveFont(Font.BOLD, 11.5f)
            add(statusLabel, BorderLayout.CENTER)
            val topActions = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
                isOpaque = false
                add(newChatButton)
                add(stopButton)
            }
            add(topActions, BorderLayout.EAST)
        }

        newChatButton.addActionListener {
            sessionService.resetConversation()
        }
        stopButton.addActionListener {
            sessionService.cancelCurrentTurn()
        }

        val header = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = BorderFactory.createMatteBorder(0, 0, 1, 0, JBColor.border())
            add(topRow1)
            onboardingBanner.add(onboardingLabel, BorderLayout.NORTH)
            onboardingBanner.add(onboardingButtons, BorderLayout.CENTER)
            add(onboardingBanner)
        }

        // Bottom dock (checkpoint bar + context chips + composer)
        val cpHeader = JPanel(BorderLayout()).apply {
            isOpaque = false
            val title = JBLabel("Changed Files (Local History Checkpoint)").apply {
                font = font.deriveFont(Font.BOLD, 11.5f)
            }
            val undoAllBtn = JButton("Undo Whole Task").apply {
                addActionListener {
                    checkpointService.rollbackEntireCheckpoint()
                    refreshChangedFilesBar(emptyList())
                }
            }
            add(title, BorderLayout.WEST)
            add(undoAllBtn, BorderLayout.EAST)
        }
        checkpointBar.add(cpHeader, BorderLayout.NORTH)
        checkpointBar.add(changedFilesList, BorderLayout.CENTER)

        val chipsPanel = JPanel(GridLayout(2, 2, 4, 0)).apply {
            border = JBUI.Borders.empty(3, 6)
            add(includeSelectionChip)
            add(includeProblemsChip)
            add(includeGitChip)
            add(smartNotebookChip)
        }

        val inputScroll = JBScrollPane(promptInput).apply {
            border = BorderFactory.createEmptyBorder()
            isOpaque = false
            viewport.isOpaque = false
            preferredSize = Dimension(0, 68)
        }

        promptInput.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode == KeyEvent.VK_ENTER && (e.isControlDown || e.isMetaDown)) {
                    e.consume()
                    sendFromComposer()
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
            invokeEdt { addAttachments(files.map { AttachmentItem(it) }) }
        }
        AttachmentSupport.installFileDropTarget(attachmentsPanel) { files ->
            invokeEdt { addAttachments(files.map { AttachmentItem(it) }) }
        }

        addContextButton.addActionListener { showAddContextMenu() }
        sendButton.addActionListener { sendFromComposer() }

        val leftControls = JPanel(FlowLayout(FlowLayout.LEFT, 3, 0)).apply {
            isOpaque = false
            add(addContextButton)
            add(effortCombo)
        }
        val rightControls = JPanel(FlowLayout(FlowLayout.RIGHT, 3, 0)).apply {
            isOpaque = false
            add(modeCombo)
            add(sendButton)
        }
        val composerToolbar = JPanel(BorderLayout(2, 0)).apply {
            isOpaque = false
            border = JBUI.Borders.empty(2, 4, 4, 4)
            add(leftControls, BorderLayout.WEST)
            add(rightControls, BorderLayout.EAST)
        }

        val composerCard = JPanel(BorderLayout(0, 2)).apply {
            background = JBColor(Color(0xFFFFFF), Color(0x2B2D30))
            border = BorderFactory.createCompoundBorder(
                JBUI.Borders.empty(4, 6, 6, 6),
                BorderFactory.createLineBorder(JBColor.border(), 1, true)
            )
            add(inputScroll, BorderLayout.CENTER)
            add(composerToolbar, BorderLayout.SOUTH)
        }

        val bottomDock = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = BorderFactory.createMatteBorder(1, 0, 0, 0, JBColor.border())
            add(checkpointBar)
            add(chipsPanel)
            add(attachmentsPanel)
            add(composerCard)
        }

        panel.add(header, BorderLayout.NORTH)
        panel.add(transcriptScroll, BorderLayout.CENTER)
        panel.add(bottomDock, BorderLayout.SOUTH)
        return panel
    }

    private fun buildHubTab(): JComponent {
        val panel = JPanel(BorderLayout())
        val toolbar = JPanel(BorderLayout(0, 3)).apply {
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, JBColor.border()),
                JBUI.Borders.empty(4, 6)
            )
            val startBtn = JButton("Start Hub").apply {
                addActionListener { startWebHub() }
            }
            val stopBtn = JButton("Stop").apply {
                addActionListener {
                    hubService.stop()
                    hubStatusLabel.text = "Hub stopped"
                    hubOpenBrowserBtn.isEnabled = false
                }
            }
            hubOpenBrowserBtn.text = "Browser"
            hubOpenBrowserBtn.addActionListener {
                hubService.currentUrl?.let { BrowserUtil.browse(it) }
            }
            val btnRow = JPanel(GridLayout(1, 3, 4, 0)).apply {
                add(startBtn)
                add(stopBtn)
                add(hubOpenBrowserBtn)
            }
            hubStatusLabel.font = hubStatusLabel.font.deriveFont(11f)
            add(btnRow, BorderLayout.NORTH)
            add(hubStatusLabel, BorderLayout.SOUTH)
        }

        val hint = JBTextArea("Click 'Start Hub' to launch Antigravity Web UI (--hub) inside this tab.").apply {
            isEditable = false
            isOpaque = false
            lineWrap = true
            wrapStyleWord = true
            border = JBUI.Borders.empty(16)
            foreground = UIUtil.getContextHelpForeground()
        }
        hubContainer.add(hint, BorderLayout.CENTER)

        panel.add(toolbar, BorderLayout.NORTH)
        panel.add(hubContainer, BorderLayout.CENTER)
        return panel
    }

    private fun startWebHub() {
        hubStatusLabel.text = "Starting…"
        hubOpenBrowserBtn.isEnabled = false
        hubService.startOrRestart(
            onStatus = { msg -> invokeEdt { hubStatusLabel.text = msg } },
            onReady = { url ->
                invokeEdt {
                    hubStatusLabel.text = "Running on port ${hubService.currentPort}"
                    hubOpenBrowserBtn.isEnabled = true
                    if (jcefHandle == null) {
                        jcefHandle = runCatching { JcefHubPanelFactory.tryCreate(parentDisposable) }.getOrNull()
                    }
                    hubContainer.removeAll()
                    val handle = jcefHandle
                    if (handle != null) {
                        hubContainer.add(handle.component, BorderLayout.CENTER)
                        handle.loadUrl(url)
                    } else {
                        val fallback = JPanel(BorderLayout(8, 8)).apply {
                            border = JBUI.Borders.empty(20)
                            add(
                                JBLabel("<html>JCEF embedded browser is unavailable in this IDE runtime.<br/>Hub is live at:<br/><code>$url</code></html>"),
                                BorderLayout.NORTH
                            )
                            val openBtn = JButton("Open Hub in External Browser").apply {
                                addActionListener { BrowserUtil.browse(url) }
                            }
                            add(openBtn, BorderLayout.SOUTH)
                        }
                        hubContainer.add(fallback, BorderLayout.CENTER)
                    }
                    hubContainer.revalidate()
                    hubContainer.repaint()
                }
            },
            onError = { err ->
                invokeEdt {
                    hubStatusLabel.text = "Error"
                    hubContainer.removeAll()
                    val area = JBTextArea(err).apply {
                        isEditable = false
                        lineWrap = true
                        wrapStyleWord = true
                        border = JBUI.Borders.empty(12)
                    }
                    hubContainer.add(JBScrollPane(area), BorderLayout.CENTER)
                    hubContainer.revalidate()
                    hubContainer.repaint()
                }
            }
        )
    }

    fun dispatchExternalPrompt(displayPrompt: String, fullPrompt: String) {
        tabs.selectedIndex = 0
        val rawMode = modeValues.getOrElse(modeCombo.selectedIndex) { "" }
        val isTurbo = rawMode == "__turbo__"
        val mode = if (isTurbo) "" else rawMode
        val effort = effortValues.getOrElse(effortCombo.selectedIndex) { "" }
        sessionService.sendPrompt(displayPrompt, fullPrompt, mode = mode, effort = effort, skipPermissions = isTurbo)
    }

    private fun showAddContextMenu() {
        val menu = JPopupMenu("Add Context")

        menu.add(JMenuItem("Files").apply {
            addActionListener { openAttachmentChooser(folders = false) }
        })
        menu.add(JMenuItem("Folder").apply {
            addActionListener { openAttachmentChooser(folders = true) }
        })
        menu.add(JMenuItem("Paste from Clipboard").apply {
            addActionListener { pasteFromClipboardMenu() }
        })

        val mentionsMenu = JMenu("@ Mentions").apply {
            add(JMenuItem("@file — Active selection / file").apply {
                addActionListener { includeSelectionChip.isSelected = true; promptInput.requestFocusInWindow() }
            })
            add(JMenuItem("@problems — IDE diagnostics").apply {
                addActionListener { includeProblemsChip.isSelected = true; promptInput.requestFocusInWindow() }
            })
            add(JMenuItem("@git — Current Git diff").apply {
                addActionListener { includeGitChip.isSelected = true; promptInput.requestFocusInWindow() }
            })
        }
        menu.add(mentionsMenu)

        val actionsMenu = JMenu("Actions").apply {
            add(JMenuItem("Explain active code").apply {
                addActionListener { promptInput.text = "Explain the active code clearly and concisely."; sendFromComposer() }
            })
            add(JMenuItem("Fix IDE problems").apply {
                addActionListener {
                    includeProblemsChip.isSelected = true
                    promptInput.text = "Fix the current IDE errors/warnings."
                    sendFromComposer()
                }
            })
            add(JMenuItem("Review Git diff").apply {
                addActionListener {
                    includeGitChip.isSelected = true
                    promptInput.text = "Review my current Git diff for bugs and edge cases."
                    sendFromComposer()
                }
            })
            add(JMenuItem("Write unit tests").apply {
                addActionListener { promptInput.text = "Write focused unit tests for the active code."; sendFromComposer() }
            })
        }
        menu.add(actionsMenu)

        val prefHeight = menu.preferredSize.height
        menu.show(addContextButton, 0, -prefHeight - 2)
    }

    private fun pasteFromClipboardMenu() {
        val attachments = AttachmentSupport.readClipboardAttachments()
        if (attachments.isNotEmpty()) {
            addAttachments(attachments)
            return
        }
        val text = AttachmentSupport.readClipboardText()
        if (!text.isNullOrBlank()) {
            val current = promptInput.text
            promptInput.text = if (current.isBlank()) text else "$current\n$text"
            promptInput.requestFocusInWindow()
        } else {
            statusLabel.text = "Clipboard is empty"
        }
    }

    private fun openAttachmentChooser(folders: Boolean = false) {
        val descriptor = if (folders) {
            FileChooserDescriptor(false, true, false, false, false, false)
                .withTitle("Attach Folder")
        } else {
            FileChooserDescriptor(true, false, false, false, false, true)
                .withTitle("Attach Images or Files")
        }
        val selected = FileChooser.chooseFiles(descriptor, project, null)
        val items = selected
            .map { AttachmentItem(java.io.File(it.path)) }
            .filter { if (folders) it.file.isDirectory else it.file.isFile }
        if (items.isNotEmpty()) {
            addAttachments(items)
        }
    }

    private fun addAttachments(items: List<AttachmentItem>) {
        val existingPaths = pendingAttachments.map { it.file.absolutePath }.toMutableSet()
        for (item in items) {
            if (existingPaths.add(item.file.absolutePath)) {
                pendingAttachments.add(item)
            }
        }
        refreshAttachmentsPanel()
    }

    private fun refreshAttachmentsPanel() {
        attachmentsPanel.removeAll()
        if (pendingAttachments.isEmpty()) {
            attachmentsPanel.isVisible = false
            attachmentsPanel.revalidate()
            attachmentsPanel.repaint()
            return
        }
        for (item in pendingAttachments.toList()) {
            val icon = when {
                item.isFolder -> "📁"
                item.isImage -> "🖼"
                else -> "📄"
            }
            val row = JPanel(BorderLayout(4, 0)).apply {
                isOpaque = false
                border = JBUI.Borders.empty(1, 0)
                add(JBLabel("$icon ${item.displayName} (${item.sizeLabel})").apply {
                    font = font.deriveFont(11f)
                }, BorderLayout.CENTER)
                val removeBtn = JButton("×").apply {
                    margin = JBUI.insets(0, 4)
                    toolTipText = "Remove attachment"
                    addActionListener {
                        pendingAttachments.removeAll { it.file.absolutePath == item.file.absolutePath }
                        refreshAttachmentsPanel()
                    }
                }
                add(removeBtn, BorderLayout.EAST)
            }
            attachmentsPanel.add(row)
        }
        attachmentsPanel.isVisible = true
        attachmentsPanel.revalidate()
        attachmentsPanel.repaint()
    }

    private fun sendFromComposer() {
        val text = promptInput.text.trim()
        val attachmentsSnapshot = pendingAttachments.toList()
        if ((text.isEmpty() && attachmentsSnapshot.isEmpty()) || sessionService.isRunningTurn()) return

        promptInput.text = ""
        pendingAttachments.clear()
        refreshAttachmentsPanel()

        val effectivePrompt = text.ifEmpty { "Analyze the attached file(s)/image(s)." }
        val displayPrompt = if (attachmentsSnapshot.isEmpty()) {
            effectivePrompt
        } else {
            val attLine = AttachmentSupport.formatDisplaySummary(attachmentsSnapshot)
            if (text.isEmpty()) attLine else "$text\n[$attLine]"
        }
        val attachmentBlock = AttachmentSupport.formatPromptBlock(attachmentsSnapshot)

        val opts = ContextOptions(
            includeSelectionOrFile = includeSelectionChip.isSelected,
            includeIdeProblems = includeProblemsChip.isSelected,
            includeGitDiff = includeGitChip.isSelected,
            smartNotebook = smartNotebookChip.isSelected
        )

        val rawMode = modeValues.getOrElse(modeCombo.selectedIndex) { "" }
        val isTurbo = rawMode == "__turbo__"
        val mode = if (isTurbo) "" else rawMode
        val effort = effortValues.getOrElse(effortCombo.selectedIndex) { "" }

        ApplicationManager.getApplication().executeOnPooledThread {
            val basePrompt = IdeContextCollector.buildPromptWithContext(project, effectivePrompt, opts)
            val fullPrompt = if (attachmentBlock.isBlank()) basePrompt else "$attachmentBlock\n\n$basePrompt"
            invokeEdt {
                sessionService.sendPrompt(displayPrompt, fullPrompt, mode = mode, effort = effort, skipPermissions = isTurbo)
            }
        }
    }

    private fun refreshCliHealthAsync() {
        ApplicationManager.getApplication().executeOnPooledThread {
            val health = sessionService.checkCliHealth()
            invokeEdt {
                statusLabel.text = when {
                    health.installed && health.authenticated -> "● ${health.message}"
                    health.installed -> "⚠ ${health.message}"
                    else -> "✗ ${health.message}"
                }
                statusLabel.foreground = when {
                    health.installed && health.authenticated -> JBColor(Color(0x2E7D32), Color(0x69DB7C))
                    health.installed -> JBColor(Color(0xB26A00), Color(0xFFD43B))
                    else -> JBColor(Color(0xC62828), Color(0xFF6B6B))
                }
                updateOnboardingBanner(health)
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
                        if (!launched) {
                            statusLabel.text = "Install command copied to clipboard — paste in your terminal."
                        }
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
                        if (!launched) {
                            statusLabel.text = "Copied '$loginCmd' — run it in your terminal."
                        }
                    }
                })
                onboardingButtons.add(JButton("Re-check").apply {
                    addActionListener { refreshCliHealthAsync() }
                })
                onboardingBanner.isVisible = true
            }

            else -> {
                onboardingBanner.isVisible = false
            }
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
                    "• Alt+Enter on an error → Fix / Explain\n" +
                    "• Console ⚡ button → Fix crash output\n" +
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
        if (showWorking) {
            workingLabel.start()
        }

        val area = JBTextArea("").apply {
            isEditable = false
            isOpaque = false
            lineWrap = true
            wrapStyleWord = true
            font = Font(Font.MONOSPACED, Font.PLAIN, font.size)
        }
        activeAssistantArea = area

        val copyBtn = JButton("Copy").apply {
            addActionListener {
                CopyPasteManager.getInstance().setContents(StringSelection(area.text))
            }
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
                    if (sel.hasSelection()) {
                        doc.replaceString(sel.selectionStart, sel.selectionEnd, codeOnly)
                    } else {
                        doc.insertString(editor.caretModel.offset, codeOnly)
                    }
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
            add(JBLabel("GravityPilot").apply {
                font = font.deriveFont(Font.BOLD, 11f)
            }, BorderLayout.WEST)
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
        changedFilesList.removeAll()
        if (files.isEmpty()) {
            checkpointBar.isVisible = false
            checkpointBar.revalidate()
            return
        }
        for (entry in files) {
            val row = JPanel(BorderLayout(4, 0)).apply {
                isOpaque = false
                border = JBUI.Borders.empty(2, 0)
                val badge = if (entry.isNewlyCreated) "[new] " else "[mod] "
                add(JBLabel("$badge${entry.relativePath}").apply {
                    font = font.deriveFont(11.5f)
                }, BorderLayout.CENTER)
                val btns = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
                    isOpaque = false
                    add(JButton("Diff").apply {
                        addActionListener { checkpointService.openNativeDiff(entry) }
                    })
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
        checkpointBar.isVisible = true
        checkpointBar.revalidate()
        checkpointBar.repaint()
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

    // --- AgySessionListener ---

    override fun onTurnStarted(prompt: String) {
        invokeEdt {
            sendButton.isEnabled = false
            stopButton.isEnabled = true
            addUserCard(prompt)
            addAssistantCard()
        }
    }

    private fun stopWorkingIndicator() {
        activeWorkingLabel?.stop()
        activeWorkingLabel?.isVisible = false
        activeWorkingLabel = null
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
            if (existing != null) {
                existing.text = labelText
            } else {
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
            sendButton.isEnabled = true
            stopButton.isEnabled = false
            val area = activeAssistantArea
            if (area != null && finalText.isNotBlank() && area.text.trim() != finalText.trim()) {
                area.text = finalText
            }
            if (changedFiles.isNotEmpty()) {
                refreshChangedFilesBar(changedFiles)
            }
            scrollToBottom()
        }
    }

    override fun onError(message: String) {
        invokeEdt {
            stopWorkingIndicator()
            sendButton.isEnabled = true
            stopButton.isEnabled = false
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
            stopWorkingIndicator()
            sendButton.isEnabled = true
            stopButton.isEnabled = false
            activeAssistantArea = null
            activeToolPanel = null
            activeToolLabels.clear()
            refreshChangedFilesBar(emptyList())
            addWelcomeCard()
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

    /**
     * Smooth animated shimmer label shown while `agy` is processing a turn.
     */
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

        fun start() {
            if (!timer.isRunning) timer.start()
        }

        fun stop() {
            timer.stop()
        }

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
