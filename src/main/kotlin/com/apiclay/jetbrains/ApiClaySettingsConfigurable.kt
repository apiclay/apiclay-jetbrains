package com.apiclay.jetbrains

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.Messages
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPasswordField
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import java.awt.FlowLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities

class ApiClaySettingsConfigurable : SearchableConfigurable {
    private var apiKeyField: JBPasswordField? = null
    private var baseUrlField: JBTextField? = null
    private var renderModeBox: ComboBox<String>? = null
    private var htmlFormatBox: ComboBox<String>? = null
    private var proxyConfigField: JBTextField? = null
    private var clientAppIdField: JBTextField? = null
    private var panel: JPanel? = null

    override fun getId(): String = "com.apiclay.jetbrains.settings"

    override fun getDisplayName(): String = "ApiClay"

    override fun createComponent(): JComponent {
        val keyField = JBPasswordField().apply { columns = 36 }
        val urlField = JBTextField(36)
        val renderBox = ComboBox(ApiClayConstants.RENDER_MODES.toTypedArray())
        val htmlBox = ComboBox(ApiClayConstants.HTML_OUTPUT_FORMATS.toTypedArray())
        val proxyField = JBTextField(36)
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
                keyField.text = ""
                ApiClayCredentialStore.getInstance().clearApiKey()
                Messages.showInfoMessage("Cleared ApiClay API key from PasswordSafe.", "ApiClay")
            }
        }

        val buttonRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
            add(testButton)
            add(clearKeyButton)
        }

        apiKeyField = keyField
        baseUrlField = urlField
        renderModeBox = renderBox
        htmlFormatBox = htmlBox
        proxyConfigField = proxyField
        clientAppIdField = appIdField

        reset()

        val built = FormBuilder.createFormBuilder()
            .addLabeledComponent(JBLabel("Buyer API Key (PasswordSafe):"), keyField, 1, false)
            .addComponent(JBLabel("Generate keys at https://apiclay.com/dashboard/keys - stored securely in OS Keychain."))
            .addLabeledComponent(JBLabel("Gateway Base URL:"), urlField, 1, false)
            .addLabeledComponent(JBLabel("Default X-ApiClay-Render:"), renderBox, 1, false)
            .addLabeledComponent(JBLabel("Default X-ApiClay-Html:"), htmlBox, 1, false)
            .addLabeledComponent(JBLabel("Default X-Proxy-Config (JSON):"), proxyField, 1, false)
            .addLabeledComponent(JBLabel("Public Client App ID (app_...):"), appIdField, 1, false)
            .addComponent(JBLabel("Only enter a public app_... ID for @apiclay/web snippets - never a secret apiclay_* key."))
            .addComponent(buttonRow)
            .addComponentFillVertically(JPanel(), 0)
            .panel

        panel = built
        return built
    }

    override fun isModified(): Boolean {
        val state = ApiClaySettingsState.getInstance().state
        val savedKey = ApiClayCredentialStore.getInstance().getApiKey().orEmpty()
        val currentKey = String(apiKeyField?.password ?: charArrayOf()).trim()
        return currentKey != savedKey ||
            baseUrlField?.text?.trim().orEmpty() != state.baseUrl ||
            (renderModeBox?.selectedItem as? String).orEmpty() != state.defaultRenderMode ||
            (htmlFormatBox?.selectedItem as? String).orEmpty() != state.defaultHtmlFormat ||
            proxyConfigField?.text?.trim().orEmpty() != state.defaultProxyConfig ||
            clientAppIdField?.text?.trim().orEmpty() != state.defaultClientAppId
    }

    override fun apply() {
        val baseUrl = ApiClayClient.validateBaseUrl(baseUrlField?.text)
        val proxyText = proxyConfigField?.text?.trim().orEmpty()
        if (proxyText.isNotEmpty()) {
            ApiClayClient.normalizeProxyConfig(proxyText)
        }
        val appId = clientAppIdField?.text?.trim().orEmpty()
        if (appId.isNotEmpty()) {
            SnippetGenerator.validateClientAppId(appId)
        }

        val state = ApiClaySettingsState.getInstance().state
        state.baseUrl = baseUrl
        state.defaultRenderMode = (renderModeBox?.selectedItem as? String) ?: "auto"
        state.defaultHtmlFormat = (htmlFormatBox?.selectedItem as? String) ?: "markdown"
        state.defaultProxyConfig = proxyText.ifEmpty { ApiClayConstants.DEFAULT_PROXY_CONFIG }
        state.defaultClientAppId = appId

        val key = String(apiKeyField?.password ?: charArrayOf()).trim()
        if (key.isEmpty()) {
            ApiClayCredentialStore.getInstance().clearApiKey()
        } else {
            ApiClayCredentialStore.getInstance().setApiKey(key)
        }
    }

    override fun reset() {
        val state = ApiClaySettingsState.getInstance().state
        apiKeyField?.text = ApiClayCredentialStore.getInstance().getApiKey().orEmpty()
        baseUrlField?.text = state.baseUrl
        renderModeBox?.selectedItem = state.defaultRenderMode
        htmlFormatBox?.selectedItem = state.defaultHtmlFormat
        proxyConfigField?.text = state.defaultProxyConfig
        clientAppIdField?.text = state.defaultClientAppId
    }

    override fun disposeUIResources() {
        panel = null
        apiKeyField = null
        baseUrlField = null
        renderModeBox = null
        htmlFormatBox = null
        proxyConfigField = null
        clientAppIdField = null
    }
}
