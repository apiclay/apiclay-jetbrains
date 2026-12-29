package com.apiclay.jetbrains

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.Messages
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPasswordField
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import java.awt.FlowLayout
import java.util.concurrent.atomic.AtomicLong
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.text.JTextComponent

class ApiClaySettingsConfigurable : SearchableConfigurable {
    private var apiKeyField: JBPasswordField? = null
    private var baseUrlField: JBTextField? = null
    private var renderModeBox: ComboBox<String>? = null
    private var htmlFormatBox: ComboBox<String>? = null
    private var proxyConfigField: JBTextField? = null
    private var ownProxyHostField: JBTextField? = null
    private var ownProxyUserField: JBTextField? = null
    private var ownProxyPassField: JBPasswordField? = null
    private var clientAppIdField: JBTextField? = null
    private var panel: JPanel? = null
    @Volatile private var cachedApiKey: String = ""
    @Volatile private var cachedOwnProxy: OwnProxyCredentials? = null
    @Volatile private var apiKeyLoaded: Boolean = false
    @Volatile private var ownProxyLoaded: Boolean = false
    @Volatile private var disposed: Boolean = false
    private val apiKeyLoadGen = AtomicLong(0L)
    private val ownProxyLoadGen = AtomicLong(0L)
    private var apiKeyEdited: Boolean = false
    private var ownProxyEdited: Boolean = false
    private var populatingFields: Boolean = false

    private fun attachEditListener(field: JTextComponent, onEdit: () -> Unit) {
        field.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent?) {
                if (!populatingFields) onEdit()
            }

            override fun removeUpdate(e: DocumentEvent?) {
                if (!populatingFields) onEdit()
            }

