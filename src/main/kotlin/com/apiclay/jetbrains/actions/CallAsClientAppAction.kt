package com.apiclay.jetbrains.actions

import com.apiclay.jetbrains.ApiClayConstants
import com.apiclay.jetbrains.ApiClayCredentialStore
import com.apiclay.jetbrains.ApiClaySettingsState
import com.apiclay.jetbrains.ClientAppCallRequest
import com.apiclay.jetbrains.ClientAppOut
import com.apiclay.jetbrains.ClientAppRouteSpec
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.testFramework.LightVirtualFile
import javax.swing.SwingUtilities

/**
 * Executes a live test call as an ApiClay Client App, enforcing the app's
 * permission group and rate limits.
 */
class CallAsClientAppAction : AnAction(), DumbAware {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        ApplicationManager.getApplication().executeOnPooledThread {
            val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
            if (apiKey == null) {
                SwingUtilities.invokeLater {
                    Messages.showErrorDialog(
                        project,
                        "Configure your ApiClay API key in Settings > Tools > ApiClay (PasswordSafe) first.",
                        "ApiClay"
                    )
                }
                return@executeOnPooledThread
            }
            val apps = try {
                ApiClaySettingsState.getInstance().createClient().listAllClientApps(apiKey).apps.orEmpty()
            } catch (_: Exception) {
                emptyList()
            }
            SwingUtilities.invokeLater {
                promptAndCall(project, apiKey, apps)
            }
        }
    }

    private fun promptAndCall(project: Project, apiKey: String, apps: List<ClientAppOut>) {
        val settings = ApiClaySettingsState.getInstance().state
        var selectedApp: ClientAppOut? = null
        val appId = if (apps.isNotEmpty()) {
            val options = apps.map { "${it.name.ifBlank { it.appId }} (${it.platform}) - ${it.appId}" } + "Enter Client App ID manually..."
            val idx = Messages.showChooseDialog(
                project,
                "Select a Client App:",
                "Test Call as Client App (1/4)",
                Messages.getQuestionIcon(),
                options.toTypedArray(),
                options[0]
            )
            if (idx < 0) return
            if (idx < apps.size) {
                selectedApp = apps[idx]
                apps[idx].appId
            } else {
                Messages.showInputDialog(
                    project,
                    "Public Client App ID (app_...):",
                    "Test Call as Client App (1/4)",
                    Messages.getQuestionIcon(),
                    settings.defaultClientAppId.ifBlank { "app_YOUR_WEB_ID" },
                    null
                )?.trim() ?: return
            }
        } else {
            Messages.showInputDialog(
                project,
                "Public Client App ID (app_...):",
                "Test Call as Client App (1/4)",
                Messages.getQuestionIcon(),
                settings.defaultClientAppId.ifBlank { "app_YOUR_WEB_ID" },
                null
            )?.trim() ?: return
        }

        val preloadedRoutes = selectedApp?.routes.orEmpty()
        if (preloadedRoutes.isNotEmpty()) {
            promptRouteAndExecute(project, apiKey, appId, preloadedRoutes)
        } else {
            ApplicationManager.getApplication().executeOnPooledThread {
                val fetchedRoutes = try {
                    ApiClaySettingsState.getInstance().createClient()
                        .listClientApps(apiKey, appId = appId)
                        .app?.routes.orEmpty()
                } catch (_: Exception) {
                    emptyList()
                }
                SwingUtilities.invokeLater {
                    promptRouteAndExecute(project, apiKey, appId, fetchedRoutes)
                }
            }
        }
    }

    private fun promptRouteAndExecute(
        project: Project,
        apiKey: String,
        appId: String,
        allowedRoutes: List<ClientAppRouteSpec>
    ) {
        var vendor: String
        var routePath: String
        var method: String

        if (allowedRoutes.isNotEmpty()) {
            val routeLabels = allowedRoutes.map { r ->
                "${r.method.uppercase()} ${r.vendor}/${r.path.trimStart('/')}"
            } + "Enter custom route..."
            val rIdx = Messages.showChooseDialog(
                project,
                "Select an allowed route for $appId:",
                "Test Call as Client App (2/4)",
                Messages.getQuestionIcon(),
                routeLabels.toTypedArray(),
                routeLabels[0]
            )
            if (rIdx < 0) return
            if (rIdx < allowedRoutes.size) {
                val picked = allowedRoutes[rIdx]
                vendor = picked.vendor
                routePath = picked.path
                method = picked.method.uppercase().takeIf { it in ApiClayConstants.HTTP_METHODS } ?: "GET"
            } else {
                vendor = Messages.showInputDialog(project, "Vendor username:", "Test Call as Client App", Messages.getQuestionIcon(), "", null)?.trim() ?: return
                routePath = Messages.showInputDialog(project, "Route path (e.g. search):", "Test Call as Client App", Messages.getQuestionIcon(), "", null)?.trim() ?: return
                val mIdx = Messages.showChooseDialog(project, "HTTP method:", "Test Call as Client App", Messages.getQuestionIcon(), ApiClayConstants.HTTP_METHODS.toTypedArray(), "GET")
                if (mIdx < 0) return
                method = ApiClayConstants.HTTP_METHODS[mIdx]
            }
        } else {
            vendor = Messages.showInputDialog(
                project,
                "Vendor username:",
                "Test Call as Client App (2/4)",
                Messages.getQuestionIcon(),
                "",
                null
            )?.trim() ?: return

            routePath = Messages.showInputDialog(
                project,
                "Route path (e.g. search):",
                "Test Call as Client App (3/4)",
                Messages.getQuestionIcon(),
                "",
                null
            )?.trim() ?: return

            val methodIdx = Messages.showChooseDialog(
                project,
                "HTTP method:",
                "Test Call as Client App (4/4)",
                Messages.getQuestionIcon(),
                ApiClayConstants.HTTP_METHODS.toTypedArray(),
                "GET"
            )
            if (methodIdx < 0) return
            method = ApiClayConstants.HTTP_METHODS[methodIdx]
        }

        val isGet = method == "GET"
        val fieldLabel = if (isGet) "Query parameters" else "Request body"
        val paramsRaw = Messages.showInputDialog(
            project,
            if (isGet) "Optional query parameters JSON object:" else "Optional JSON request body object:",
            "$fieldLabel (Optional)",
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
                    Messages.showErrorDialog(project, "$fieldLabel must be a JSON object (for example {\"q\": \"example\"}).", "ApiClay")
                    return
                }
                if (isGet) {
                    parsed.asJsonObject.entrySet().forEach { (k, v) ->
                        if (!v.isJsonNull) {
                            queryMap[k] = if (v.isJsonPrimitive) v.asString else v.toString()
                        }
                    }
                } else {
                    bodyJson = parsed.asJsonObject.toString()
                }
            } catch (_: Exception) {
                Messages.showErrorDialog(
                    project,
                    "$fieldLabel must be valid JSON. Check for unescaped quotes or line breaks inside string values.",
                    "ApiClay"
                )
                return
            }
        }

        val confirm = Messages.showYesNoDialog(
            project,
            "Run live Client App test call ($appId): $method $vendor/${routePath.trimStart('/')}?\n" +
                "Enforces the app's permission group and rate limits. Uses credits.",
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
