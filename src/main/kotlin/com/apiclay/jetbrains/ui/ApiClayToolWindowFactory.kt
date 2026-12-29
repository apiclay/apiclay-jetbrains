package com.apiclay.jetbrains.ui

import com.apiclay.jetbrains.ApiClayClient
import com.apiclay.jetbrains.ApiClayConstants
import com.apiclay.jetbrains.ApiClayCredentialStore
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
import com.apiclay.jetbrains.SnippetGenerator
import com.apiclay.jetbrains.actions.CreateClientAppAction
import com.google.gson.GsonBuilder
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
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
import java.awt.BorderLayout
import java.awt.Component
import java.awt.FlowLayout
import java.awt.datatransfer.StringSelection
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JButton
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
        emptyText.text = "Search ApiClay marketplace (e.g. weather, finance, jobs)..."
    }
    private val searchButton = JButton("Search")
    private val settingsButton = JButton("Settings")
    private val statusLabel = JBLabel("Enter a query and click Search (free discovery via /v1/mcp).")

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
        val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
        if (apiKey == null) {
            statusLabel.text = "No API key saved. Click Settings to add your key in PasswordSafe."
            return
        }
        val query = searchField.text.trim()
        searchButton.isEnabled = false
        statusLabel.text = "Searching ApiClay catalog..."

        ApplicationManager.getApplication().executeOnPooledThread {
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
        val apiKey = ApiClayCredentialStore.getInstance().getApiKey() ?: return
        statusLabel.text = "Describing $vendor..."
        ApplicationManager.getApplication().executeOnPooledThread {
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
        val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
        if (apiKey == null) {
            Messages.showErrorDialog(project, "Configure your ApiClay API key in Settings -> Tools -> ApiClay first.", "ApiClay")
            return
        }
        val method = route.method.uppercase().takeIf { it in com.apiclay.jetbrains.ApiClayConstants.HTTP_METHODS } ?: "GET"
        val confirm = Messages.showYesNoDialog(
            project,
            "Execute billed ApiClay call $method /v1/api/${desc.vendor}/${route.path.trimStart('/')}?\n" +
                "Listed price: ${desc.pricing.creditsPerCall} credits/call (trial: ${desc.pricing.trialRequests}). Failed calls are refunded.",
            "Confirm ApiClay Call",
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
                        method = method
                    ),
                    apiKey
                )
                SwingUtilities.invokeLater {
                    callRouteButton.isEnabled = true
                    statusLabel.text = "HTTP ${res.status} (${res.contentType.ifBlank { "response" }})"
                    detailsArea.text = res.body
                    detailsArea.caretPosition = 0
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
    private val statusLabel = JBLabel("Click Refresh to list Client Apps via apiclay_client_apps_list (free).")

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
            val apiKey = ApiClayCredentialStore.getInstance().getApiKey() ?: return@addActionListener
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
            val origins = originsRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }

            ApplicationManager.getApplication().executeOnPooledThread {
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
            val apiKey = ApiClayCredentialStore.getInstance().getApiKey() ?: return@addActionListener
            val nextPaused = !app.paused
            ApplicationManager.getApplication().executeOnPooledThread {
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
            val apiKey = ApiClayCredentialStore.getInstance().getApiKey() ?: return@addActionListener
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
        val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
        if (apiKey == null) {
            statusLabel.text = "No API key saved. Open Settings > Tools > ApiClay first."
            return
        }
        refreshButton.isEnabled = false
        statusLabel.text = "Loading Client Apps..."
        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                val client = ApiClaySettingsState.getInstance().createClient()
                val res = client.listClientApps(apiKey)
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
        val apiKey = ApiClayCredentialStore.getInstance().getApiKey() ?: return
        statusLabel.text = "Loading details for $appId..."
        ApplicationManager.getApplication().executeOnPooledThread {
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
        val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
        if (apiKey == null) {
            Messages.showErrorDialog(project, "Configure your ApiClay API key in Settings > Tools > ApiClay first.", "ApiClay")
            return
        }
        val name = Messages.showInputDialog(project, "Client App name:", "Create Client App", Messages.getQuestionIcon(), "My App", null)?.trim() ?: return
        val routesRaw = Messages.showInputDialog(project, "Allowed routes (METHOD vendor/path):", "Create Client App", Messages.getQuestionIcon(), "GET recipes/search", null) ?: return
        val routes = try {
            CreateClientAppAction.parseRoutesInput(routesRaw)
        } catch (ex: Exception) {
            Messages.showErrorDialog(project, ex.message ?: "Invalid routes", "ApiClay")
            return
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

private class ApiClayAccountOpsPanel(private val project: Project) : JPanel(BorderLayout(8, 8)) {
    private val statusLabel = JBLabel("Inspect live ApiClay account balance, pricing, monitors, websets, and automations (/v1/ REST API).")
    private val accountButton = JButton("Account Status")
    private val pricingButton = JButton("Pricing Catalog")
    private val monitorsButton = JButton("Monitors")
    private val websetsButton = JButton("Websets")
    private val automationsButton = JButton("Automations")
    private val outputArea = JBTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
    }

    init {
        val buttonBar = JPanel(FlowLayout(FlowLayout.LEFT, 4, 4)).apply {
            add(accountButton)
            add(pricingButton)
            add(monitorsButton)
            add(websetsButton)
            add(automationsButton)
        }
        val header = JPanel(BorderLayout(0, 4)).apply {
            add(buttonBar, BorderLayout.NORTH)
            add(statusLabel, BorderLayout.SOUTH)
        }
        add(header, BorderLayout.NORTH)
        add(JBScrollPane(outputArea), BorderLayout.CENTER)

        accountButton.addActionListener {
            runBridgeFetch("Account Status (/v1/account/status)") { client, key ->
                client.getAccountStatus(key, com.apiclay.jetbrains.AccountStatusRequest(includeAnalytics = true)).body
            }
        }
        pricingButton.addActionListener {
            runBridgeFetch("Pricing Catalog (/v1/pricing/catalog)") { client, key ->
                client.getPricingCatalog(key).body
            }
        }
        monitorsButton.addActionListener {
            runBridgeFetch("Monitors (/v1/monitors)") { client, key ->
                client.restListMonitors(key).body
            }
        }
        websetsButton.addActionListener {
            runBridgeFetch("Websets (/v1/websets)") { client, key ->
                client.restListWebsets(key).body
            }
        }
        automationsButton.addActionListener {
            runBridgeFetch("Automations (/v1/automations)") { client, key ->
                client.restListAutomations(key).body
            }
        }
    }

    private fun runBridgeFetch(label: String, action: (ApiClayClient, String) -> String) {
        val apiKey = ApiClayCredentialStore.getInstance().getApiKey()
        if (apiKey == null) {
            statusLabel.text = "No API key saved. Open Settings > Tools > ApiClay first."
            return
        }
        statusLabel.text = "Loading $label..."
        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                val client = ApiClaySettingsState.getInstance().createClient()
                val raw = action(client, apiKey)
                val formatted = try {
                    val parsed = com.google.gson.JsonParser.parseString(raw)
                    GsonBuilder().setPrettyPrinting().create().toJson(parsed)
                } catch (_: Exception) {
                    raw
                }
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
