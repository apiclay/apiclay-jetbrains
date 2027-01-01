package com.apiclay.jetbrains.ui

import com.apiclay.jetbrains.ApiClayClient
import com.apiclay.jetbrains.ApiClayConstants
import com.apiclay.jetbrains.ApiClayCredentialStore
import com.apiclay.jetbrains.ApiClayException
import com.apiclay.jetbrains.ApiClaySettingsConfigurable
import com.apiclay.jetbrains.ApiClaySettingsState
import com.apiclay.jetbrains.CallRouteRequest
import com.apiclay.jetbrains.ClientAppAddRequest
import com.apiclay.jetbrains.ClientAppCallRequest
import com.apiclay.jetbrains.ClientAppCreateRequest
import com.apiclay.jetbrains.ClientAppOut
import com.apiclay.jetbrains.ClientAppUpdateRequest
import com.apiclay.jetbrains.ClientAppsListOutput
import com.apiclay.jetbrains.McpDescribeOutput
import com.apiclay.jetbrains.McpRouteOut
import com.apiclay.jetbrains.McpSearchItem
import com.apiclay.jetbrains.MonitorCreateRequest
import com.apiclay.jetbrains.MonitorSchedule
import com.apiclay.jetbrains.MonitorTarget
import com.apiclay.jetbrains.MonitorWebhook
import com.apiclay.jetbrains.SnippetGenerator
import com.apiclay.jetbrains.actions.CreateClientAppAction
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogBuilder
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.JBSplitter
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.ui.content.ContentFactory
import com.intellij.util.ui.FormBuilder
import java.awt.BorderLayout
import java.awt.Component
import java.awt.FlowLayout
import java.awt.datatransfer.StringSelection
import java.io.File
import java.nio.file.Files
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JFileChooser
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities

class ApiClayToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val factory = ContentFactory.getInstance()
        val explorerPanel = ApiClayExplorerPanel(project)
        val explorerContent = factory.createContent(explorerPanel, "API Explorer", false)
        toolWindow.contentManager.addContent(explorerContent)

        val clientAppsPanel = ApiClayClientAppsPanel(project)
        val clientAppsContent = factory.createContent(clientAppsPanel, "Client Apps", false)
        toolWindow.contentManager.addContent(clientAppsContent)

        val opsPanel = ApiClayAccountOpsPanel(project)
        val opsContent = factory.createContent(opsPanel, "Account & Ops", false)
        toolWindow.contentManager.addContent(opsContent)
    }
}

private class ApiClayExplorerPanel(private val project: Project) : JPanel(BorderLayout(8, 8)) {
    private val searchField = JBTextField().apply {
        emptyText.text = "Search marketplace APIs (e.g. weather, finance, jobs)..."
    }
    private val searchButton = JButton("Search")
    private val settingsButton = JButton("Settings")
    private val statusLabel = JBLabel("Enter a query and click Search (free discovery).")

