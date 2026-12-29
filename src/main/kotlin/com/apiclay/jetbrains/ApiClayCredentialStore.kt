package com.apiclay.jetbrains

import com.google.gson.Gson
import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.Credentials
import com.intellij.credentialStore.generateServiceName
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service

/**
 * Stores the ApiClay buyer API key and optional own-proxy credentials exclusively
 * in JetBrains PasswordSafe (OS Keychain / KeePass). Secrets are never written
 * to PersistentStateComponent XML.
 */
@Service(Service.Level.APP)
class ApiClayCredentialStore {
    private val gson = Gson()

    companion object {
        private const val SUBSYSTEM = "com.apiclay.jetbrains"
        private const val ACCOUNT_KEY = "buyer_api_key"
        private const val OWN_PROXY_KEY = "own_proxy_credentials"

        fun getInstance(): ApiClayCredentialStore =
            ApplicationManager.getApplication().getService(ApiClayCredentialStore::class.java)

        internal fun createCredentialAttributes(): CredentialAttributes =
            CredentialAttributes(generateServiceName(SUBSYSTEM, ACCOUNT_KEY))

        internal fun createOwnProxyAttributes(): CredentialAttributes =
            CredentialAttributes(generateServiceName(SUBSYSTEM, OWN_PROXY_KEY))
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

    fun getOwnProxy(): OwnProxyCredentials? {
        val raw = PasswordSafe.instance.getPassword(createOwnProxyAttributes())?.trim() ?: return null
        if (raw.isEmpty()) return null
        return try {
            val parsed = gson.fromJson(raw, OwnProxyCredentials::class.java)
            parsed?.takeIf { it.hostname.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    fun setOwnProxy(creds: OwnProxyCredentials?) {
        if (creds == null || creds.hostname.isBlank()) {
            clearOwnProxy()
            return
        }
        val normalized = OwnProxyCredentials(
            hostname = ApiClayClient.validateOwnProxyHostname(creds.hostname),
            username = creds.username?.trim()?.takeIf { it.isNotEmpty() },
            password = creds.password?.takeIf { it.isNotEmpty() }
        )
        PasswordSafe.instance.set(
            createOwnProxyAttributes(),
            Credentials(OWN_PROXY_KEY, gson.toJson(normalized))
        )
    }

    fun clearOwnProxy() {
        PasswordSafe.instance.set(createOwnProxyAttributes(), null)
    }
}
