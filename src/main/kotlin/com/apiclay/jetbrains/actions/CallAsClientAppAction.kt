package com.apiclay.jetbrains.actions

import com.apiclay.jetbrains.ApiClayConstants
import com.apiclay.jetbrains.ApiClayCredentialStore
import com.apiclay.jetbrains.ApiClaySettingsState
import com.apiclay.jetbrains.ClientAppCallRequest
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.ui.Messages
import com.intellij.testFramework.LightVirtualFile
import javax.swing.SwingUtilities

/**
 * Executes a billed test call as an ApiClay Client App via apiclay_client_app_call,
 * enforcing the app's permission group and rate limits.
 */
class CallAsClientAppAction : AnAction(), DumbAware {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
        if (apiKey == null) {
            Messages.showErrorDialog(
                project,
                "Configure your ApiClay API key in Settings > Tools > ApiClay (PasswordSafe) first.",
                "ApiClay"
            )
            return
        }

        val settings = ApiClaySettingsState.getInstance().state
        val appId = Messages.showInputDialog(
            project,
            "Client App ID (app_...):",
            "Test Call as Client App (1/4)",
            Messages.getQuestionIcon(),
            settings.defaultClientAppId.ifBlank { "app_YOUR_WEB_ID" },
            null
        )?.trim() ?: return

        val vendor = Messages.showInputDialog(
            project,
            "Vendor username:",
            "Test Call as Client App (2/4)",
            Messages.getQuestionIcon(),
            "",
            null
        )?.trim() ?: return

        val routePath = Messages.showInputDialog(
            project,
            "Route path (e.g. search):",
            "Test Call as Client App (3/4)",
            Messages.getQuestionIcon(),
            "",
            null
        )?.trim() ?: return

        val methodIdx = Messages.showChooseDialog(
            project,
            "HTTP Method:",
            "Test Call as Client App (4/4)",
            Messages.getQuestionIcon(),
            ApiClayConstants.HTTP_METHODS.toTypedArray(),
            "GET"
        )
        if (methodIdx < 0) return
        val method = ApiClayConstants.HTTP_METHODS[methodIdx]

        val paramsRaw = Messages.showInputDialog(
            project,
            if (method == "GET") "Optional query parameters JSON object:" else "Optional JSON request body:",
            "Parameters (Optional)",
            Messages.getQuestionIcon(),
            "",
            null
        ) ?: return

        val queryMap = linkedMapOf<String, String>()
        var bodyJson: String? = null
        if (paramsRaw.isNotBlank()) {
            try {
                val parsed = JsonParser.parseString(paramsRaw)
                if (!parsed.isJsonObject) {
                    Messages.showErrorDialog(project, "Parameters must be a JSON object.", "ApiClay")
                    return
                }
                if (method == "GET") {
                    parsed.asJsonObject.entrySet().forEach { (k, v) ->
                        if (!v.isJsonNull) {
                            queryMap[k] = if (v.isJsonPrimitive) v.asString else v.toString()
                        }
                    }
                } else {
                    bodyJson = parsed.asJsonObject.toString()
                }
            } catch (ex: Exception) {
                Messages.showErrorDialog(project, "Parameters must be valid JSON: ${ex.message}", "ApiClay")
                return
            }
        }

        val confirm = Messages.showYesNoDialog(
            project,
            "Execute billed Client App test call ($appId): $method $vendor/${routePath.trimStart('/')}?\n" +
                "Enforces the app's permission group and rate limits.",
            "Confirm Client App Test Call",
            "Run Test Call",
            "Cancel",
            Messages.getWarningIcon()
        )
        if (confirm != Messages.YES) return

        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                val client = ApiClaySettingsState.getInstance().createClient()
                val res = client.callAsClientApp(
                    apiKey,
                    ClientAppCallRequest(
                        appId = appId,
                        vendor = vendor,
                        path = routePath,
                        method = method,
                        query = queryMap,
                        bodyJson = bodyJson
                    )
                )
                val formatted = GsonBuilder().setPrettyPrinting().create().toJson(res)
                SwingUtilities.invokeLater {
                    val vf = LightVirtualFile("apiclay-client-app-call.json", formatted)
                    FileEditorManager.getInstance(project).openFile(vf, true)
                }
            } catch (ex: Exception) {
                SwingUtilities.invokeLater {
                    Messages.showErrorDialog(project, ex.message ?: "Client App call failed", "ApiClay")
                }
            }
        }
    }
}
