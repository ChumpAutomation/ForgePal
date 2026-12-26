package com.example.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.URI
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class ApiProfile(
    val id: String,
    val providerName: String,
    val baseUrl: String,
    val apiKey: String,
    val defaultModelId: String,
    val inputPricePer1MUsd: Double = DEFAULT_INPUT_PRICE_PER_1M,
    val outputPricePer1MUsd: Double = DEFAULT_OUTPUT_PRICE_PER_1M,
) {
    val maskedApiKey: String
        get() {
            val trimmed = apiKey.trim()
            if (trimmed.isEmpty()) return "Not set"
            if (trimmed.length <= 8) return "••••" + trimmed.takeLast(2)
            return "${trimmed.take(3)}••••${trimmed.takeLast(4)}"
        }

    val hostLabel: String
        get() = runCatching { URI(baseUrl).host ?: baseUrl }.getOrDefault(baseUrl)

    companion object {
        const val DEFAULT_INPUT_PRICE_PER_1M = 0.50
        const val DEFAULT_OUTPUT_PRICE_PER_1M = 1.50
    }
}

enum class ProviderPreset(
    val providerName: String,
    val baseUrl: String,
    val defaultModelId: String,
    val inputPricePer1MUsd: Double,
    val outputPricePer1MUsd: Double,
) {
    OPENROUTER(
        providerName = "OpenRouter",
        baseUrl = "https://openrouter.ai/api/v1",
        defaultModelId = "anthropic/claude-sonnet-4",
        inputPricePer1MUsd = 3.00,
        outputPricePer1MUsd = 15.00,
    ),
    OPENAI(
        providerName = "OpenAI",
        baseUrl = "https://api.openai.com/v1",
        defaultModelId = "gpt-4.1-mini",
        inputPricePer1MUsd = 0.40,
        outputPricePer1MUsd = 1.60,
    ),
    ANTHROPIC_COMPAT(
        providerName = "Anthropic-Compatible",
        baseUrl = "https://api.anthropic.com/v1",
        defaultModelId = "claude-sonnet-4-20250514",
        inputPricePer1MUsd = 3.00,
        outputPricePer1MUsd = 15.00,
    ),
    GROQ(
        providerName = "Groq",
        baseUrl = "https://api.groq.com/openai/v1",
        defaultModelId = "llama-3.3-70b-versatile",
        inputPricePer1MUsd = 0.59,
        outputPricePer1MUsd = 0.79,
    ),
    LOCAL_OPENAI(
        providerName = "Ollama / Local Server",
        baseUrl = "http://127.0.0.1:11434/v1",
        defaultModelId = "qwen3:4b",
        inputPricePer1MUsd = 0.0,
        outputPricePer1MUsd = 0.0,
    ),
}

interface SecretCipher {
    fun encrypt(plainText: String): String
    fun decrypt(encoded: String): String?
}

/**
 * Hardware-backed Android Keystore AES-256-GCM cipher.
 * Avoids deprecated security-crypto wrappers while ensuring keys never sit in plaintext prefs.
 */
