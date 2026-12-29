package com.apiclay.jetbrains.actions

import com.apiclay.jetbrains.ApiClayClient
import com.apiclay.jetbrains.ApiClayConstants
import com.apiclay.jetbrains.ApiClayCredentialStore
import com.apiclay.jetbrains.ApiClaySettingsState
import com.apiclay.jetbrains.ExtractUrlRequest
import com.apiclay.jetbrains.OwnProxyCredentials
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.wm.WindowManager
import com.intellij.testFramework.LightVirtualFile
import java.io.File
import java.nio.file.Files
import javax.swing.JFileChooser
import javax.swing.SwingUtilities

/**
 * Extracts structured Markdown, JSON, or text from a public URL.
 */
class ExtractUrlAction : AnAction(), DumbAware {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        ApplicationManager.getApplication().executeOnPooledThread {
            val store = ApiClayCredentialStore.getInstance()
            val apiKey = store.getApiKey()
            val savedOwnProxy = if (apiKey != null) store.getOwnProxy() else null
            SwingUtilities.invokeLater {
                if (apiKey == null) {
                    Messages.showErrorDialog(
                        project,
                        "Configure your ApiClay API key in Settings -> Tools -> ApiClay (PasswordSafe) first.",
                        "ApiClay"
                    )
                    return@invokeLater
                }
                promptAndExtract(project, apiKey, savedOwnProxy)
            }
        }
    }

    private fun promptAndExtract(project: Project, apiKey: String, savedOwnProxy: OwnProxyCredentials?) {
        val settings = ApiClaySettingsState.getInstance().state
        val targetUrl = Messages.showInputDialog(
            project,
            "Enter the public http:// or https:// webpage URL to extract.\nRequests time out after 30s; use Websets for slow pages or large batches:",
            "Extract Webpage URL",
            Messages.getQuestionIcon(),
            "https://example.com",
            null
        ) ?: return

        val extractFormats = ApiClayConstants.HTML_OUTPUT_FORMATS + listOf("screenshot", "screenshot_full", "pdf")
        val formatIdx = Messages.showChooseDialog(
            project,
            "Output format (Header X-ApiClay-Html):",
            "Output Format",
            Messages.getQuestionIcon(),
            extractFormats.toTypedArray(),
            settings.defaultHtmlFormat
        )
        if (formatIdx < 0) return
        val htmlFormat = extractFormats[formatIdx]

        val selector = Messages.showInputDialog(
            project,
            "Optional CSS selector to scope extracted content (Header X-ApiClay-Html-Selector; leave empty for full page):",
            "CSS Selector (Optional)",
            Messages.getQuestionIcon(),
            "",
            null
        ) ?: return

        val resolvedProxy = if (savedOwnProxy != null) {
            val proxyChoice = Messages.showChooseDialog(
                project,
                "Choose proxy option (Header X-Proxy-Config):",
                "Proxy Option",
                Messages.getQuestionIcon(),
                arrayOf(
                    "Default ApiClay managed proxy",
                    "Use my own proxy (${savedOwnProxy.hostname}, from PasswordSafe)"
                ),
                "Default ApiClay managed proxy"
            )
            if (proxyChoice < 0) return
            if (proxyChoice == 1) {
                ApiClayClient.attachOwnProxyIfHostMatches(null, savedOwnProxy, true)!!
            } else {
                settings.defaultProxyConfig.ifBlank { ApiClayConstants.DEFAULT_PROXY_CONFIG }
            }
        } else {
            settings.defaultProxyConfig.ifBlank { ApiClayConstants.DEFAULT_PROXY_CONFIG }
        }

        val confirm = Messages.showYesNoDialog(
            project,
            "Extract $targetUrl as $htmlFormat (render: ${settings.defaultRenderMode})?\n" +
                "Uses credits per extracted URL plus applicable browser/proxy fees; failed URLs are refunded.",
            "Confirm Webpage Extract",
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
                        proxyConfig = resolvedProxy,
                        htmlFormat = htmlFormat,
                        htmlSelector = selector.ifBlank { null },
                        renderMode = settings.defaultRenderMode
                    ),
                    apiKey
                )
                SwingUtilities.invokeLater {
                    if (res.isBinary && res.bodyBytes != null) {
                        val ext = ApiClayClient.inferBinaryExtension(res.contentType)
                        val defaultDir = project.basePath?.let { File(it) }
                            ?: File(System.getProperty("user.home"), "Downloads")
                        val parentFrame = WindowManager.getInstance().getFrame(project)
                        val chooser = JFileChooser(defaultDir).apply {
                            dialogTitle = "Save Binary Extract Response"
                            selectedFile = File(defaultDir, "apiclay-extract.$ext")
                        }
                        if (chooser.showSaveDialog(parentFrame) == JFileChooser.APPROVE_OPTION) {
                            val targetPath = chooser.selectedFile.toPath()
                            val bytesToSave = res.bodyBytes
                            ApplicationManager.getApplication().executeOnPooledThread {
                                try {
                                    targetPath.parent?.let { Files.createDirectories(it) }
                                    Files.write(targetPath, bytesToSave)
                                    SwingUtilities.invokeLater {
                                        Messages.showInfoMessage(
                                            project,
                                            "Saved binary response (${bytesToSave.size} bytes) to $targetPath.",
                                            "ApiClay"
                                        )
                                    }
                                } catch (saveEx: Exception) {
                                    SwingUtilities.invokeLater {
                                        Messages.showErrorDialog(
                                            project,
                                            saveEx.message ?: "Failed to save binary response",
                                            "ApiClay"
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        val ext = when (htmlFormat) {
                            "markdown" -> "md"
                            "text" -> "txt"
                            else -> "json"
                        }
                        val vf = LightVirtualFile("apiclay-extract.$ext", res.body)
                        FileEditorManager.getInstance(project).openFile(vf, true)
                    }
                }
            } catch (ex: Exception) {
                SwingUtilities.invokeLater {
                    Messages.showErrorDialog(project, ex.message ?: "URL extraction failed", "ApiClay")
                }
            }
        }
    }
}
