package com.apiclay.jetbrains.actions

import com.apiclay.jetbrains.AccountStatusRequest
import com.apiclay.jetbrains.ApiClayClient
import com.apiclay.jetbrains.ApiClayCredentialStore
import com.apiclay.jetbrains.ApiClaySettingsState
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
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
 * Fetches live account status or proxy/browser pricing using the buyer API key
 * stored in JetBrains PasswordSafe and opens the full JSON in an editor tab.
 */
class AccountStatusAction : AnAction(), DumbAware {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project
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
                promptAndFetch(project, apiKey)
            }
        }
    }

    private fun promptAndFetch(project: Project?, apiKey: String) {

        val choice = Messages.showChooseDialog(
            project,
            "Choose what to inspect:",
            "Account Status & Pricing",
            Messages.getQuestionIcon(),
            arrayOf("Account Status & Balance", "Pricing & Proxy Catalog"),
            "Account Status & Balance"
        )
        if (choice < 0) return

        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                val client = ApiClaySettingsState.getInstance().createClient()
                val res = if (choice == 0) {
                    client.getAccountStatus(apiKey, AccountStatusRequest(includeAnalytics = true, days = 7))
                } else {
                    client.getPricingCatalog(apiKey)
                }
                val formatted = try {
                    val parsed = ApiClayClient.formatUnixTimestampsDeep(JsonParser.parseString(res.body))
                    GsonBuilder().setPrettyPrinting().create().toJson(parsed)
                } catch (_: Exception) {
                    res.body
                }
                SwingUtilities.invokeLater {
                    CopyPasteManager.getInstance().setContents(StringSelection(formatted))
                    if (project != null) {
                        val fileName = if (choice == 0) "apiclay-account-status.json" else "apiclay-pricing-catalog.json"
                        val vf = LightVirtualFile(fileName, formatted)
                        FileEditorManager.getInstance(project).openFile(vf, true)
                    } else {
                        Messages.showInfoMessage(
                            null,
                            "Full JSON copied to clipboard.",
                            if (choice == 0) "Account Status" else "Pricing Catalog"
                        )
                    }
                }
            } catch (ex: Exception) {
                SwingUtilities.invokeLater {
                    Messages.showErrorDialog(project, ex.message ?: "Request failed", "ApiClay")
                }
            }
        }
    }
}
