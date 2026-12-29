package com.apiclay.jetbrains.actions

import com.apiclay.jetbrains.AccountStatusRequest
import com.apiclay.jetbrains.ApiClayCredentialStore
import com.apiclay.jetbrains.ApiClaySettingsState
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.ui.Messages
import java.awt.datatransfer.StringSelection
import javax.swing.SwingUtilities

/**
 * Fetches live ApiClay account status (/v1/account/status) or pricing catalog (/v1/pricing/catalog)
 * using the buyer API key stored in JetBrains PasswordSafe.
 */
class AccountStatusAction : AnAction(), DumbAware {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project
        val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
        if (apiKey == null) {
            Messages.showErrorDialog(
                project,
                "Configure your ApiClay API key in Settings > Tools > ApiClay (PasswordSafe) first.",
                "ApiClay"
            )
            return
        }

        val choice = Messages.showChooseDialog(
            project,
            "Choose which ApiClay /v1/ REST endpoint to query:",
            "ApiClay Account & Pricing",
            Messages.getQuestionIcon(),
            arrayOf("Account Status (/v1/account/status)", "Pricing Catalog (/v1/pricing/catalog)"),
            "Account Status (/v1/account/status)"
        )
        if (choice < 0) return

        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                val client = ApiClaySettingsState.getInstance().createClient()
                val res = if (choice == 0) {
                    client.getAccountStatus(apiKey, AccountStatusRequest(includeAnalytics = true))
                } else {
                    client.getPricingCatalog(apiKey)
                }
                val formatted = try {
                    GsonBuilder().setPrettyPrinting().create().toJson(JsonParser.parseString(res.body))
                } catch (_: Exception) {
                    res.body
                }
                SwingUtilities.invokeLater {
                    CopyPasteManager.getInstance().setContents(StringSelection(formatted))
                    Messages.showInfoMessage(
                        project,
                        formatted.take(2500) + "\n\n(Full JSON copied to clipboard.)",
                        if (choice == 0) "ApiClay Account Status" else "ApiClay Pricing Catalog"
                    )
                }
            } catch (ex: Exception) {
                SwingUtilities.invokeLater {
                    Messages.showErrorDialog(project, ex.message ?: "Request failed", "ApiClay")
                }
            }
        }
    }
}
