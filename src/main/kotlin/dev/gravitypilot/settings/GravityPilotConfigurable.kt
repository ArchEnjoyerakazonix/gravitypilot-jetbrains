package dev.gravitypilot.settings

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import dev.gravitypilot.platform.CrossPlatformProcess
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel

class GravityPilotConfigurable : Configurable {

    private var rootPanel: JPanel? = null
    private lateinit var agyPathField: TextFieldWithBrowseButton
    private lateinit var modeCombo: ComboBox<String>
    private lateinit var effortCombo: ComboBox<String>
    private lateinit var modelField: JBTextField
    private lateinit var checkpointCheckBox: JBCheckBox
    private lateinit var autoAttachCheckBox: JBCheckBox
    private lateinit var statusLabel: JBLabel

    private val modeValues = arrayOf("", "accept-edits", "plan")
    private val effortValues = arrayOf("", "low", "medium", "high", "xhigh")

    override fun getDisplayName(): String = "GravityPilot for Antigravity"

    override fun createComponent(): JComponent {
        agyPathField = TextFieldWithBrowseButton()
        agyPathField.addBrowseFolderListener(
            null,
            FileChooserDescriptor(true, false, false, false, false, false)
                .withTitle("Select Antigravity CLI (agy) Executable")
        )

        val autoDetectBtn = JButton("Auto-Detect").apply {
            addActionListener {
                val found = GravityPilotSettings.detectAgyExecutable()
                if (found != null) {
                    agyPathField.text = found
                    statusLabel.text = "Detected: $found"
                } else {
                    statusLabel.text = "Could not find 'agy' on PATH or common install locations."
                }
            }
        }

        val testBtn = JButton("Test CLI & Auth").apply {
            addActionListener { runCliTest() }
        }

        val pathButtonsPanel = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0)).apply {
            add(autoDetectBtn)
            add(testBtn)
        }

        val pathWrapper = JPanel(BorderLayout(6, 0)).apply {
            add(agyPathField, BorderLayout.CENTER)
            add(pathButtonsPanel, BorderLayout.EAST)
        }

        modeCombo = ComboBox(arrayOf("Default", "Accept Edits", "Plan"))
        effortCombo = ComboBox(arrayOf("Auto", "Low", "Medium", "High", "XHigh"))
        modelField = JBTextField().apply {
            emptyText.text = "Leave blank to use CLI default"
        }
        checkpointCheckBox = JBCheckBox("Automatically create Local History checkpoints before each agent turn")
        autoAttachCheckBox = JBCheckBox("Automatically attach active selection/file context by default")
        statusLabel = JBLabel(" ")

        rootPanel = FormBuilder.createFormBuilder()
            .addLabeledComponent(JBLabel("agy executable:"), pathWrapper, 1, false)
            .addLabeledComponent(JBLabel("Default mode:"), modeCombo, 1, false)
            .addLabeledComponent(JBLabel("Default effort:"), effortCombo, 1, false)
            .addLabeledComponent(JBLabel("Default model:"), modelField, 1, false)
            .addComponent(checkpointCheckBox, 8)
            .addComponent(autoAttachCheckBox, 4)
            .addLabeledComponent(JBLabel("CLI Status:"), statusLabel, 8, false)
            .addComponentFillVertically(JPanel(), 0)
            .panel

        reset()
        return rootPanel!!
    }

    private fun runCliTest() {
        val candidate = agyPathField.text.trim().ifEmpty {
            GravityPilotSettings.detectAgyExecutable().orEmpty()
        }
        if (candidate.isEmpty()) {
            statusLabel.text = "✗ agy executable not found."
            return
        }
        statusLabel.text = "Checking $candidate ..."
        ApplicationManager.getApplication().executeOnPooledThread {
            val result = try {
                val verCmd = CrossPlatformProcess.buildCommand(candidate, listOf("--version"))
                val verProc = CrossPlatformProcess.configureProcessBuilder(verCmd)
                    .redirectErrorStream(true)
                    .start()
                val verText = verProc.inputStream.bufferedReader(StandardCharsets.UTF_8).readText().trim()
                val verOk = verProc.waitFor(10, TimeUnit.SECONDS) && verProc.exitValue() == 0
                if (!verOk) CrossPlatformProcess.killTree(verProc)

                val authCmd = CrossPlatformProcess.buildCommand(candidate, listOf("login", "--status"))
                val authProc = CrossPlatformProcess.configureProcessBuilder(authCmd)
                    .redirectErrorStream(true)
                    .start()
                val authFinished = authProc.waitFor(10, TimeUnit.SECONDS)
                if (!authFinished) CrossPlatformProcess.killTree(authProc)
                val authExit = if (authFinished) authProc.exitValue() else -1

                when {
                    !verOk -> "✗ Failed to run '$candidate --version': $verText"
                    authExit == 0 -> "● Ready: agy $verText (signed in)"
                    else -> "⚠ Found agy $verText, but not signed in (run 'agy login' in Terminal)"
                }
            } catch (e: Exception) {
                "✗ Error: ${e.message}"
            }

            ApplicationManager.getApplication().invokeLater {
                statusLabel.text = result
            }
        }
    }

    override fun isModified(): Boolean {
        val s = GravityPilotSettings.getInstance()
        return agyPathField.text.trim() != s.agyExecutablePath ||
            selectedMode() != s.defaultMode ||
            selectedEffort() != s.defaultEffort ||
            modelField.text.trim() != s.defaultModel ||
            checkpointCheckBox.isSelected != s.autoCreateLocalHistoryCheckpoint ||
            autoAttachCheckBox.isSelected != s.autoAttachActiveSelection
    }

    override fun apply() {
        val s = GravityPilotSettings.getInstance()
        s.agyExecutablePath = agyPathField.text.trim()
        s.defaultMode = selectedMode()
        s.defaultEffort = selectedEffort()
        s.defaultModel = modelField.text.trim()
        s.autoCreateLocalHistoryCheckpoint = checkpointCheckBox.isSelected
        s.autoAttachActiveSelection = autoAttachCheckBox.isSelected
    }

    override fun reset() {
        val s = GravityPilotSettings.getInstance()
        agyPathField.text = s.agyExecutablePath.ifEmpty { GravityPilotSettings.detectAgyExecutable().orEmpty() }
        modeCombo.selectedIndex = modeValues.indexOf(s.defaultMode).takeIf { it >= 0 } ?: 0
        effortCombo.selectedIndex = effortValues.indexOf(s.defaultEffort).takeIf { it >= 0 } ?: 0
        modelField.text = s.defaultModel
        checkpointCheckBox.isSelected = s.autoCreateLocalHistoryCheckpoint
        autoAttachCheckBox.isSelected = s.autoAttachActiveSelection
    }

    private fun selectedMode(): String = modeValues.getOrElse(modeCombo.selectedIndex) { "" }
    private fun selectedEffort(): String = effortValues.getOrElse(effortCombo.selectedIndex) { "" }
}
