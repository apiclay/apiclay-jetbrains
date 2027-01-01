package com.apiclay.jetbrains

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage

/**
 * Persists ONLY non-secret ApiClay settings.
 * Buyer API keys are stored separately in [ApiClayCredentialStore] via PasswordSafe.
 */
@Service(Service.Level.APP)
@State(
    name = "com.apiclay.jetbrains.ApiClaySettingsState",
    storages = [Storage("apiclay.xml")]
)
class ApiClaySettingsState : PersistentStateComponent<ApiClaySettingsState.State> {
    data class State(
        var baseUrl: String = ApiClayConstants.DEFAULT_BASE_URL,
        var defaultRenderMode: String = "auto",
        var defaultHtmlFormat: String = "markdown",
        var defaultProxyConfig: String = ApiClayConstants.DEFAULT_PROXY_CONFIG,
        var defaultClientAppId: String = "",
        var timeoutMs: Long = 120_000L
    )

    private var internalState = State()

    override fun getState(): State = internalState

    override fun loadState(state: State) {
        internalState = state
    }

    fun createClient(): ApiClayClient = ApiClayClient(
        baseUrl = internalState.baseUrl.ifBlank { ApiClayConstants.DEFAULT_BASE_URL },
        timeoutMs = internalState.timeoutMs.coerceIn(1_000L, 120_000L)
    )

    companion object {
        fun getInstance(): ApiClaySettingsState =
            ApplicationManager.getApplication().getService(ApiClaySettingsState::class.java)
    }
}