            override fun changedUpdate(e: DocumentEvent?) {
                if (!populatingFields) onEdit()
            }
        })
    }

    private fun populateFields(block: () -> Unit) {
        populatingFields = true
        try {
            block()
        } finally {
            populatingFields = false
        }
    }

    override fun getId(): String = "com.apiclay.jetbrains.settings"

    override fun getDisplayName(): String = "ApiClay"

    override fun createComponent(): JComponent {
        val keyField = JBPasswordField().apply { columns = 36 }
        val urlField = JBTextField(36)
        val renderBox = ComboBox(ApiClayConstants.RENDER_MODES.toTypedArray())
        val htmlBox = ComboBox(ApiClayConstants.HTML_OUTPUT_FORMATS.toTypedArray())
        val proxyField = JBTextField(36)
        val ownHostField = JBTextField(36).apply { emptyText.text = "proxy.example.com:8080" }
        val ownUserField = JBTextField(36)
        val ownPassField = JBPasswordField().apply { columns = 36 }
        val appIdField = JBTextField(36)

        val testButton = JButton("Test MCP Connection").apply {
            addActionListener {
                val candidateKey = String(keyField.password).trim()
                val candidateUrl = urlField.text.trim().ifEmpty { ApiClayConstants.DEFAULT_BASE_URL }
                isEnabled = false
                ApplicationManager.getApplication().executeOnPooledThread {
                    try {
                        val client = ApiClayClient(baseUrl = candidateUrl)
                        val init = client.initializeMcp(candidateKey)
                        val version = init.get("protocolVersion")?.asString ?: ApiClayConstants.MCP_PROTOCOL_VERSION
                        SwingUtilities.invokeLater {
                            isEnabled = true
                            Messages.showInfoMessage(
                                "Connected to ApiClay MCP server ($candidateUrl/v1/mcp, protocol $version).",
                                "ApiClay Connection OK"
                            )
                        }
                    } catch (ex: Exception) {
                        SwingUtilities.invokeLater {
                            isEnabled = true
                            Messages.showErrorDialog(
                                ex.message ?: "Connection failed",
                                "ApiClay Connection Failed"
                            )
                        }
                    }
                }
            }
        }

        val clearKeyButton = JButton("Clear Saved Key").apply {
            addActionListener {
                isEnabled = false
                apiKeyLoadGen.incrementAndGet()
                ApplicationManager.getApplication().executeOnPooledThread {
                    try {
                        ApiClayCredentialStore.getInstance().clearApiKey()
                        cachedApiKey = ""
                        apiKeyLoaded = true
                        SwingUtilities.invokeLater {
                            isEnabled = true
                            if (!disposed) {
                                populateFields { keyField.text = "" }
                                apiKeyEdited = false
                            }
                            Messages.showInfoMessage("Cleared ApiClay API key from PasswordSafe.", "ApiClay")
                        }
                    } catch (ex: Exception) {
                        SwingUtilities.invokeLater {
                            isEnabled = true
                            Messages.showErrorDialog(ex.message ?: "Failed to clear API key", "ApiClay")
                        }
                    }
                }
            }
        }

        val clearOwnProxyButton = JButton("Clear Own Proxy").apply {
            addActionListener {
                isEnabled = false
                ownProxyLoadGen.incrementAndGet()
                ApplicationManager.getApplication().executeOnPooledThread {
                    try {
                        ApiClayCredentialStore.getInstance().clearOwnProxy()
                        cachedOwnProxy = null
                        ownProxyLoaded = true
                        SwingUtilities.invokeLater {
                            isEnabled = true
                            if (!disposed) {
                                populateFields {
                                    ownHostField.text = ""
                                    ownUserField.text = ""
                                    ownPassField.text = ""
                                }
                                ownProxyEdited = false
                            }
                            Messages.showInfoMessage("Cleared own proxy credentials from PasswordSafe.", "ApiClay")
                        }
                    } catch (ex: Exception) {
                        SwingUtilities.invokeLater {
                            isEnabled = true
                            Messages.showErrorDialog(ex.message ?: "Failed to clear own proxy", "ApiClay")
                        }
                    }
                }
            }
        }

        val buttonRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
            add(testButton)
            add(clearKeyButton)
            add(clearOwnProxyButton)
        }

        apiKeyField = keyField
        baseUrlField = urlField
        renderModeBox = renderBox
        htmlFormatBox = htmlBox
        proxyConfigField = proxyField
        ownProxyHostField = ownHostField
        ownProxyUserField = ownUserField
        ownProxyPassField = ownPassField
        clientAppIdField = appIdField

        attachEditListener(keyField) { apiKeyEdited = true }
        attachEditListener(ownHostField) { ownProxyEdited = true }
        attachEditListener(ownUserField) { ownProxyEdited = true }
        attachEditListener(ownPassField) { ownProxyEdited = true }

        disposed = false
        reset()

        val built = FormBuilder.createFormBuilder()
            .addLabeledComponent(JBLabel("Buyer API Key (PasswordSafe):"), keyField, 1, false)
            .addComponent(JBLabel("Generate keys at https://apiclay.com/dashboard/keys - stored securely in OS Keychain."))
            .addLabeledComponent(JBLabel("Default Output Format:"), htmlBox, 1, false)
            .addComponent(JBLabel("Default format for webpage extraction (Header X-ApiClay-Html)."))
            .addLabeledComponent(JBLabel("Default JavaScript Rendering:"), renderBox, 1, false)
            .addComponent(JBLabel("Default browser rendering mode (Header X-ApiClay-Render)."))
            .addLabeledComponent(JBLabel("Default Proxy Settings (JSON):"), proxyField, 1, false)
            .addComponent(JBLabel("Non-secret proxy JSON (Header X-Proxy-Config). Never write a proxy password here; use Own Proxy below."))
            .addLabeledComponent(JBLabel("Own Proxy Host:Port (Optional):"), ownHostField, 1, false)
            .addLabeledComponent(JBLabel("Own Proxy Username (Optional):"), ownUserField, 1, false)
            .addLabeledComponent(JBLabel("Own Proxy Password (PasswordSafe):"), ownPassField, 1, false)
            .addComponent(JBLabel("Stored securely in OS Keychain and only sent when you choose 'Use my own proxy' for the matching host."))
            .addLabeledComponent(JBLabel("Public Client App ID (app_...):"), appIdField, 1, false)
            .addComponent(JBLabel("Only enter a public app_... ID for @apiclay/web snippets - never a secret apiclay_* key."))
            .addLabeledComponent(JBLabel("Gateway Base URL (Advanced):"), urlField, 1, false)
            .addComponent(JBLabel("Leave as https://api.apiclay.com unless directed."))
            .addComponent(buttonRow)
            .addComponentFillVertically(JPanel(), 0)
            .panel

        panel = built
        return built
    }

    override fun isModified(): Boolean {
        val state = ApiClaySettingsState.getInstance().state
        val nonSecretModified =
            baseUrlField?.text?.trim().orEmpty() != state.baseUrl ||
                (renderModeBox?.selectedItem as? String).orEmpty() != state.defaultRenderMode ||
                (htmlFormatBox?.selectedItem as? String).orEmpty() != state.defaultHtmlFormat ||
                proxyConfigField?.text?.trim().orEmpty() != state.defaultProxyConfig ||
                clientAppIdField?.text?.trim().orEmpty() != state.defaultClientAppId
        val keyModified = if (apiKeyLoaded) {
            String(apiKeyField?.password ?: charArrayOf()).trim() != cachedApiKey
        } else {
            apiKeyEdited
        }
        val proxyModified = if (ownProxyLoaded) {
            val savedProxy = cachedOwnProxy
            ownProxyHostField?.text?.trim().orEmpty() != savedProxy?.hostname.orEmpty() ||
                ownProxyUserField?.text?.trim().orEmpty() != savedProxy?.username.orEmpty() ||
                String(ownProxyPassField?.password ?: charArrayOf()) != savedProxy?.password.orEmpty()
        } else {
            ownProxyEdited
        }
        return nonSecretModified || keyModified || proxyModified
    }

    @Throws(ConfigurationException::class)
    override fun apply() {
        val baseUrl: String
        val proxyText = proxyConfigField?.text?.trim().orEmpty()
        val appId = clientAppIdField?.text?.trim().orEmpty()
        val key = String(apiKeyField?.password ?: charArrayOf()).trim()
        val rawOwnHost = ownProxyHostField?.text?.trim().orEmpty()
        val ownUser = ownProxyUserField?.text?.trim().orEmpty()
        val ownPass = String(ownProxyPassField?.password ?: charArrayOf())
        val shouldUpdateApiKey = apiKeyLoaded || apiKeyEdited
        val shouldUpdateOwnProxy = ownProxyLoaded || ownProxyEdited
        val normalizedOwnHost: String
        try {
            baseUrl = ApiClayClient.validateBaseUrl(baseUrlField?.text)
            if (proxyText.isNotEmpty()) {
                ApiClayClient.normalizeProxyConfig(proxyText)
            }
            if (appId.isNotEmpty()) {
                SnippetGenerator.validateClientAppId(appId)
            }
            if (shouldUpdateApiKey && key.isNotEmpty()) {
                ApiClayClient.validateHeaderValue("Authorization", "Bearer $key")
            }
            normalizedOwnHost = if (shouldUpdateOwnProxy && rawOwnHost.isNotEmpty()) {
                ApiClayClient.validateOwnProxyHostname(rawOwnHost)
            } else {
                ""
            }
            if (shouldUpdateOwnProxy && ownUser.isNotEmpty()) {
                ApiClayClient.validateHeaderValue("X-Proxy-Config", ownUser)
            }
            if (shouldUpdateOwnProxy && ownPass.isNotEmpty()) {
                ApiClayClient.validateHeaderValue("X-Proxy-Config", ownPass)
            }
        } catch (ex: ApiClayException) {
            throw ConfigurationException(ex.message)
        }

        if (shouldUpdateOwnProxy) {
            val savedProxy = cachedOwnProxy
            val savedHostNormalized = savedProxy?.hostname?.trim()?.takeIf { it.isNotEmpty() }?.let {
                try {
                    ApiClayClient.validateOwnProxyHostname(it)
                } catch (_: Exception) {
                    it.lowercase()
                }
            }
            if (
                normalizedOwnHost.isNotEmpty() &&
                savedHostNormalized != null &&
                normalizedOwnHost != savedHostNormalized &&
                ownPass.isNotEmpty() &&
                ownPass == savedProxy?.password
            ) {
                populateFields { ownProxyPassField?.text = "" }
                throw ConfigurationException(
                    "Own proxy host changed from $savedHostNormalized to $normalizedOwnHost. " +
                        "The previous host's password was cleared; re-enter the password for $normalizedOwnHost or leave it blank."
                )
            }
        }

        val state = ApiClaySettingsState.getInstance().state
        state.baseUrl = baseUrl
        state.defaultRenderMode = (renderModeBox?.selectedItem as? String) ?: "auto"
        state.defaultHtmlFormat = (htmlFormatBox?.selectedItem as? String) ?: "markdown"
        state.defaultProxyConfig = proxyText.ifEmpty { ApiClayConstants.DEFAULT_PROXY_CONFIG }
        state.defaultClientAppId = appId

        val nextProxy = if (!shouldUpdateOwnProxy || normalizedOwnHost.isEmpty()) {
            null
        } else {
            OwnProxyCredentials(
                hostname = normalizedOwnHost,
                username = ownUser.ifEmpty { null },
                password = ownPass.ifEmpty { null }
            )
        }

        if (shouldUpdateApiKey) {
            apiKeyLoadGen.incrementAndGet()
            cachedApiKey = key
            apiKeyLoaded = true
            apiKeyEdited = false
        }
        if (shouldUpdateOwnProxy) {
            ownProxyLoadGen.incrementAndGet()
            cachedOwnProxy = nextProxy
            ownProxyLoaded = true
            ownProxyEdited = false
            populateFields { ownProxyHostField?.text = normalizedOwnHost }
        }

        if (shouldUpdateApiKey || shouldUpdateOwnProxy) {
            ApplicationManager.getApplication().executeOnPooledThread {
                val store = ApiClayCredentialStore.getInstance()
                if (shouldUpdateApiKey) {
                    if (key.isEmpty()) {
                        store.clearApiKey()
                    } else {
                        store.setApiKey(key)
                    }
                }
                if (shouldUpdateOwnProxy) {
                    if (nextProxy == null) {
                        store.clearOwnProxy()
                    } else {
                        store.setOwnProxy(nextProxy)
                    }
                }
            }
        }
    }

    override fun reset() {
        val state = ApiClaySettingsState.getInstance().state
        baseUrlField?.text = state.baseUrl
        renderModeBox?.selectedItem = state.defaultRenderMode
        htmlFormatBox?.selectedItem = state.defaultHtmlFormat
        proxyConfigField?.text = state.defaultProxyConfig
        clientAppIdField?.text = state.defaultClientAppId

        apiKeyEdited = false
        ownProxyEdited = false
        populateFields {
            if (apiKeyLoaded) {
                apiKeyField?.text = cachedApiKey
            }
            if (ownProxyLoaded) {
                ownProxyHostField?.text = cachedOwnProxy?.hostname.orEmpty()
                ownProxyUserField?.text = cachedOwnProxy?.username.orEmpty()
                ownProxyPassField?.text = cachedOwnProxy?.password.orEmpty()
            }
        }

        val keyGen = apiKeyLoadGen.incrementAndGet()
        val proxyGen = ownProxyLoadGen.incrementAndGet()
        ApplicationManager.getApplication().executeOnPooledThread {
            val store = ApiClayCredentialStore.getInstance()
            val loadedKey = store.getApiKey().orEmpty()
            val loadedProxy = store.getOwnProxy()
            SwingUtilities.invokeLater {
                if (disposed) return@invokeLater
                if (apiKeyLoadGen.get() == keyGen) {
                    cachedApiKey = loadedKey
                    apiKeyLoaded = true
                    if (!apiKeyEdited) {
                        populateFields { apiKeyField?.text = loadedKey }
                    }
                }
                if (ownProxyLoadGen.get() == proxyGen) {
                    cachedOwnProxy = loadedProxy
                    ownProxyLoaded = true
                    if (!ownProxyEdited) {
                        populateFields {
                            ownProxyHostField?.text = loadedProxy?.hostname.orEmpty()
                            ownProxyUserField?.text = loadedProxy?.username.orEmpty()
                            ownProxyPassField?.text = loadedProxy?.password.orEmpty()
                        }
                    }
                }
            }
        }
    }

    override fun disposeUIResources() {
        disposed = true
        panel = null
        apiKeyField = null
        baseUrlField = null
        renderModeBox = null
        htmlFormatBox = null
        proxyConfigField = null
        ownProxyHostField = null
        ownProxyUserField = null
        ownProxyPassField = null
        clientAppIdField = null
    }
}