    private val vendorListModel = DefaultListModel<McpSearchItem>()
    private val vendorList = JBList(vendorListModel).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>?,
                value: Any?,
                index: Int,
                isSelected: Boolean,
                cellHasFocus: Boolean
            ): Component {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                if (value is McpSearchItem) {
                    val trialText = if (value.pricing.trialRequests > 0) " · ${value.pricing.trialRequests} trial" else ""
                    text = "${value.title.ifBlank { value.vendor }} (${value.vendor}) - ${value.pricing.creditsPerCall} cr/call$trialText"
                }
                return this
            }
        }
    }

    private val routeListModel = DefaultListModel<McpRouteOut>()
    private val routeList = JBList(routeListModel).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>?,
                value: Any?,
                index: Int,
                isSelected: Boolean,
                cellHasFocus: Boolean
            ): Component {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                if (value is McpRouteOut) {
                    val suffix = value.name?.takeIf { it.isNotBlank() }?.let { " - $it" } ?: ""
                    text = "${value.method.uppercase()} ${value.path}$suffix"
                }
                return this
            }
        }
    }

    private val detailsArea = JBTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
    }

    private val insertClientAppButton = JButton("Insert @apiclay/web Snippet").apply { isEnabled = false }
    private val copyCurlButton = JButton("Copy cURL").apply { isEnabled = false }
    private val callRouteButton = JButton("Call Route...").apply { isEnabled = false }

    private var currentDescribe: McpDescribeOutput? = null

    init {
        val topBar = JPanel(BorderLayout(6, 0)).apply {
            add(searchField, BorderLayout.CENTER)
            val controls = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
                add(searchButton)
                add(settingsButton)
            }
            add(controls, BorderLayout.EAST)
        }

        val headerPanel = JPanel(BorderLayout(0, 4)).apply {
            add(topBar, BorderLayout.NORTH)
            add(statusLabel, BorderLayout.SOUTH)
        }

        val listsSplitter = JBSplitter(true, 0.5f).apply {
            firstComponent = JBScrollPane(vendorList)
            secondComponent = JBScrollPane(routeList)
        }

        val actionBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4)).apply {
            add(insertClientAppButton)
            add(copyCurlButton)
            add(callRouteButton)
        }

        val detailsPanel = JPanel(BorderLayout(0, 4)).apply {
            add(JBScrollPane(detailsArea), BorderLayout.CENTER)
            add(actionBar, BorderLayout.SOUTH)
        }

        val mainSplitter = JBSplitter(true, 0.55f).apply {
            firstComponent = listsSplitter
            secondComponent = detailsPanel
        }

        add(headerPanel, BorderLayout.NORTH)
        add(mainSplitter, BorderLayout.CENTER)

        wireListeners()
    }

    private fun wireListeners() {
        searchButton.addActionListener { runSearch() }
        searchField.addActionListener { runSearch() }
        settingsButton.addActionListener {
            ShowSettingsUtil.getInstance().showSettingsDialog(project, ApiClaySettingsConfigurable::class.java)
        }

        vendorList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) {
                val selected = vendorList.selectedValue
                if (selected != null) {
                    loadVendorDetails(selected.vendor)
                }
            }
        }

        routeList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) {
                val route = routeList.selectedValue
                val desc = currentDescribe
                val hasRoute = route != null && desc != null
                insertClientAppButton.isEnabled = hasRoute
                copyCurlButton.isEnabled = hasRoute
                callRouteButton.isEnabled = hasRoute
                if (route != null && desc != null) {
                    detailsArea.text = formatRouteDetails(desc, route)
                    detailsArea.caretPosition = 0
                }
            }
        }

        insertClientAppButton.addActionListener {
            val desc = currentDescribe ?: return@addActionListener
            val currentRoute = routeList.selectedValue ?: return@addActionListener
            val method = currentRoute.method.uppercase().takeIf { it in com.apiclay.jetbrains.ApiClayConstants.HTTP_METHODS } ?: "GET"
            val settings = ApiClaySettingsState.getInstance().state
            val defaultAppId = settings.defaultClientAppId.ifBlank { "app_YOUR_WEB_ID" }
            val appId = Messages.showInputDialog(
                project,
                "Enter your public Client App ID (app_...) from https://apiclay.com/dashboard/client-apps (never enter a secret apiclay_* key):",
                "Insert @apiclay/web Snippet",
                Messages.getQuestionIcon(),
                defaultAppId,
                null
            ) ?: return@addActionListener

            try {
                val snippet = SnippetGenerator.generateClientAppSnippet(
                    appId = appId,
                    vendor = desc.vendor,
                    routePath = currentRoute.path,
                    method = method,
                    baseUrl = settings.baseUrl
                )
                insertIntoEditorOrClipboard(snippet)
            } catch (ex: Exception) {
                Messages.showErrorDialog(project, ex.message ?: "Failed to generate snippet", "ApiClay")
            }
        }

        copyCurlButton.addActionListener {
            val desc = currentDescribe ?: return@addActionListener
            val currentRoute = routeList.selectedValue ?: return@addActionListener
            val method = currentRoute.method.uppercase().takeIf { it in com.apiclay.jetbrains.ApiClayConstants.HTTP_METHODS } ?: "GET"
            val settings = ApiClaySettingsState.getInstance().state
            try {
                val curl = SnippetGenerator.generateCurlSnippet(
                    vendor = desc.vendor,
                    routePath = currentRoute.path,
                    method = method,
                    baseUrl = settings.baseUrl
                )
                CopyPasteManager.getInstance().setContents(StringSelection(curl))
                statusLabel.text = "Copied cURL snippet for ${desc.vendor}/${currentRoute.path.trimStart('/')}."
            } catch (ex: Exception) {
                Messages.showErrorDialog(project, ex.message ?: "Failed to generate cURL", "ApiClay")
            }
        }

        callRouteButton.addActionListener {
            val desc = currentDescribe ?: return@addActionListener
            val route = routeList.selectedValue ?: return@addActionListener
            executeSelectedRoute(desc, route)
        }
    }

    private fun runSearch() {
        val query = searchField.text.trim()
        searchButton.isEnabled = false
        statusLabel.text = "Searching ApiClay catalog..."

        ApplicationManager.getApplication().executeOnPooledThread {
            val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
            if (apiKey == null) {
                SwingUtilities.invokeLater {
                    searchButton.isEnabled = true
                    statusLabel.text = "No API key saved. Click Settings to add your key in PasswordSafe."
                }
                return@executeOnPooledThread
            }
            try {
                val client = ApiClaySettingsState.getInstance().createClient()
                val res = client.searchApis(apiKey = apiKey, query = query.ifEmpty { null }, limit = 30)
                SwingUtilities.invokeLater {
                    searchButton.isEnabled = true
                    vendorListModel.clear()
                    routeListModel.clear()
                    currentDescribe = null
                    res.results.forEach { vendorListModel.addElement(it) }
                    statusLabel.text = "Found ${res.count} API(s). Select one to inspect routes and pricing."
                    detailsArea.text = res.billingNote
                }
            } catch (ex: Exception) {
                SwingUtilities.invokeLater {
                    searchButton.isEnabled = true
                    statusLabel.text = "Search failed: ${ex.message}"
                }
            }
        }
    }

    private fun loadVendorDetails(vendor: String) {
        statusLabel.text = "Describing $vendor..."
        ApplicationManager.getApplication().executeOnPooledThread {
            val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
            if (apiKey == null) {
                SwingUtilities.invokeLater {
                    statusLabel.text = "No API key saved. Click Settings to add your key in PasswordSafe."
                }
                return@executeOnPooledThread
            }
            try {
                val client = ApiClaySettingsState.getInstance().createClient()
                val desc = client.describeApi(apiKey, vendor)
                SwingUtilities.invokeLater {
                    currentDescribe = desc
                    routeListModel.clear()
                    desc.routes.forEach { routeListModel.addElement(it) }
                    statusLabel.text = "${desc.title.ifBlank { desc.vendor }} - ${desc.routes.size} route(s), ${desc.pricing.creditsPerCall} cr/call"
                    detailsArea.text = buildString {
                        appendLine("${desc.title.ifBlank { desc.vendor }} (${desc.vendor})")
                        desc.shortDescription?.takeIf { it.isNotBlank() }?.let { appendLine(it) }
                        appendLine("Prefix: ${desc.callPathPrefix}")
                        appendLine("Type: ${desc.datasourceType} | Visibility: ${desc.visibility}")
                        appendLine("Pricing: ${desc.pricing.creditsPerCall} credits/call (trial: ${desc.pricing.trialRequests})")
                        if (desc.notes.isNotEmpty()) {
                            appendLine()
                            desc.notes.forEach { appendLine("- $it") }
                        }
                    }
                    detailsArea.caretPosition = 0
                }
            } catch (ex: Exception) {
                SwingUtilities.invokeLater {
                    statusLabel.text = "Describe failed: ${ex.message}"
                }
            }
        }
    }

    private fun executeSelectedRoute(desc: McpDescribeOutput, route: McpRouteOut) {
        ApplicationManager.getApplication().executeOnPooledThread {
            val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
            SwingUtilities.invokeLater {
                if (apiKey == null) {
                    Messages.showErrorDialog(project, "Configure your ApiClay API key in Settings -> Tools -> ApiClay first.", "ApiClay")
                    return@invokeLater
                }
                promptAndExecuteRoute(desc, route, apiKey)
            }
        }
    }

    private fun promptAndExecuteRoute(desc: McpDescribeOutput, route: McpRouteOut, apiKey: String) {
        val method = route.method.uppercase().takeIf { it in com.apiclay.jetbrains.ApiClayConstants.HTTP_METHODS } ?: "GET"
        val isGetOrHead = method == "GET" || method == "HEAD"

        val defaultParamJson = if (isGetOrHead) {
            val exampleQuery = route.example.query
            if (!exampleQuery.isNullOrEmpty()) {
                GsonBuilder().create().toJson(exampleQuery)
            } else {
                ""
            }
        } else {
            val sampleFields = route.body?.fields.orEmpty()
            if (sampleFields.isNotEmpty()) {
                val obj = JsonObject()
                sampleFields.forEach { f -> obj.addProperty(f.name, "") }
                obj.toString()
            } else {
                ""
            }
        }

        val paramsPrompt = if (isGetOrHead) {
            "Optional query parameters as a JSON object (leave blank for none):"
        } else {
            "Optional request body as JSON (leave blank for none):"
        }
        val paramsField = JBTextField(defaultParamJson, 50)
        val queryField = JBTextField(50).apply { emptyText.text = "{\"page\": \"1\"}" }
        val headersField = JBTextField(50).apply { emptyText.text = "{\"Accept-Language\": \"en\"}" }
        val form = FormBuilder.createFormBuilder().addLabeledComponent(paramsPrompt, paramsField, true)
        if (!isGetOrHead) {
            form.addLabeledComponent("Optional query parameters as a JSON object (leave blank for none):", queryField, true)
        }
        form.addLabeledComponent("Optional headers as a JSON object (your API key is added for you):", headersField, true)
        val dialog = DialogBuilder(project)
        dialog.setTitle("Call $method ${desc.vendor}/${route.path.trimStart('/')}")
        dialog.setCenterPanel(form.panel)
        dialog.setPreferredFocusComponent(paramsField)
        dialog.addOkAction()
        dialog.addCancelAction()
        if (!dialog.showAndGet()) return
        val paramsRaw = paramsField.text
        val queryRaw = queryField.text

        val headers = try {
            ApiClayClient.parseHeadersInput(headersField.text)
        } catch (ex: ApiClayException) {
            Messages.showErrorDialog(project, ex.message ?: "Invalid headers", "ApiClay")
            return
        }

        val queryMap = linkedMapOf<String, String>()
        if (!isGetOrHead && queryRaw.isNotBlank()) {
            val parsedQuery = try {
                JsonParser.parseString(queryRaw)
            } catch (_: Exception) {
                null
            }
            if (parsedQuery == null || !parsedQuery.isJsonObject) {
                Messages.showErrorDialog(
                    project,
                    "Query parameters must be a JSON object (for example {\"page\": \"1\"}).",
                    "ApiClay"
                )
                return
            }
            parsedQuery.asJsonObject.entrySet().forEach { (k, v) ->
                if (!v.isJsonNull) {
                    queryMap[k] = if (v.isJsonPrimitive) v.asString else v.toString()
                }
            }
        }
        var bodyJson: String? = null
        if (paramsRaw.isNotBlank()) {
            try {
                val parsed = JsonParser.parseString(paramsRaw)
                if (isGetOrHead) {
                    if (!parsed.isJsonObject) {
                        Messages.showErrorDialog(
                            project,
                            "Query parameters must be a JSON object (for example {\"q\": \"example\"}).",
                            "ApiClay"
                        )
                        return
                    }
                    parsed.asJsonObject.entrySet().forEach { (k, v) ->
                        if (!v.isJsonNull) {
                            queryMap[k] = if (v.isJsonPrimitive) v.asString else v.toString()
                        }
                    }
                } else {
                    val offeredFields = route.body?.fields.orEmpty().map { it.name }
                    bodyJson = ApiClayClient.dropUnfilledFields(parsed, offeredFields)?.toString()
                }
            } catch (_: Exception) {
                val fieldLabel = if (isGetOrHead) "Query parameters" else "Request body"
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
            "Call $method ${desc.vendor}/${route.path.trimStart('/')}?\n" +
                "Listed price: ${desc.pricing.creditsPerCall} credits/call (trial: ${desc.pricing.trialRequests}). Failed calls are refunded.",
            "Confirm API Call",
            "Execute Call",
            "Cancel",
            Messages.getWarningIcon()
        )
        if (confirm != Messages.YES) return

        callRouteButton.isEnabled = false
        statusLabel.text = "Calling ${desc.vendor}/${route.path.trimStart('/')}..."
        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                val client: ApiClayClient = ApiClaySettingsState.getInstance().createClient()
                val res = client.callRoute(
                    CallRouteRequest(
                        vendor = desc.vendor,
                        path = route.path,
                        method = method,
                        query = queryMap,
                        headers = headers,
                        bodyJson = bodyJson
                    ),
                    apiKey
                )
                SwingUtilities.invokeLater {
                    callRouteButton.isEnabled = true
                    if (res.isBinary && res.bodyBytes != null) {
                        val mime = res.contentType.ifBlank { "application/octet-stream" }
                        statusLabel.text = "HTTP ${res.status} (binary: $mime, ${res.byteLength} bytes)"
                        detailsArea.text = "Binary response received ($mime, ${res.byteLength} bytes).\nChoose a location to save this file."
                        detailsArea.caretPosition = 0
                        promptSaveBinaryFile(this, "${desc.vendor}-response", mime, res.bodyBytes)
                    } else {
                        statusLabel.text = "HTTP ${res.status} (${res.contentType.ifBlank { "response" }})"
                        detailsArea.text = res.body
                        detailsArea.caretPosition = 0
                    }
                }
            } catch (ex: Exception) {
                SwingUtilities.invokeLater {
                    callRouteButton.isEnabled = true
                    statusLabel.text = "Call failed: ${ex.message}"
                    detailsArea.text = "Error: ${ex.message}"
                }
            }
        }
    }

    private fun promptSaveBinaryFile(parent: Component, baseName: String, contentType: String, bytes: ByteArray) {
        val ext = ApiClayClient.inferBinaryExtension(contentType)
        val safeBase = baseName
            .replace(Regex("[^A-Za-z0-9_-]+"), "_")
            .trim('_')
            .take(48)
            .ifEmpty { "apiclay-response" }
        val defaultDir = project.basePath?.let { File(it) }
            ?: File(System.getProperty("user.home"), "Downloads")
        val chooser = JFileChooser(defaultDir).apply {
            dialogTitle = "Save Binary Response"
            selectedFile = File(defaultDir, "$safeBase.$ext")
        }
        if (chooser.showSaveDialog(parent) == JFileChooser.APPROVE_OPTION) {
            val targetPath = chooser.selectedFile.toPath()
            statusLabel.text = "Saving binary response..."
            ApplicationManager.getApplication().executeOnPooledThread {
                try {
                    targetPath.parent?.let { Files.createDirectories(it) }
                    Files.write(targetPath, bytes)
                    SwingUtilities.invokeLater {
                        statusLabel.text = "Saved binary response to $targetPath."
                    }
                } catch (ex: Exception) {
                    SwingUtilities.invokeLater {
                        statusLabel.text = "Failed to save binary response."
                        Messages.showErrorDialog(project, ex.message ?: "Failed to save file", "ApiClay")
                    }
                }
            }
        }
    }

    private fun formatRouteDetails(desc: McpDescribeOutput, route: McpRouteOut): String = buildString {
        appendLine("${route.method.uppercase()} ${desc.callPathPrefix.trimEnd('/')}/${route.path.trimStart('/')}")
        route.name?.takeIf { it.isNotBlank() }?.let { appendLine("Name: $it") }
        appendLine("Pricing: ${desc.pricing.creditsPerCall} credits/call (trial: ${desc.pricing.trialRequests})")
        route.browserNote?.takeIf { it.isNotBlank() }?.let { appendLine("Browser: $it") }
        route.proxyNote?.takeIf { it.isNotBlank() }?.let { appendLine("Proxy: $it") }
        if (!route.query.isNullOrEmpty()) {
            appendLine("\nQuery Parameters:")
            route.query.forEach { f ->
                appendLine("  - ${f.name} (${f.type}${if (f.required) ", required" else ""})${f.description?.let { ": $it" } ?: ""}")
            }
        }
        if (!route.headers.isNullOrEmpty()) {
            appendLine("\nHeaders:")
            route.headers.forEach { f ->
                appendLine("  - ${f.name} (${f.type}${if (f.required) ", required" else ""})${f.description?.let { ": $it" } ?: ""}")
            }
        }
        if (!route.body?.fields.isNullOrEmpty()) {
            appendLine("\nBody (${route.body?.mode}):")
            route.body?.fields?.forEach { f ->
                appendLine("  - ${f.name} (${f.type}${if (f.required) ", required" else ""})${f.description?.let { ": $it" } ?: ""}")
            }
        }
    }

    private fun insertIntoEditorOrClipboard(snippet: String) {
        val editor = FileEditorManager.getInstance(project).selectedTextEditor
        if (editor != null && editor.document.isWritable) {
            WriteCommandAction.runWriteCommandAction(project) {
                editor.document.insertString(editor.caretModel.offset, snippet)
            }
            statusLabel.text = "Inserted @apiclay/web Client App snippet into editor."
        } else {
            CopyPasteManager.getInstance().setContents(StringSelection(snippet))
            statusLabel.text = "Copied @apiclay/web Client App snippet to clipboard."
        }
    }
}

