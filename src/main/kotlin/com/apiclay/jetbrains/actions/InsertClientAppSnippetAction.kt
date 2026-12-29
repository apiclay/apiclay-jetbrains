package com.apiclay.jetbrains.actions

import com.apiclay.jetbrains.ApiClayConstants
import com.apiclay.jetbrains.ApiClayCredentialStore
import com.apiclay.jetbrains.ApiClaySettingsState
import com.apiclay.jetbrains.ClientAppOut
import com.apiclay.jetbrains.ClientAppRouteSpec
import com.apiclay.jetbrains.SnippetGenerator
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import java.awt.datatransfer.StringSelection
import javax.swing.SwingUtilities

/**
 * Inserts a browser-safe @apiclay/web Client App snippet into the current editor
 * (or copies it to clipboard). Refuses secret apiclay_* buyer keys.
 */
class InsertClientAppSnippetAction : AnAction(), DumbAware {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project
        val editor = e.getData(CommonDataKeys.EDITOR)
        ApplicationManager.getApplication().executeOnPooledThread {
            val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
            val apps = if (apiKey != null) {
                try {
                    ApiClaySettingsState.getInstance().createClient().listAllClientApps(apiKey).apps.orEmpty()
                } catch (_: Exception) {
                    emptyList()
                }
            } else {
                emptyList()
            }
            SwingUtilities.invokeLater {
                promptAndInsert(project, editor, apiKey, apps)
            }
        }
    }

    private fun promptAndInsert(project: Project?, editor: Editor?, apiKey: String?, apps: List<ClientAppOut>) {
        val settings = ApiClaySettingsState.getInstance().state
        var selectedApp: ClientAppOut? = null

        val appId = if (apps.isNotEmpty()) {
            val options = apps.map { "${it.name.ifBlank { it.appId }} (${it.platform}) - ${it.appId}" } + "Enter public App ID manually..."
            val idx = Messages.showChooseDialog(
                project,
                "Select a Client App:",
                "Insert @apiclay/web Snippet (1/3)",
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
                    "Public Client App ID (app_...) from https://apiclay.com/dashboard/client-apps.\nNever paste a secret apiclay_* API key here:",
                    "Insert @apiclay/web Snippet (1/3)",
                    Messages.getQuestionIcon(),
                    settings.defaultClientAppId.ifBlank { "app_YOUR_WEB_ID" },
                    null
                ) ?: return
            }
        } else {
            Messages.showInputDialog(
                project,
                "Public Client App ID (app_...) from https://apiclay.com/dashboard/client-apps.\nNever paste a secret apiclay_* API key here:",
                "Insert @apiclay/web Snippet (1/3)",
                Messages.getQuestionIcon(),
                settings.defaultClientAppId.ifBlank { "app_YOUR_WEB_ID" },
                null
            ) ?: return
        }

        val existingRoutes = selectedApp?.routes.orEmpty()
        if (existingRoutes.isNotEmpty() || apiKey == null) {
            promptRouteAndGenerate(project, editor, appId, existingRoutes)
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
                    promptRouteAndGenerate(project, editor, appId, fetchedRoutes)
                }
            }
        }
    }

    private fun promptRouteAndGenerate(
        project: Project?,
        editor: Editor?,
        appId: String,
        routes: List<ClientAppRouteSpec>
    ) {
        val settings = ApiClaySettingsState.getInstance().state
        val firstRoute = routes.firstOrNull()
        val vendor = Messages.showInputDialog(
            project,
            "Vendor username:",
            "Insert @apiclay/web Snippet (2/3)",
            Messages.getQuestionIcon(),
            firstRoute?.vendor.orEmpty(),
            null
        ) ?: return

        val routePath = Messages.showInputDialog(
            project,
            "Route path (e.g. search or v1/items):",
            "Insert @apiclay/web Snippet (3/3)",
            Messages.getQuestionIcon(),
            firstRoute?.path.orEmpty(),
            null
        ) ?: return

        val defaultMethod = firstRoute?.method?.uppercase()?.takeIf { it in ApiClayConstants.HTTP_METHODS } ?: "GET"
        val methodIdx = Messages.showChooseDialog(
            project,
            "HTTP method:",
            "Select HTTP Method",
            Messages.getQuestionIcon(),
            ApiClayConstants.HTTP_METHODS.toTypedArray(),
            defaultMethod
        )
        if (methodIdx < 0) return
        val method = ApiClayConstants.HTTP_METHODS[methodIdx]

        try {
            val snippet = SnippetGenerator.generateClientAppSnippet(
                appId = appId,
                vendor = vendor,
                routePath = routePath,
                method = method,
                baseUrl = settings.baseUrl
            )
            if (project != null && editor != null && editor.document.isWritable) {
                WriteCommandAction.runWriteCommandAction(project) {
                    editor.document.insertString(editor.caretModel.offset, snippet)
                }
                NotificationGroupManager.getInstance()
                    .getNotificationGroup("ApiClay Notifications")
                    .createNotification("ApiClay", "Inserted @apiclay/web Client App snippet.", NotificationType.INFORMATION)
                    .notify(project)
            } else {
                CopyPasteManager.getInstance().setContents(StringSelection(snippet))
                NotificationGroupManager.getInstance()
                    .getNotificationGroup("ApiClay Notifications")
                    .createNotification("ApiClay", "Copied @apiclay/web Client App snippet to clipboard.", NotificationType.INFORMATION)
                    .notify(project)
            }
        } catch (ex: Exception) {
            Messages.showErrorDialog(project, ex.message ?: "Failed to generate Client App snippet", "ApiClay")
        }
    }
}
