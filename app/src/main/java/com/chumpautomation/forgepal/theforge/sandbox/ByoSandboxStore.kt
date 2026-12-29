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
import java.net.InetAddress
import java.net.URI

data class ByoSandboxConfig(
    val serverUrl: String = "",
    val apiToken: String = "",
    val displayName: String = "",
    val allowHttpOnLan: Boolean = false,
    val syncMetadata: SandboxSyncMetadata = SandboxSyncMetadata(),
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
    private val dnsResolver: (String) -> List<InetAddress> = { host -> InetAddress.getAllByName(host).toList() },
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
        val normalizedUrl = validateSandboxUrl(serverUrl, allowHttpOnLan, dnsResolver)
            ?: throw IllegalArgumentException(
                if (allowHttpOnLan) {
                    "Server URL must be https:// (or http:// resolving strictly to loopback/RFC1918 LAN)."
                } else {
                    "Server URL must use https:// (enable 'Allow HTTP on LAN' for local HTTP)."
                },
            )
        val trimmedToken = apiToken.trim()
        require(trimmedToken.isNotEmpty()) { "API token is required." }

        val existing = _config.value
        val preservedSync = if (existing.syncMetadata.matchesServer(normalizedUrl)) {
            existing.syncMetadata
        } else {
            SandboxSyncMetadata()
        }

        val updated = ByoSandboxConfig(
            serverUrl = normalizedUrl,
            apiToken = trimmedToken,
            displayName = displayName.trim().ifBlank { "Custom Sandbox" },
            allowHttpOnLan = allowHttpOnLan,
            syncMetadata = preservedSync,
        )
        prefs.edit()
            .putString(KEY_SERVER_URL, updated.serverUrl)
            .putString(KEY_DISPLAY_NAME, updated.displayName)
            .putBoolean(KEY_ALLOW_HTTP_LAN, updated.allowHttpOnLan)
            .putString(KEY_API_TOKEN_ENC, cipher.encrypt(updated.apiToken))
            .putSyncMetadata(preservedSync)
            .commit()
        _config.value = updated
        updated
    }

    fun saveSyncMetadata(metadata: SandboxSyncMetadata) {
        val current = _config.value
        val updated = current.copy(syncMetadata = metadata)
        prefs.edit()
            .putSyncMetadata(metadata)
            .commit()
        _config.value = updated
    }

    fun clearSyncMetadata() {
        saveSyncMetadata(SandboxSyncMetadata())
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

    private fun SharedPreferences.Editor.putSyncMetadata(meta: SandboxSyncMetadata): SharedPreferences.Editor =
        putString(KEY_SYNC_SERVER_URL, meta.syncedServerUrl)
            .putString(KEY_SYNC_COMPILER_VERSION, meta.compilerVersion)
            .putString(KEY_SYNC_SIGNER_VERSION, meta.signerVersion)
            .putString(KEY_SYNC_BUNDLE_VERSION, meta.bundleVersion)
            .putString(KEY_SYNC_BUNDLE_SHA256, meta.bundleSha256)
            .putString(KEY_SYNC_SIGNING_POLICY, meta.signingPolicy)
            .putLong(KEY_SYNC_AT_MS, meta.syncedAtEpochMs)

    private fun loadPersisted(): ByoSandboxConfig {
        val url = prefs.getString(KEY_SERVER_URL, "").orEmpty()
        val name = prefs.getString(KEY_DISPLAY_NAME, "").orEmpty()
        val allowLan = prefs.getBoolean(KEY_ALLOW_HTTP_LAN, false)
        val encToken = prefs.getString(KEY_API_TOKEN_ENC, null)
        val token = if (encToken.isNullOrBlank()) "" else cipher.decrypt(encToken).orEmpty()
        val syncMeta = SandboxSyncMetadata(
            syncedServerUrl = prefs.getString(KEY_SYNC_SERVER_URL, "").orEmpty(),
            compilerVersion = prefs.getString(KEY_SYNC_COMPILER_VERSION, "").orEmpty(),
            signerVersion = prefs.getString(KEY_SYNC_SIGNER_VERSION, "").orEmpty(),
            bundleVersion = prefs.getString(KEY_SYNC_BUNDLE_VERSION, "").orEmpty(),
            bundleSha256 = prefs.getString(KEY_SYNC_BUNDLE_SHA256, "").orEmpty(),
            signingPolicy = prefs.getString(
                KEY_SYNC_SIGNING_POLICY,
                RemoteSigningPolicy.EPHEMERAL_DEBUG_ONLY.wireValue,
            ).orEmpty(),
            syncedAtEpochMs = prefs.getLong(KEY_SYNC_AT_MS, 0L),
        )
        return ByoSandboxConfig(
            serverUrl = url,
            apiToken = token,
            displayName = name,
            allowHttpOnLan = allowLan,
            syncMetadata = syncMeta,
        )
    }

    companion object {
        const val PREFS_NAME = "forgepal_byo_sandbox"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_DISPLAY_NAME = "display_name"
        private const val KEY_ALLOW_HTTP_LAN = "allow_http_lan"
        private const val KEY_API_TOKEN_ENC = "api_token_enc"
        private const val KEY_SYNC_SERVER_URL = "sync_server_url"
        private const val KEY_SYNC_COMPILER_VERSION = "sync_compiler_version"
        private const val KEY_SYNC_SIGNER_VERSION = "sync_signer_version"
        private const val KEY_SYNC_BUNDLE_VERSION = "sync_bundle_version"
        private const val KEY_SYNC_BUNDLE_SHA256 = "sync_bundle_sha256"
        private const val KEY_SYNC_SIGNING_POLICY = "sync_signing_policy"
        private const val KEY_SYNC_AT_MS = "sync_at_ms"

        fun validateSandboxUrl(rawUrl: String, allowHttpOnLan: Boolean): String? =
            validateSandboxUrl(rawUrl, allowHttpOnLan) { host -> InetAddress.getAllByName(host).toList() }

        fun validateSandboxUrl(
            rawUrl: String,
            allowHttpOnLan: Boolean,
            dnsResolver: (String) -> List<InetAddress>,
        ): String? {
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
                    LanHostValidator.validateLanBaseUrl(trimmed, dnsResolver)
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
