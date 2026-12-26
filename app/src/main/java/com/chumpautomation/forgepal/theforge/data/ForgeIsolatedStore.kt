package com.chumpautomation.forgepal.theforge.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ForgeProvider(
    val secretPrefKey: String?,
) {
    LOCAL_ONLY(secretPrefKey = null),
    AI_STUDIO(secretPrefKey = ForgeIsolatedStore.KEY_AI_STUDIO),
    OPENROUTER(secretPrefKey = ForgeIsolatedStore.KEY_OPENROUTER),
}

data class ForgeGateState(
    val isEnabled: Boolean = false,
    val disclaimerAcceptedVersion: Int = 0,
    val activeProvider: ForgeProvider = ForgeProvider.LOCAL_ONLY,
    val hasAiStudioKey: Boolean = false,
    val hasOpenRouterKey: Boolean = false,
) {
    val isHybridActive: Boolean
        get() = isEnabled && disclaimerAcceptedVersion >= 1
}

class ForgeIsolatedStore(
    context: Context,
    private val onDisableTeardown: () -> Unit = {},
) {
    private val appContext = context.applicationContext
    private val lock = Any()

    private val gatePrefs: SharedPreferences =
        appContext.getSharedPreferences(GATE_PREFS_NAME, Context.MODE_PRIVATE)

    @Suppress("DEPRECATION")
    private val secretPrefs: SharedPreferences = createEncryptedSecretPrefs(appContext)

    private val _gateState = MutableStateFlow(readPersistedState())
    val gateState: StateFlow<ForgeGateState> = _gateState.asStateFlow()

    fun enableForge(acceptedVersion: Int, provider: ForgeProvider) {
        require(acceptedVersion >= 1) {
            "acceptedVersion must be >= 1 to enable hybrid mode."
        }
        synchronized(lock) {
            gatePrefs.edit()
                .putBoolean(KEY_IS_ENABLED, true)
                .putInt(KEY_DISCLAIMER_ACCEPTED_VERSION, acceptedVersion)
                .putString(KEY_ACTIVE_PROVIDER, provider.name)
                .commit()
            _gateState.value = readPersistedState()
        }
    }

    fun setProvider(provider: ForgeProvider) {
        synchronized(lock) {
            gatePrefs.edit()
                .putString(KEY_ACTIVE_PROVIDER, provider.name)
                .commit()
            _gateState.value = readPersistedState()
        }
    }

    fun saveApiKey(provider: ForgeProvider, apiKey: String) {
        val prefKey = provider.secretPrefKey ?: return
        val trimmed = apiKey.trim()
        synchronized(lock) {
            val editor = secretPrefs.edit()
            if (trimmed.isEmpty()) {
                editor.remove(prefKey)
            } else {
                editor.putString(prefKey, trimmed)
            }
            editor.commit()
            _gateState.value = readPersistedState()
        }
    }

    fun getApiKey(provider: ForgeProvider): String? {
        val prefKey = provider.secretPrefKey ?: return null
        synchronized(lock) {
            return secretPrefs.getString(prefKey, null)?.takeIf { it.isNotBlank() }
        }
    }

    fun hasApiKey(provider: ForgeProvider): Boolean = getApiKey(provider) != null

    fun disableAndPurgeKeys() {
        synchronized(lock) {
            gatePrefs.edit()
                .putBoolean(KEY_IS_ENABLED, false)
                .putInt(KEY_DISCLAIMER_ACCEPTED_VERSION, 0)
                .putString(KEY_ACTIVE_PROVIDER, ForgeProvider.LOCAL_ONLY.name)
                .commit()
            secretPrefs.edit()
                .clear()
                .commit()
            _gateState.value = ForgeGateState(
                isEnabled = false,
                disclaimerAcceptedVersion = 0,
                activeProvider = ForgeProvider.LOCAL_ONLY,
                hasAiStudioKey = false,
                hasOpenRouterKey = false,
            )
        }
        onDisableTeardown()
    }

    private fun readPersistedState(): ForgeGateState {
        val isEnabled = gatePrefs.getBoolean(KEY_IS_ENABLED, false)
        val version = gatePrefs.getInt(KEY_DISCLAIMER_ACCEPTED_VERSION, 0)
        val rawProvider = gatePrefs.getString(KEY_ACTIVE_PROVIDER, null)
        val provider = rawProvider
            ?.let { name -> ForgeProvider.entries.firstOrNull { it.name == name } }
            ?: ForgeProvider.LOCAL_ONLY
        val hasAiStudio = secretPrefs.getString(KEY_AI_STUDIO, null)?.isNotBlank() == true
        val hasOpenRouter = secretPrefs.getString(KEY_OPENROUTER, null)?.isNotBlank() == true

        return ForgeGateState(
            isEnabled = isEnabled,
            disclaimerAcceptedVersion = version,
            activeProvider = provider,
            hasAiStudioKey = hasAiStudio,
            hasOpenRouterKey = hasOpenRouter,
        )
    }

    @Suppress("DEPRECATION")
    private fun createEncryptedSecretPrefs(context: Context): SharedPreferences {
        if ("robolectric".equals(Build.FINGERPRINT, ignoreCase = true)) {
            return context.getSharedPreferences(SECRETS_PREFS_NAME, Context.MODE_PRIVATE)
        }
        val masterKey = MasterKey.Builder(context, MASTER_KEY_ALIAS)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()

        return EncryptedSharedPreferences.create(
            context,
            SECRETS_PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    companion object {
        const val GATE_PREFS_NAME = "forge_gate_prefs"
        const val SECRETS_PREFS_NAME = "forge_secrets"
        private const val MASTER_KEY_ALIAS = "theforge_master_key"

        private const val KEY_IS_ENABLED = "is_enabled"
        private const val KEY_DISCLAIMER_ACCEPTED_VERSION = "disclaimer_accepted_version"
        private const val KEY_ACTIVE_PROVIDER = "active_provider"

        const val KEY_AI_STUDIO = "ai_studio_key"
        const val KEY_OPENROUTER = "openrouter_key"
    }
}
