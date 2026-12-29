package com.apiclay.jetbrains.actions

import com.apiclay.jetbrains.ApiClayConstants
import com.apiclay.jetbrains.ApiClayCredentialStore
import com.apiclay.jetbrains.ApiClaySettingsState
import com.apiclay.jetbrains.ImportSpecRequest
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.testFramework.LightVirtualFile
import java.awt.datatransfer.StringSelection
import javax.swing.SwingUtilities

/**
 * Parses a cURL command, OpenAPI/Swagger spec, Postman collection, HAR file, or Chrome Recorder
 * export into route drafts (free; nothing is called or saved) and opens the full JSON in an editor tab.
 */
class ImportSpecAction : AnAction(), DumbAware {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project
        val editor = e.getData(CommonDataKeys.EDITOR)
        val initialContent = editor?.selectionModel?.selectedText?.takeIf { it.isNotBlank() }
            ?: editor?.document?.text?.takeIf { it.isNotBlank() && it.length <= 50_000 }
            ?: ""

        ApplicationManager.getApplication().executeOnPooledThread {
            val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
            SwingUtilities.invokeLater {
                if (apiKey == null) {
                    Messages.showErrorDialog(
                        project,
                        "Configure your ApiClay API key in Settings > Tools > ApiClay (PasswordSafe) first.",
                        "ApiClay"
                    )
                    return@invokeLater
                }
                promptAndImport(project, apiKey, initialContent)
            }
        }
    }

    private fun promptAndImport(project: Project?, apiKey: String, initialContent: String) {

        val kindIdx = Messages.showChooseDialog(
            project,
            "Spec format:",
            "Import API Spec into Route Drafts (1/2)",
            Messages.getQuestionIcon(),
            ApiClayConstants.IMPORT_KINDS.toTypedArray(),
            "auto"
        )
        if (kindIdx < 0) return
        val kind = ApiClayConstants.IMPORT_KINDS[kindIdx]

        val content = if (initialContent.isNotBlank()) {
            initialContent
        } else {
            Messages.showMultilineInputDialog(
                project,
                "Paste cURL, OpenAPI/Swagger, Postman, HAR, or Chrome Recorder text (free; nothing is called or saved):",
                "Import API Spec into Route Drafts (2/2)",
                "",
                Messages.getQuestionIcon(),
                null
            ) ?: return
        }

        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                val client = ApiClaySettingsState.getInstance().createClient()
                val res = client.restImportSpec(apiKey, ImportSpecRequest(content = content, kind = kind))
                val formatted = try {
                    GsonBuilder().setPrettyPrinting().create().toJson(JsonParser.parseString(res.body))
                } catch (_: Exception) {
                    res.body
                }
                SwingUtilities.invokeLater {
                    CopyPasteManager.getInstance().setContents(StringSelection(formatted))
                    if (project != null) {
                        val vf = LightVirtualFile("apiclay-route-drafts.json", formatted)
                        FileEditorManager.getInstance(project).openFile(vf, true)
                    } else {
                        Messages.showInfoMessage(
                            null,
                            "Full route drafts JSON copied to clipboard.",
                            "Imported Route Drafts"
                        )
                    }
                }
            } catch (ex: Exception) {
                SwingUtilities.invokeLater {
                    Messages.showErrorDialog(project, ex.message ?: "Import failed", "ApiClay")
                }
            }
        }
    }
}