private class ApiClayClientAppsPanel(private val project: Project) : JPanel(BorderLayout(8, 8)) {
    private val refreshButton = JButton("Refresh")
    private val createButton = JButton("Create App...")
    private val addRoutesButton = JButton("Add Routes/Origins...").apply { isEnabled = false }
    private val togglePauseButton = JButton("Pause / Resume").apply { isEnabled = false }
    private val testCallButton = JButton("Test Call...").apply { isEnabled = false }
    private val insertSdkButton = JButton("Insert SDK Code").apply { isEnabled = false }
    private val statusLabel = JBLabel("Click Refresh to list your Client Apps (free).")

    private val appListModel = DefaultListModel<ClientAppOut>()
    private val appList = JBList(appListModel).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>?,
                value: Any?,
                index: Int,
                isSelected: Boolean,
                cellHasFocus: Boolean
            ): Component {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                if (value is ClientAppOut) {
                    val state = if (value.paused) "paused" else "active"
                    text = "${value.name.ifBlank { value.appId }} (${value.appId}) [${value.platform} | $state]"
                }
                return this
            }
        }
    }

    private val detailsArea = JBTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
    }

    private var currentDetail: ClientAppsListOutput? = null

    init {
        val topButtons = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
            add(refreshButton)
            add(createButton)
        }
        val headerPanel = JPanel(BorderLayout(0, 4)).apply {
            add(topButtons, BorderLayout.NORTH)
            add(statusLabel, BorderLayout.SOUTH)
        }

        val actionBar = JPanel(FlowLayout(FlowLayout.LEFT, 4, 4)).apply {
            add(insertSdkButton)
            add(addRoutesButton)
            add(togglePauseButton)
            add(testCallButton)
        }
        val detailsPanel = JPanel(BorderLayout(0, 4)).apply {
            add(JBScrollPane(detailsArea), BorderLayout.CENTER)
            add(actionBar, BorderLayout.SOUTH)
        }

        val splitter = JBSplitter(true, 0.45f).apply {
            firstComponent = JBScrollPane(appList)
            secondComponent = detailsPanel
        }

        add(headerPanel, BorderLayout.NORTH)
        add(splitter, BorderLayout.CENTER)

        wireListeners()
    }

    private fun wireListeners() {
        refreshButton.addActionListener { loadApps() }
        createButton.addActionListener { createAppDialog() }

        appList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) {
                val app = appList.selectedValue
                val hasSelection = app != null
                addRoutesButton.isEnabled = hasSelection
                togglePauseButton.isEnabled = hasSelection
                testCallButton.isEnabled = hasSelection
                insertSdkButton.isEnabled = hasSelection
                if (app != null) {
                    togglePauseButton.text = if (app.paused) "Resume App" else "Pause App"
                    loadAppDetail(app.appId)
                }
            }
        }

        insertSdkButton.addActionListener {
            val detail = currentDetail ?: return@addActionListener
            val sdk = detail.sdks?.firstOrNull()
            if (sdk == null) {
                Messages.showWarningDialog(project, "No SDK code returned for this Client App.", "ApiClay")
                return@addActionListener
            }
            val codeBody = listOfNotNull(
                sdk.startCode.takeIf { it.isNotBlank() },
                sdk.callCode?.takeIf { it.isNotBlank() }
            ).joinToString("\n\n")
            val snippet = "// Install: ${sdk.install}\n$codeBody\n"
            val editor = FileEditorManager.getInstance(project).selectedTextEditor
            if (editor != null && editor.document.isWritable) {
                WriteCommandAction.runWriteCommandAction(project) {
                    editor.document.insertString(editor.caretModel.offset, snippet)
                }
                statusLabel.text = "Inserted ${sdk.sdk} snippet into editor."
            } else {
                CopyPasteManager.getInstance().setContents(StringSelection(snippet))
                statusLabel.text = "Copied ${sdk.sdk} snippet to clipboard."
            }
        }

        addRoutesButton.addActionListener {
            val app = appList.selectedValue ?: return@addActionListener
            val routesRaw = Messages.showInputDialog(
                project,
                "Routes to add (comma-separated METHOD vendor/path, or leave blank):",
                "Add to ${app.appId}",
                Messages.getQuestionIcon(),
                "",
                null
            ) ?: return@addActionListener
            val originsRaw = Messages.showInputDialog(
                project,
                "Web origins to add (comma-separated https:// origins, or leave blank):",
                "Add to ${app.appId}",
                Messages.getQuestionIcon(),
                "",
                null
            ) ?: return@addActionListener

            val routes = if (routesRaw.isBlank()) emptyList() else try {
                CreateClientAppAction.parseRoutesInput(routesRaw)
            } catch (ex: Exception) {
                Messages.showErrorDialog(project, ex.message ?: "Invalid routes", "ApiClay")
                return@addActionListener
            }
            val origins = ApiClayClient.parseStringListInput(originsRaw)

            ApplicationManager.getApplication().executeOnPooledThread {
                val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
                if (apiKey == null) {
                    SwingUtilities.invokeLater {
                        Messages.showErrorDialog(project, "Configure your ApiClay API key in Settings > Tools > ApiClay first.", "ApiClay")
                    }
                    return@executeOnPooledThread
                }
                try {
                    val client = ApiClaySettingsState.getInstance().createClient()
                    client.addClientAppRoutes(apiKey, ClientAppAddRequest(app.appId, routes, origins))
                    SwingUtilities.invokeLater {
                        statusLabel.text = "Updated ${app.appId}."
                        loadAppDetail(app.appId)
                    }
                } catch (ex: Exception) {
                    SwingUtilities.invokeLater {
                        Messages.showErrorDialog(project, ex.message ?: "Failed to update Client App", "ApiClay")
                    }
                }
            }
        }

        togglePauseButton.addActionListener {
            val app = appList.selectedValue ?: return@addActionListener
            val nextPaused = !app.paused
            ApplicationManager.getApplication().executeOnPooledThread {
                val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
                if (apiKey == null) {
                    SwingUtilities.invokeLater {
                        Messages.showErrorDialog(project, "Configure your ApiClay API key in Settings > Tools > ApiClay first.", "ApiClay")
                    }
                    return@executeOnPooledThread
                }
                try {
                    val client = ApiClaySettingsState.getInstance().createClient()
                    client.updateClientApp(apiKey, ClientAppUpdateRequest(appId = app.appId, paused = nextPaused))
                    SwingUtilities.invokeLater {
                        statusLabel.text = "${app.appId} is now ${if (nextPaused) "paused" else "active"}."
                        loadApps()
                    }
                } catch (ex: Exception) {
                    SwingUtilities.invokeLater {
                        Messages.showErrorDialog(project, ex.message ?: "Failed to update Client App", "ApiClay")
                    }
                }
            }
        }

        testCallButton.addActionListener {
            val detail = currentDetail ?: return@addActionListener
            val app = detail.app ?: appList.selectedValue ?: return@addActionListener
            val firstRoute = app.routes?.firstOrNull()
            val vendor = Messages.showInputDialog(
                project,
                "Vendor username:",
                "Test Call as ${app.appId}",
                Messages.getQuestionIcon(),
                firstRoute?.vendor.orEmpty(),
                null
            )?.trim() ?: return@addActionListener
            val path = Messages.showInputDialog(
                project,
                "Route path:",
                "Test Call as ${app.appId}",
                Messages.getQuestionIcon(),
                firstRoute?.path.orEmpty(),
                null
            )?.trim() ?: return@addActionListener
            val method = firstRoute?.method?.uppercase()?.takeIf { it in ApiClayConstants.HTTP_METHODS } ?: "GET"

            val confirm = Messages.showYesNoDialog(
                project,
                "Execute billed test call as ${app.appId}: $method $vendor/${path.trimStart('/')}?",
                "Confirm Client App Test Call",
                "Run Test Call",
                "Cancel",
                Messages.getWarningIcon()
            )
            if (confirm != Messages.YES) return@addActionListener

            ApplicationManager.getApplication().executeOnPooledThread {
                val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
                if (apiKey == null) {
                    SwingUtilities.invokeLater {
                        Messages.showErrorDialog(project, "Configure your ApiClay API key in Settings > Tools > ApiClay first.", "ApiClay")
                    }
                    return@executeOnPooledThread
                }
                try {
                    val client = ApiClaySettingsState.getInstance().createClient()
                    val res = client.callAsClientApp(
                        apiKey,
                        ClientAppCallRequest(appId = app.appId, vendor = vendor, path = path, method = method)
                    )
                    val formatted = GsonBuilder().setPrettyPrinting().create().toJson(res)
                    SwingUtilities.invokeLater {
                        statusLabel.text = "Test call completed for ${app.appId}."
                        detailsArea.text = formatted
                        detailsArea.caretPosition = 0
                    }
                } catch (ex: Exception) {
                    SwingUtilities.invokeLater {
                        statusLabel.text = "Test call failed: ${ex.message}"
                    }
                }
            }
        }
    }

    private fun loadApps() {
        refreshButton.isEnabled = false
        statusLabel.text = "Loading Client Apps..."
        ApplicationManager.getApplication().executeOnPooledThread {
            val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
            if (apiKey == null) {
                SwingUtilities.invokeLater {
                    refreshButton.isEnabled = true
                    statusLabel.text = "No API key saved. Open Settings > Tools > ApiClay first."
                }
                return@executeOnPooledThread
            }
            try {
                val client = ApiClaySettingsState.getInstance().createClient()
                val res = client.listAllClientApps(apiKey)
                SwingUtilities.invokeLater {
                    refreshButton.isEnabled = true
                    appListModel.clear()
                    currentDetail = null
                    res.apps.orEmpty().forEach { appListModel.addElement(it) }
                    statusLabel.text = "Loaded ${appListModel.size()} Client App(s). Credits left: ${res.creditsLeft ?: "n/a"}."
                }
            } catch (ex: Exception) {
                SwingUtilities.invokeLater {
                    refreshButton.isEnabled = true
                    statusLabel.text = "Failed to load Client Apps: ${ex.message}"
                }
            }
        }
    }

    private fun loadAppDetail(appId: String) {
        statusLabel.text = "Loading details for $appId..."
        ApplicationManager.getApplication().executeOnPooledThread {
            val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
            if (apiKey == null) {
                SwingUtilities.invokeLater {
                    statusLabel.text = "No API key saved. Open Settings > Tools > ApiClay first."
                }
                return@executeOnPooledThread
            }
            try {
                val client = ApiClaySettingsState.getInstance().createClient()
                val detail = client.listClientApps(apiKey, appId = appId)
                SwingUtilities.invokeLater {
                    currentDetail = detail
                    val app = detail.app
                    statusLabel.text = "Loaded $appId (${app?.platform ?: "web"})."
                    detailsArea.text = buildString {
                        if (app != null) {
                            appendLine("${app.name} (${app.appId})")
                            appendLine("Platform: ${app.platform} | Status: ${if (app.paused) "paused" else "active"}")
                            app.localCallsPerHour?.let { appendLine("Localhost Limit: $it calls/hr") }
                            app.spendAlertCreditsPerDay?.let { appendLine("Spend Alert: $it credits/day") }
                            if (!app.webOrigins.isNullOrEmpty()) {
                                appendLine("Web Origins: ${app.webOrigins.joinToString(", ")}")
                            }
                            if (!app.routes.isNullOrEmpty()) {
                                appendLine("\nAllowed Routes:")
                                app.routes.forEach { r -> appendLine("  - ${r.method} ${r.vendor}${r.path}") }
                            }
                        }
                        detail.today?.let { t ->
                            appendLine("\nToday (UTC): ${t.calls} calls, ${t.errors} errors, ${t.creditsSpent} credits")
                        }
                        detail.sdks?.firstOrNull()?.let { sdk ->
                            appendLine("\nSDK (${sdk.sdk}):")
                            appendLine("  ${sdk.install}")
                            appendLine()
                            appendLine(sdk.startCode)
                            sdk.callCode?.takeIf { it.isNotBlank() }?.let { callSnippet ->
                                appendLine()
                                appendLine(callSnippet)
                            }
                        }
                    }
                    detailsArea.caretPosition = 0
                }
            } catch (ex: Exception) {
                SwingUtilities.invokeLater {
                    statusLabel.text = "Detail load failed: ${ex.message}"
                }
            }
        }
    }

    private fun createAppDialog() {
        ApplicationManager.getApplication().executeOnPooledThread {
            val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
            SwingUtilities.invokeLater {
                if (apiKey == null) {
                    Messages.showErrorDialog(project, "Configure your ApiClay API key in Settings > Tools > ApiClay first.", "ApiClay")
                    return@invokeLater
                }
                val name = Messages.showInputDialog(project, "Client App name:", "Create Client App", Messages.getQuestionIcon(), "My App", null)?.trim() ?: return@invokeLater
                val routesRaw = Messages.showInputDialog(project, "Allowed routes (METHOD vendor/path):", "Create Client App", Messages.getQuestionIcon(), "GET recipes/search", null) ?: return@invokeLater
                val routes = try {
                    CreateClientAppAction.parseRoutesInput(routesRaw)
                } catch (ex: Exception) {
                    Messages.showErrorDialog(project, ex.message ?: "Invalid routes", "ApiClay")
                    return@invokeLater
                }

                ApplicationManager.getApplication().executeOnPooledThread {
                    try {
                        val client = ApiClaySettingsState.getInstance().createClient()
                        val created = client.createClientApp(apiKey, ClientAppCreateRequest(name = name, routes = routes))
                        SwingUtilities.invokeLater {
                            statusLabel.text = "Created Client App ${created.appId}."
                            loadApps()
                        }
                    } catch (ex: Exception) {
                        SwingUtilities.invokeLater {
                            Messages.showErrorDialog(project, ex.message ?: "Failed to create Client App", "ApiClay")
                        }
                    }
                }
            }
        }
    }
}

