package com.apiclay.jetbrains.actions

import com.apiclay.jetbrains.ApiClayClient
import com.apiclay.jetbrains.ApiClayConstants
import com.apiclay.jetbrains.ApiClayCredentialStore
import com.apiclay.jetbrains.ApiClaySettingsState
import com.apiclay.jetbrains.ClientAppCreateRequest
import com.apiclay.jetbrains.ClientAppRouteSpec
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
 * Creates a new ApiClay Client App (web, ios, or android) via apiclay_client_app_create
 * and inserts or copies the returned SDK start_code and call_code.
 */
class CreateClientAppAction : AnAction(), DumbAware {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project
        val editor = e.getData(CommonDataKeys.EDITOR)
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
                promptAndCreate(project, editor, apiKey)
            }
        }
    }

    private fun promptAndCreate(project: Project?, editor: Editor?, apiKey: String) {

        val name = Messages.showInputDialog(
            project,
            "Client App name (1 to 80 characters):",
            "Create ApiClay Client App (1/4)",
            Messages.getQuestionIcon(),
            "My Web App",
            null
        )?.trim() ?: return

        val platformIdx = Messages.showChooseDialog(
            project,
            "Target platform:",
            "Create ApiClay Client App (2/4)",
            Messages.getQuestionIcon(),
            ApiClayConstants.CLIENT_APP_PLATFORMS.toTypedArray(),
            "web"
        )
        if (platformIdx < 0) return
        val platform = ApiClayConstants.CLIENT_APP_PLATFORMS[platformIdx]

        val routesRaw = Messages.showInputDialog(
            project,
            "Allowed routes (comma-separated, e.g. GET recipes/search, POST recipes/save):",
            "Create ApiClay Client App (3/4)",
            Messages.getQuestionIcon(),
            "GET recipes/search",
            null
        ) ?: return

        val routes = try {
            parseRoutesInput(routesRaw)
        } catch (ex: Exception) {
            Messages.showErrorDialog(project, ex.message ?: "Invalid routes", "ApiClay")
            return
        }

        val origins = if (platform == "web") {
            val originsRaw = Messages.showInputDialog(
                project,
                "Optional https:// web origins separated by commas or line breaks (http://localhost works automatically):",
                "Create Client App (4/4)",
                Messages.getQuestionIcon(),
                "",
                null
            ) ?: return
            ApiClayClient.parseStringListInput(originsRaw)
        } else {
            emptyList()
        }

        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                val client = ApiClaySettingsState.getInstance().createClient()
                val created = client.createClientApp(
                    apiKey,
                    ClientAppCreateRequest(
                        name = name,
                        routes = routes,
                        platform = platform,
                        webOrigins = origins
                    )
                )
                val primarySdk = created.sdks?.firstOrNull()
                val snippet = if (primarySdk != null) {
                    val codeBody = listOfNotNull(
                        primarySdk.startCode.takeIf { it.isNotBlank() },
                        primarySdk.callCode?.takeIf { it.isNotBlank() }
                    ).joinToString("\n\n")
                    "// App ID: ${created.appId}\n// Install: ${primarySdk.install}\n$codeBody\n"
                } else {
                    created.appId
                }
                SwingUtilities.invokeLater {
                    if (project != null && editor != null && editor.document.isWritable) {
                        WriteCommandAction.runWriteCommandAction(project) {
                            editor.document.insertString(editor.caretModel.offset, snippet)
                        }
                    } else {
                        CopyPasteManager.getInstance().setContents(StringSelection(snippet))
                    }
                    NotificationGroupManager.getInstance()
                        .getNotificationGroup("ApiClay Notifications")
                        .createNotification(
                            "ApiClay Client App Created",
                            "Created ${created.appId} ($platform). SDK snippet ready.",
                            NotificationType.INFORMATION
                        )
                        .notify(project)
                }
            } catch (ex: Exception) {
                SwingUtilities.invokeLater {
                    Messages.showErrorDialog(project, ex.message ?: "Failed to create Client App", "ApiClay")
                }
            }
        }
    }

    companion object {
        fun parseRoutesInput(raw: String): List<ClientAppRouteSpec> {
            val specs = mutableListOf<ClientAppRouteSpec>()
            for (part in raw.split(Regex("[\\r\\n,]+"))) {
                val trimmed = part.trim()
                if (trimmed.isEmpty()) continue
                val pieces = trimmed.split(Regex("\\s+"))
                val (method, target) = when (pieces.size) {
                    1 -> "GET" to pieces[0]
                    2 -> pieces[0].uppercase() to pieces[1]
                    else -> throw IllegalArgumentException("Invalid route spec \"$trimmed\". Expected \"METHOD vendor/path\".")
                }
                val slash = target.indexOf('/')
                if (slash <= 0 || slash == target.lastIndex) {
                    throw IllegalArgumentException("Invalid route \"$target\". Expected \"vendor/path\".")
                }
                specs.add(
                    ClientAppRouteSpec(
                        vendor = target.substring(0, slash),
                        method = method,
                        path = target.substring(slash + 1)
                    )
                )
            }
            if (specs.isEmpty()) {
                throw IllegalArgumentException("At least one route is required.")
            }
            return specs
        }
    }
}
