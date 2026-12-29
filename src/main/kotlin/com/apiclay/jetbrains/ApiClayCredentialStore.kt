package com.apiclay.jetbrains

import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.Credentials
import com.intellij.credentialStore.generateServiceName
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service

/**
 * Stores the ApiClay buyer API key exclusively in JetBrains PasswordSafe
 * (OS Keychain / KeePass). Secrets are never written to PersistentStateComponent XML.
 */
@Service(Service.Level.APP)
class ApiClayCredentialStore {
    companion object {
        private const val SUBSYSTEM = "com.apiclay.jetbrains"
        private const val ACCOUNT_KEY = "buyer_api_key"

        fun getInstance(): ApiClayCredentialStore =
            ApplicationManager.getApplication().getService(ApiClayCredentialStore::class.java)

        internal fun createCredentialAttributes(): CredentialAttributes =
            CredentialAttributes(generateServiceName(SUBSYSTEM, ACCOUNT_KEY))
    }

    fun getApiKey(): String? {
        val raw = PasswordSafe.instance.getPassword(createCredentialAttributes())
        return raw?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun setApiKey(apiKey: String) {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) {
            clearApiKey()
            return
        }
        ApiClayClient.validateHeaderValue("Authorization", "Bearer $trimmed")
        PasswordSafe.instance.set(createCredentialAttributes(), Credentials(ACCOUNT_KEY, trimmed))
    }

    fun clearApiKey() {
        PasswordSafe.instance.set(createCredentialAttributes(), null)
    }

    fun hasApiKey(): Boolean = getApiKey() != null
}
