package com.chumpautomation.forgepal.theforge.sandbox

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.chumpautomation.forgepal.theforge.orchestrator.LanHostValidator
import com.example.core.security.AndroidKeystoreCipher
import com.example.core.security.ApiCredentialStore
import com.example.core.security.SecretCipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI

data class ByoSandboxConfig(
    val serverUrl: String = "",
    val apiToken: String = "",
    val displayName: String = "",
    val allowHttpOnLan: Boolean = false,
) {
    val isConfigured: Boolean
        get() = serverUrl.isNotBlank() && apiToken.isNotBlank()
}

private class NoOpRobolectricCipher : SecretCipher {
    override fun encrypt(plainText: String): String = plainText
    override fun decrypt(encoded: String): String? = encoded
}

class ByoSandboxStore(
    context: Context,
    private val cipher: SecretCipher = defaultCipher(),
) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    private val _config = MutableStateFlow(loadPersisted())
    val config: StateFlow<ByoSandboxConfig> = _config.asStateFlow()

    fun save(
        serverUrl: String,
        apiToken: String,
        displayName: String = "",
        allowHttpOnLan: Boolean = false,
    ): Result<ByoSandboxConfig> = runCatching {
        val normalizedUrl = validateSandboxUrl(serverUrl, allowHttpOnLan)
            ?: throw IllegalArgumentException(
                if (allowHttpOnLan) {
                    "Server URL must be https:// (or http:// on loopback/RFC1918 LAN)."
                } else {
                    "Server URL must use https:// (enable 'Allow HTTP on LAN' for local HTTP)."
                },
            )
        val trimmedToken = apiToken.trim()
        require(trimmedToken.isNotEmpty()) { "API token is required." }

        val updated = ByoSandboxConfig(
            serverUrl = normalizedUrl,
            apiToken = trimmedToken,
            displayName = displayName.trim().ifBlank { "Custom Sandbox" },
            allowHttpOnLan = allowHttpOnLan,
        )
        prefs.edit()
            .putString(KEY_SERVER_URL, updated.serverUrl)
            .putString(KEY_DISPLAY_NAME, updated.displayName)
            .putBoolean(KEY_ALLOW_HTTP_LAN, updated.allowHttpOnLan)
            .putString(KEY_API_TOKEN_ENC, cipher.encrypt(updated.apiToken))
            .commit()
        _config.value = updated
        updated
    }

    fun parsePairingJson(rawJson: String): Result<Pair<String, String>> = runCatching {
        val obj = json.parseToJsonElement(rawJson.trim()).jsonObject
        val url = obj["serverUrl"]?.jsonPrimitive?.content?.trim().orEmpty()
        val token = obj["apiToken"]?.jsonPrimitive?.content?.trim().orEmpty()
        require(url.isNotEmpty() && token.isNotEmpty()) {
            "Pairing JSON must contain non-empty 'serverUrl' and 'apiToken'."
        }
        url to token
    }

    fun clear() {
        prefs.edit().clear().commit()
        _config.value = ByoSandboxConfig()
    }

    private fun loadPersisted(): ByoSandboxConfig {
        val url = prefs.getString(KEY_SERVER_URL, "").orEmpty()
        val name = prefs.getString(KEY_DISPLAY_NAME, "").orEmpty()
        val allowLan = prefs.getBoolean(KEY_ALLOW_HTTP_LAN, false)
        val encToken = prefs.getString(KEY_API_TOKEN_ENC, null)
        val token = if (encToken.isNullOrBlank()) "" else cipher.decrypt(encToken).orEmpty()
        return ByoSandboxConfig(
            serverUrl = url,
            apiToken = token,
            displayName = name,
            allowHttpOnLan = allowLan,
        )
    }

    companion object {
        const val PREFS_NAME = "forgepal_byo_sandbox"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_DISPLAY_NAME = "display_name"
        private const val KEY_ALLOW_HTTP_LAN = "allow_http_lan"
        private const val KEY_API_TOKEN_ENC = "api_token_enc"

        fun validateSandboxUrl(rawUrl: String, allowHttpOnLan: Boolean): String? {
            val trimmed = rawUrl.trim().trimEnd('/')
            if (trimmed.isEmpty()) return null
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase() ?: return null
            if (!uri.userInfo.isNullOrEmpty()) return null
            if (uri.host.isNullOrBlank()) return null

            return when (scheme) {
                "https" -> uri.toString().trimEnd('/')
                "http" -> {
                    if (!allowHttpOnLan) return null
                    if (ApiCredentialStore.isLocalOrLanUrl(trimmed) ||
                        LanHostValidator.validateLanBaseUrl(trimmed) != null
                    ) {
                        uri.toString().trimEnd('/')
                    } else {
                        null
                    }
                }
                else -> null
            }
        }

        private fun defaultCipher(): SecretCipher =
            if ("robolectric".equals(Build.FINGERPRINT, ignoreCase = true)) {
                NoOpRobolectricCipher()
            } else {
                AndroidKeystoreCipher(keyAlias = "forgepal_byo_sandbox_aes256_gcm")
            }
    }
}
