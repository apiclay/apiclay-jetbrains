package com.apiclay.jetbrains.actions

import com.apiclay.jetbrains.ApiClayConstants
import com.apiclay.jetbrains.ApiClayCredentialStore
import com.apiclay.jetbrains.ApiClaySettingsState
import com.apiclay.jetbrains.ExtractUrlRequest
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.ui.Messages
import com.intellij.testFramework.LightVirtualFile
import javax.swing.SwingUtilities

/**
 * Extracts structured Markdown, JSON, or text from a public URL via /v1/api/apiclay/extract.
 */
class ExtractUrlAction : AnAction(), DumbAware {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
        if (apiKey == null) {
            Messages.showErrorDialog(
                project,
                "Configure your ApiClay API key in Settings -> Tools -> ApiClay (PasswordSafe) first.",
                "ApiClay"
            )
            return
        }

        val settings = ApiClaySettingsState.getInstance().state
        val targetUrl = Messages.showInputDialog(
            project,
            "Enter the public http:// or https:// webpage URL to extract:",
            "Extract URL via ApiClay",
            Messages.getQuestionIcon(),
            "https://example.com",
            null
        ) ?: return

        val formatIdx = Messages.showChooseDialog(
            project,
            "Output format (X-ApiClay-Html):",
            "Extract Format",
            Messages.getQuestionIcon(),
            ApiClayConstants.HTML_OUTPUT_FORMATS.toTypedArray(),
            settings.defaultHtmlFormat
        )
        if (formatIdx < 0) return
        val htmlFormat = ApiClayConstants.HTML_OUTPUT_FORMATS[formatIdx]

        val selector = Messages.showInputDialog(
            project,
            "Optional CSS selector (X-ApiClay-Html-Selector, leave empty for full page):",
            "CSS Selector (Optional)",
            Messages.getQuestionIcon(),
            "",
            null
        ) ?: return

        val confirm = Messages.showYesNoDialog(
            project,
            "Extract $targetUrl as $htmlFormat (render=${settings.defaultRenderMode}) via /v1/api/apiclay/extract?\n" +
                "Billed per extracted URL plus applicable browser/proxy fees; failed URLs are refunded.",
            "Confirm ApiClay URL Extract",
            "Extract",
            "Cancel",
            Messages.getWarningIcon()
        )
        if (confirm != Messages.YES) return

        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                val client = ApiClaySettingsState.getInstance().createClient()
                val res = client.extractUrl(
                    ExtractUrlRequest(
                        url = targetUrl,
                        proxyConfig = settings.defaultProxyConfig.ifBlank { ApiClayConstants.DEFAULT_PROXY_CONFIG },
                        htmlFormat = htmlFormat,
                        htmlSelector = selector.ifBlank { null },
                        renderMode = settings.defaultRenderMode
                    ),
                    apiKey
                )
                val ext = when (htmlFormat) {
                    "markdown" -> "md"
                    "text" -> "txt"
                    else -> "json"
                }
                SwingUtilities.invokeLater {
                    val vf = LightVirtualFile("apiclay-extract.$ext", res.body)
                    FileEditorManager.getInstance(project).openFile(vf, true)
                }
            } catch (ex: Exception) {
                SwingUtilities.invokeLater {
                    Messages.showErrorDialog(project, ex.message ?: "URL extraction failed", "ApiClay")
                }
            }
        }
    }
}