class AndroidKeystoreCipher(
    private val keyAlias: String = KEY_ALIAS,
) : SecretCipher {

    override fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + ciphertext.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(ciphertext, 0, combined, 1 + iv.size, ciphertext.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    override fun decrypt(encoded: String): String? {
        return runCatching {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size < 2) return null
            val ivLen = combined[0].toInt() and 0xFF
            if (ivLen <= 0 || combined.size <= 1 + ivLen) return null
            val iv = combined.copyOfRange(1, 1 + ivLen)
            val ciphertext = combined.copyOfRange(1 + ivLen, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_ALIAS = "forgepal_byok_aes256_gcm"
    }
}

sealed interface ProfileSaveResult {
    data class Success(val profile: ApiProfile) : ProfileSaveResult
    data class ValidationError(val message: String) : ProfileSaveResult
}

class ApiCredentialStore(
    context: Context,
    private val cipher: SecretCipher = AndroidKeystoreCipher(),
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _profiles = MutableStateFlow(loadProfiles())
    val profiles: StateFlow<List<ApiProfile>> = _profiles.asStateFlow()

    private val _activeProfileId = MutableStateFlow(prefs.getString(KEY_ACTIVE_PROFILE_ID, null))
    val activeProfileId: StateFlow<String?> = _activeProfileId.asStateFlow()

    private val _spendCapUsd = MutableStateFlow(
        prefs.getString(KEY_SPEND_CAP_USD, null)?.toDoubleOrNull()?.coerceAtLeast(0.01)
            ?: DEFAULT_SPEND_CAP_USD,
    )
    val spendCapUsd: StateFlow<Double> = _spendCapUsd.asStateFlow()

    fun getActiveProfile(): ApiProfile? {
        val current = _profiles.value
        val activeId = _activeProfileId.value
        return current.firstOrNull { it.id == activeId } ?: current.firstOrNull()
    }

    fun upsertProfile(
        existingId: String? = null,
        providerName: String,
        baseUrl: String,
        apiKey: String,
        defaultModelId: String,
        inputPricePer1MUsd: Double = ApiProfile.DEFAULT_INPUT_PRICE_PER_1M,
        outputPricePer1MUsd: Double = ApiProfile.DEFAULT_OUTPUT_PRICE_PER_1M,
    ): ProfileSaveResult {
        val cleanName = providerName.trim()
        if (cleanName.isEmpty()) {
            return ProfileSaveResult.ValidationError("Provider name is required.")
        }
        val normalizedUrl = validateByokBaseUrl(baseUrl, allowLocalEndpoint = true)
            ?: return ProfileSaveResult.ValidationError(
                "Endpoint must be a valid HTTPS URL (or http:// for localhost/LAN compatible servers).",
            )
        val cleanModel = defaultModelId.trim()
        if (cleanModel.isEmpty()) {
            return ProfileSaveResult.ValidationError("Default model ID is required.")
        }
        val existingProfile = existingId?.let { id -> _profiles.value.firstOrNull { it.id == id } }
        val isLocalEndpoint = isLocalOrLanUrl(normalizedUrl)
        val rawKey = apiKey.trim().ifEmpty { existingProfile?.apiKey.orEmpty() }
        val cleanKey = if (rawKey.isEmpty() && isLocalEndpoint) "local-no-key" else rawKey
        if (cleanKey.isEmpty()) {
            return ProfileSaveResult.ValidationError("API key is required for remote HTTPS endpoints.")
        }

        val profile = ApiProfile(
            id = existingId ?: "api-${UUID.randomUUID().toString().take(8)}",
            providerName = cleanName,
            baseUrl = normalizedUrl,
            apiKey = cleanKey,
            defaultModelId = cleanModel,
            inputPricePer1MUsd = inputPricePer1MUsd.coerceAtLeast(0.0),
            outputPricePer1MUsd = outputPricePer1MUsd.coerceAtLeast(0.0),
        )

        val updated = _profiles.value.toMutableList()
        val idx = updated.indexOfFirst { it.id == profile.id }
        if (idx >= 0) updated[idx] = profile else updated.add(profile)

        persistProfiles(updated)
        _profiles.value = updated
        if (_activeProfileId.value == null || idx < 0 && updated.size == 1) {
            setActiveProfile(profile.id)
        }
        return ProfileSaveResult.Success(profile)
    }

    fun setActiveProfile(profileId: String) {
        if (_profiles.value.any { it.id == profileId }) {
            prefs.edit().putString(KEY_ACTIVE_PROFILE_ID, profileId).apply()
            _activeProfileId.value = profileId
        }
    }

    fun deleteProfile(profileId: String) {
        val updated = _profiles.value.filterNot { it.id == profileId }
        persistProfiles(updated)
        _profiles.value = updated
        if (_activeProfileId.value == profileId) {
            val nextId = updated.firstOrNull()?.id
            prefs.edit().putString(KEY_ACTIVE_PROFILE_ID, nextId).apply()
            _activeProfileId.value = nextId
        }
    }

    fun updateSpendCapUsd(capUsd: Double) {
        val safeCap = capUsd.coerceIn(0.01, 1000.0)
        prefs.edit().putString(KEY_SPEND_CAP_USD, safeCap.toString()).apply()
        _spendCapUsd.value = safeCap
    }

    private fun persistProfiles(profiles: List<ApiProfile>) {
        val array = JSONArray()
        for (p in profiles) {
            val obj = JSONObject().apply {
                put("id", p.id)
                put("providerName", p.providerName)
                put("baseUrl", p.baseUrl)
                put("apiKey", p.apiKey)
                put("defaultModelId", p.defaultModelId)
                put("inputPricePer1MUsd", p.inputPricePer1MUsd)
                put("outputPricePer1MUsd", p.outputPricePer1MUsd)
            }
            array.put(obj)
        }
        val encrypted = cipher.encrypt(array.toString())
        prefs.edit().putString(KEY_ENCRYPTED_PROFILES, encrypted).apply()
    }

    private fun loadProfiles(): List<ApiProfile> {
        val encrypted = prefs.getString(KEY_ENCRYPTED_PROFILES, null) ?: return emptyList()
        val decrypted = cipher.decrypt(encrypted) ?: return emptyList()
        return runCatching {
            val array = JSONArray(decrypted)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    add(
                        ApiProfile(
                            id = obj.getString("id"),
                            providerName = obj.getString("providerName"),
                            baseUrl = obj.getString("baseUrl"),
                            apiKey = obj.getString("apiKey"),
                            defaultModelId = obj.getString("defaultModelId"),
                            inputPricePer1MUsd = obj.optDouble(
                                "inputPricePer1MUsd",
                                ApiProfile.DEFAULT_INPUT_PRICE_PER_1M,
                            ),
                            outputPricePer1MUsd = obj.optDouble(
                                "outputPricePer1MUsd",
                                ApiProfile.DEFAULT_OUTPUT_PRICE_PER_1M,
                            ),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    companion object {
        private const val PREFS_NAME = "forgepal_encrypted_providers"
        private const val KEY_ENCRYPTED_PROFILES = "profiles_aes_gcm"
        private const val KEY_ACTIVE_PROFILE_ID = "active_profile_id"
        private const val KEY_SPEND_CAP_USD = "session_spend_cap_usd"
        const val DEFAULT_SPEND_CAP_USD = 0.50

        /**
         * Restricts BYOK endpoints to public HTTPS URLs without embedded credentials
         * to prevent cleartext key transmission and private-network redirects.
         */
        fun validateAndNormalizeBaseUrl(rawUrl: String): String? {
            val trimmed = rawUrl.trim().trimEnd('/')
            if (trimmed.isEmpty()) return null
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            if (!"https".equals(uri.scheme, ignoreCase = true)) return null
            if (!uri.userInfo.isNullOrEmpty()) return null
            val host = uri.host?.lowercase() ?: return null
            if (host == "localhost" || host.endsWith(".local")) return null
            if (isPrivateOrLoopbackLiteral(host)) return null
            return uri.toString().trimEnd('/')
        }

        fun validateByokBaseUrl(rawUrl: String, allowLocalEndpoint: Boolean = false): String? {
            val publicHttps = validateAndNormalizeBaseUrl(rawUrl)
            if (publicHttps != null) return publicHttps
            if (!allowLocalEndpoint) return null
            val trimmed = rawUrl.trim().trimEnd('/')
            if (trimmed.isEmpty()) return null
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            if (!uri.userInfo.isNullOrEmpty()) return null
            val host = uri.host?.lowercase() ?: return null
            val isLocalOrLan = host == "localhost" || host.endsWith(".local") || isPrivateOrLoopbackLiteral(host)
            return if (isLocalOrLan) uri.toString().trimEnd('/') else null
        }

        fun isLocalOrLanUrl(rawUrl: String): Boolean {
            val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
            val host = uri.host?.lowercase() ?: return false
            return host == "localhost" || host.endsWith(".local") || isPrivateOrLoopbackLiteral(host)
        }

        private fun isPrivateOrLoopbackLiteral(host: String): Boolean {
            val looksLikeIp = host.all { it.isDigit() || it == '.' || it == ':' }
            if (!looksLikeIp) return false
            return runCatching {
                val addr = InetAddress.getByName(host)
                addr.isLoopbackAddress ||
                    addr.isLinkLocalAddress ||
                    addr.isSiteLocalAddress ||
                    addr.isAnyLocalAddress
            }.getOrDefault(true)
        }
    }
}