private class ApiClayAccountOpsPanel(private val project: Project) : JPanel(BorderLayout(8, 8)) {
    private val statusLabel = JBLabel("Inspect account balance, pricing, monitors, websets, and automations.")
    private val accountButton = JButton("Account Status")
    private val pricingButton = JButton("Pricing Catalog")
    private val monitorsButton = JButton("Monitors")
    private val websetsButton = JButton("Websets")
    private val automationsButton = JButton("Automations")
    private val createMonitorButton = JButton("Create Monitor...")
    private val runMonitorButton = JButton("Run Monitor...")
    private val toggleMonitorButton = JButton("Pause / Resume Monitor...")
    private val deleteMonitorButton = JButton("Delete Monitor...")
    private val outputArea = JBTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
    }

    init {
        val topRow = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
            add(accountButton)
            add(pricingButton)
            add(monitorsButton)
            add(websetsButton)
            add(automationsButton)
        }
        val monitorRow = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
            add(createMonitorButton)
            add(runMonitorButton)
            add(toggleMonitorButton)
            add(deleteMonitorButton)
        }
        val buttonBar = JPanel(BorderLayout()).apply {
            add(topRow, BorderLayout.NORTH)
            add(monitorRow, BorderLayout.SOUTH)
        }
        val header = JPanel(BorderLayout(0, 4)).apply {
            add(buttonBar, BorderLayout.NORTH)
            add(statusLabel, BorderLayout.SOUTH)
        }
        add(header, BorderLayout.NORTH)
        add(JBScrollPane(outputArea), BorderLayout.CENTER)

        accountButton.addActionListener {
            runBridgeFetch("Account Status") { client, key ->
                client.getAccountStatus(key, com.apiclay.jetbrains.AccountStatusRequest(includeAnalytics = true, days = 7)).body
            }
        }
        pricingButton.addActionListener {
            runBridgeFetch("Pricing Catalog") { client, key ->
                client.getPricingCatalog(key).body
            }
        }
        monitorsButton.addActionListener {
            runBridgeFetch("Monitors") { client, key ->
                client.restListMonitors(key).body
            }
        }
        websetsButton.addActionListener {
            runWebsetsFetch()
        }
        automationsButton.addActionListener {
            runBridgeFetch("Automations") { client, key ->
                client.restListAutomations(key).body
            }
        }
        createMonitorButton.addActionListener { createMonitorDialog() }
        runMonitorButton.addActionListener { pickAndActOnMonitor("Run Monitor Now", "run") }
        toggleMonitorButton.addActionListener { pickAndActOnMonitor("Pause or Resume Monitor", "toggle") }
        deleteMonitorButton.addActionListener { pickAndActOnMonitor("Delete Monitor", "delete") }
    }

    private fun runWebsetsFetch() {
        statusLabel.text = "Loading Websets..."
        ApplicationManager.getApplication().executeOnPooledThread {
            val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
            if (apiKey == null) {
                SwingUtilities.invokeLater {
                    statusLabel.text = "No API key saved. Open Settings > Tools > ApiClay first."
                }
                return@executeOnPooledThread
            }
            try {
                val client = ApiClaySettingsState.getInstance().createClient()
                val raw = client.restListWebsets(apiKey).body
                val formattedText = formatWebsetsSummary(raw)
                SwingUtilities.invokeLater {
                    statusLabel.text = "Loaded Websets."
                    outputArea.text = formattedText
                    outputArea.caretPosition = 0
                }
            } catch (ex: Exception) {
                SwingUtilities.invokeLater {
                    statusLabel.text = "Websets failed: ${ex.message}"
                    Messages.showErrorDialog(project, ex.message ?: "Request failed", "ApiClay")
                }
            }
        }
    }

    private fun formatWebsetsSummary(raw: String): String {
        return try {
            val parsed = ApiClayClient.formatUnixTimestampsDeep(JsonParser.parseString(raw))
            val pretty = GsonBuilder().setPrettyPrinting().create().toJson(parsed)
            val rows = when {
                parsed.isJsonArray -> parsed.asJsonArray.toList()
                parsed.isJsonObject -> {
                    val obj = parsed.asJsonObject
                    val arr = obj.get("websets") ?: obj.get("items") ?: obj.get("data")
                    if (arr != null && arr.isJsonArray) arr.asJsonArray.toList() else emptyList()
                }
                else -> emptyList()
            }
            buildString {
                appendLine("Websets Summary (${rows.size}):")
                rows.filter { it.isJsonObject }.forEach { el ->
                    val ws = el.asJsonObject
                    val id = ws.get("webset_id")?.asString ?: ws.get("id")?.asString ?: ""
                    val name = ws.get("name")?.asString ?: id.ifBlank { "Webset" }
                    val status = ws.get("status")?.asString ?: "unknown"
                    val counts = ws.get("counts")?.takeIf { it.isJsonObject }?.asJsonObject
                    val countText = if (counts != null) {
                        val done = counts.get("done")?.asInt ?: 0
                        val total = counts.get("total")?.asInt ?: 0
                        val ok = counts.get("ok")?.asInt ?: 0
                        val failed = counts.get("failed")?.asInt ?: 0
                        " [$done/$total done, ok=$ok, failed=$failed]"
                    } else {
                        ""
                    }
                    appendLine("  - $name ($id): $status$countText")
                }
                appendLine()
                appendLine(pretty)
            }
        } catch (_: Exception) {
            raw
        }
    }

    private fun createMonitorDialog() {
        ApplicationManager.getApplication().executeOnPooledThread {
            val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
            SwingUtilities.invokeLater {
                if (apiKey == null) {
                    Messages.showErrorDialog(project, "Configure your ApiClay API key in Settings > Tools > ApiClay first.", "ApiClay")
                    return@invokeLater
                }
                promptAndCreateMonitor(apiKey)
            }
        }
    }

    private fun promptAndCreateMonitor(apiKey: String) {
        val name = Messages.showInputDialog(project, "Monitor name:", "Create Monitor (1/5)", Messages.getQuestionIcon(), "Pricing Watch", null)?.trim() ?: return
        val routeRaw = Messages.showInputDialog(project, "Target route (METHOD vendor/path):", "Create Monitor (2/5)", Messages.getQuestionIcon(), "GET weather/forecast", null) ?: return
        val route = try {
            CreateClientAppAction.parseRoutesInput(routeRaw).first()
        } catch (ex: Exception) {
            Messages.showErrorDialog(project, ex.message ?: "Invalid route", "ApiClay")
            return
        }
        val intervalRaw = Messages.showInputDialog(project, "Interval in seconds (300 to 604800):", "Create Monitor (3/5)", Messages.getQuestionIcon(), "3600", null)?.trim() ?: return
        val interval = intervalRaw.toIntOrNull()
        if (interval == null || interval <= 0) {
            Messages.showErrorDialog(project, "Interval must be a positive whole number of seconds.", "ApiClay")
            return
        }
        val webhookUrl = Messages.showInputDialog(project, "Webhook URL (https://):", "Create Monitor (4/5)", Messages.getQuestionIcon(), "https://hooks.example.com/apiclay", null)?.trim() ?: return
        val secretRaw = Messages.showPasswordDialog(
            project,
            "Optional webhook signing secret (leave blank to create a random one; you can copy it once, right after creation):",
            "Create Monitor (5/5)",
            Messages.getQuestionIcon()
        ) ?: return
        val secret = secretRaw.trim().ifEmpty { ApiClayClient.generateWebhookSecret() }

        val confirm = Messages.showYesNoDialog(
            project,
            "Create monitor \"$name\" calling ${route.method} ${route.vendor}/${route.path.trimStart('/')} every ${interval}s?\nEach scheduled run uses credits.",
            "Confirm Create Monitor",
            "Create Monitor",
            "Cancel",
            Messages.getWarningIcon()
        )
        if (confirm != Messages.YES) return

        statusLabel.text = "Creating monitor \"$name\"..."
        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                val client = ApiClaySettingsState.getInstance().createClient()
                val res = client.restCreateMonitor(
                    apiKey,
                    MonitorCreateRequest(
                        name = name,
                        target = MonitorTarget(vendor = route.vendor, path = route.path, method = route.method),
                        schedule = MonitorSchedule(intervalSeconds = interval),
                        webhook = MonitorWebhook(url = webhookUrl, secret = secret)
                    )
                )
                val formatted = formatJsonWithIsoDates(res.body)
                SwingUtilities.invokeLater {
                    statusLabel.text = "Created monitor \"$name\"."
                    outputArea.text = formatted
                    outputArea.caretPosition = 0
                    if (secretRaw.isBlank()) {
                        val copy = Messages.showYesNoDialog(
                            project,
                            "Copy the webhook secret now. Your receiver needs it to check signatures. It will not be shown again.",
                            "Monitor Created",
                            "Copy Webhook Secret",
                            "Close",
                            Messages.getInformationIcon()
                        )
                        if (copy == Messages.YES) {
                            CopyPasteManager.getInstance().setContents(StringSelection(secret))
                        }
                    }
                }
            } catch (ex: Exception) {
                SwingUtilities.invokeLater {
                    statusLabel.text = "Create monitor failed: ${ex.message}"
                    Messages.showErrorDialog(project, ex.message ?: "Create monitor failed", "ApiClay")
                }
            }
        }
    }

    private fun pickAndActOnMonitor(title: String, actionKind: String) {
        statusLabel.text = "Loading monitors..."
        ApplicationManager.getApplication().executeOnPooledThread {
            val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
            if (apiKey == null) {
                SwingUtilities.invokeLater {
                    statusLabel.text = "No API key saved. Open Settings > Tools > ApiClay first."
                    Messages.showErrorDialog(project, "Configure your ApiClay API key in Settings > Tools > ApiClay first.", "ApiClay")
                }
                return@executeOnPooledThread
            }
            try {
                val client = ApiClaySettingsState.getInstance().createClient()
                val raw = client.restListMonitors(apiKey).body
                val monitors = extractMonitorsList(raw)
                SwingUtilities.invokeLater {
                    if (monitors.isEmpty()) {
                        statusLabel.text = "No monitors found."
                        Messages.showInfoMessage(project, "No monitors found on your account.", "ApiClay")
                        return@invokeLater
                    }
                    val labels = monitors.map { (id, name, active) ->
                        "$name (${if (active) "Active" else "Paused"}) - $id"
                    }.toTypedArray()
                    val idx = Messages.showChooseDialog(
                        project,
                        "Select a monitor:",
                        title,
                        Messages.getQuestionIcon(),
                        labels,
                        labels[0]
                    )
                    if (idx < 0) return@invokeLater
                    val (monitorId, monitorName, isActive) = monitors[idx]
                    executeMonitorAction(apiKey, monitorId, monitorName, isActive, actionKind)
                }
            } catch (ex: Exception) {
                SwingUtilities.invokeLater {
                    statusLabel.text = "Failed to load monitors: ${ex.message}"
                    Messages.showErrorDialog(project, ex.message ?: "Failed to load monitors", "ApiClay")
                }
            }
        }
    }

    private fun executeMonitorAction(
        apiKey: String,
        monitorId: String,
        monitorName: String,
        isActive: Boolean,
        actionKind: String
    ) {
        when (actionKind) {
            "run" -> {
                val confirm = Messages.showYesNoDialog(
                    project,
                    "Run monitor \"$monitorName\" ($monitorId) now? Uses credits like a normal route call.",
                    "Confirm Monitor Run",
                    "Run Now",
                    "Cancel",
                    Messages.getWarningIcon()
                )
                if (confirm != Messages.YES) return
                runBridgeFetch("Run Monitor $monitorName") { client, key -> client.restRunMonitor(key, monitorId).body }
            }
            "toggle" -> {
                val nextActive = !isActive
                val verb = if (nextActive) "Resume" else "Pause"
                runBridgeFetch("$verb Monitor $monitorName") { client, key ->
                    client.restSetMonitorActive(key, monitorId, nextActive).body
                }
            }
            "delete" -> {
                val confirm = Messages.showYesNoDialog(
                    project,
                    "Delete monitor \"$monitorName\" ($monitorId) and its delivery log permanently? This cannot be undone.",
                    "Confirm Delete Monitor",
                    "Delete Monitor",
                    "Cancel",
                    Messages.getWarningIcon()
                )
                if (confirm != Messages.YES) return
                runBridgeFetch("Delete Monitor $monitorName") { client, key -> client.restDeleteMonitor(key, monitorId).body }
            }
        }
    }

    private fun extractMonitorsList(raw: String): List<Triple<String, String, Boolean>> {
        val parsed = try {
            JsonParser.parseString(raw)
        } catch (_: Exception) {
            return emptyList()
        }
        val arr = when {
            parsed.isJsonArray -> parsed.asJsonArray
            parsed.isJsonObject -> {
                val obj = parsed.asJsonObject
                (obj.get("monitors") ?: obj.get("items") ?: obj.get("data"))?.takeIf { it.isJsonArray }?.asJsonArray
            }
            else -> null
        } ?: return emptyList()
        return arr.mapNotNull { el ->
            if (!el.isJsonObject) return@mapNotNull null
            val obj = el.asJsonObject
            val id = obj.get("monitor_id")?.asString ?: obj.get("id")?.asString ?: obj.get("_id")?.asString ?: return@mapNotNull null
            val name = obj.get("name")?.asString ?: id
            val active = obj.get("active")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: true
            Triple(id, name, active)
        }
    }

    private fun formatJsonWithIsoDates(raw: String): String {
        return try {
            val parsed = ApiClayClient.formatUnixTimestampsDeep(JsonParser.parseString(raw))
            GsonBuilder().setPrettyPrinting().create().toJson(parsed)
        } catch (_: Exception) {
            raw
        }
    }

    private fun runBridgeFetch(label: String, action: (ApiClayClient, String) -> String) {
        statusLabel.text = "Loading $label..."
        ApplicationManager.getApplication().executeOnPooledThread {
            val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
            if (apiKey == null) {
                SwingUtilities.invokeLater {
                    statusLabel.text = "No API key saved. Open Settings > Tools > ApiClay first."
                }
                return@executeOnPooledThread
            }
            try {
                val client = ApiClaySettingsState.getInstance().createClient()
                val raw = action(client, apiKey)
                val formatted = formatJsonWithIsoDates(raw)
                SwingUtilities.invokeLater {
                    statusLabel.text = "Loaded $label."
                    outputArea.text = formatted
                    outputArea.caretPosition = 0
                }
            } catch (ex: Exception) {
                SwingUtilities.invokeLater {
                    statusLabel.text = "$label failed: ${ex.message}"
                    Messages.showErrorDialog(project, ex.message ?: "Request failed", "ApiClay")
                }
            }
        }
    }
}
