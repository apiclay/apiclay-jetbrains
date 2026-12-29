package com.apiclay.jetbrains.actions

import com.apiclay.jetbrains.ApiClaySettingsState
import com.apiclay.jetbrains.SnippetGenerator
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.ui.Messages
import java.awt.datatransfer.StringSelection
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * Exports a secret-free ApiClay Streamable HTTP MCP configuration pointing to
 * https://api.apiclay.com/v1/mcp and referencing APICLAY_API_KEY via environment variable.
 */
class ExportMcpConfigAction : AnAction(), DumbAware {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project
        val baseUrl = ApiClaySettingsState.getInstance().state.baseUrl

        val options = arrayOf(
            "Copy JetBrains AI Assistant MCP JSON",
            "Write .mcp.json to Project Root",
            "Copy Cursor MCP JSON"
        )
        val choice = Messages.showChooseDialog(
            project,
            "Choose how to export ApiClay's MCP server config (https://api.apiclay.com/v1/mcp).\n" +
                "No API keys are written - the exported config references APICLAY_API_KEY from your environment.",
            "Export ApiClay MCP Config",
            Messages.getInformationIcon(),
            options,
            options[0]
        )
        if (choice < 0) return

        try {
            when (choice) {
                0 -> {
                    val json = SnippetGenerator.generateMcpConfigJson(
                        SnippetGenerator.McpExportTarget.JETBRAINS_AI,
                        baseUrl
                    )
                    CopyPasteManager.getInstance().setContents(StringSelection(json))
                    notify(project, "Copied JetBrains AI Assistant MCP config to clipboard. Set APICLAY_API_KEY in your environment.")
                }
                1 -> {
                    val basePath = project?.basePath
                    if (basePath.isNullOrBlank()) {
                        Messages.showErrorDialog(project, "No open project directory found to write .mcp.json.", "ApiClay")
                        return
                    }
                    val targetFile = Path.of(basePath, ".mcp.json")
                    if (Files.exists(targetFile)) {
                        val overwrite = Messages.showYesNoDialog(
                            project,
                            ".mcp.json already exists at $targetFile. Overwrite it?",
                            "Overwrite .mcp.json",
                            Messages.getQuestionIcon()
                        )
                        if (overwrite != Messages.YES) return
                    }
                    val json = SnippetGenerator.generateMcpConfigJson(
                        SnippetGenerator.McpExportTarget.PROJECT_MCP_JSON,
                        baseUrl
                    )
                    Files.writeString(targetFile, "$json\n", StandardCharsets.UTF_8)
                    notify(project, "Wrote secret-free .mcp.json to $targetFile (uses APICLAY_API_KEY env var).")
                }
                2 -> {
                    val json = SnippetGenerator.generateMcpConfigJson(
                        SnippetGenerator.McpExportTarget.CURSOR,
                        baseUrl
                    )
                    CopyPasteManager.getInstance().setContents(StringSelection(json))
                    notify(project, "Copied Cursor MCP config to clipboard. Set APICLAY_API_KEY in your environment.")
                }
            }
        } catch (ex: Exception) {
            Messages.showErrorDialog(project, ex.message ?: "Failed to export MCP config", "ApiClay")
        }
    }

    private fun notify(project: com.intellij.openapi.project.Project?, message: String) {
        NotificationGroupManager.getInstance()
            .getNotificationGroup("ApiClay Notifications")
            .createNotification("ApiClay MCP", message, NotificationType.INFORMATION)
            .notify(project)
    }
}
