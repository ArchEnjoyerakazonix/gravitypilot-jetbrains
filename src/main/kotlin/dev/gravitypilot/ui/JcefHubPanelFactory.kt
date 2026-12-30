package dev.gravitypilot.ui

import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import com.intellij.ui.jcef.JBCefApp
import com.intellij.ui.jcef.JBCefBrowser
import javax.swing.JComponent

/**
 * Isolates all com.intellij.ui.jcef.* references so the plugin loads safely
 * on headless IDEs or distributions where JCEF is unavailable.
 */
object JcefHubPanelFactory {

    interface Handle {
        val component: JComponent
        fun loadUrl(url: String)
    }

    fun tryCreate(parentDisposable: Disposable): Handle? {
        return runCatching {
            if (!JBCefApp.isSupported()) return null
            val browser = JBCefBrowser()
            Disposer.register(parentDisposable, browser)
            object : Handle {
                override val component: JComponent = browser.component
                override fun loadUrl(url: String) {
                    browser.loadURL(url)
                }
            }
        }.getOrNull()
    }
}
