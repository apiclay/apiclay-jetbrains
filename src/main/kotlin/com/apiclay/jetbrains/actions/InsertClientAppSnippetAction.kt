package com.apiclay.jetbrains.actions

import com.apiclay.jetbrains.ApiClayConstants
import com.apiclay.jetbrains.ApiClaySettingsState
import com.apiclay.jetbrains.SnippetGenerator
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.ui.Messages
import java.awt.datatransfer.StringSelection

/**
 * Inserts a browser-safe @apiclay/web Client App snippet into the current editor
 * (or copies it to clipboard). Refuses secret apiclay_* buyer keys.
 */
class InsertClientAppSnippetAction : AnAction(), DumbAware {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project
        val settings = ApiClaySettingsState.getInstance().state

        val appId = Messages.showInputDialog(
            project,
            "Public Client App ID (app_...) from https://apiclay.com/dashboard/client-apps.\nNever paste a secret apiclay_* API key here:",
            "Insert @apiclay/web Client App Snippet (1/3)",
            Messages.getQuestionIcon(),
            settings.defaultClientAppId.ifBlank { "app_YOUR_WEB_ID" },
            null
        ) ?: return

        val vendor = Messages.showInputDialog(
            project,
            "ApiClay vendor username:",
            "Insert @apiclay/web Client App Snippet (2/3)",
            Messages.getQuestionIcon(),
            "",
            null
        ) ?: return

        val routePath = Messages.showInputDialog(
            project,
            "Route path (e.g. search or v1/items):",
            "Insert @apiclay/web Client App Snippet (3/3)",
            Messages.getQuestionIcon(),
            "",
            null
        ) ?: return

        val methodIdx = Messages.showChooseDialog(
            project,
            "HTTP Method:",
            "Select HTTP Method",
            Messages.getQuestionIcon(),
            ApiClayConstants.HTTP_METHODS.toTypedArray(),
            "GET"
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
            val editor = e.getData(CommonDataKeys.EDITOR)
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
