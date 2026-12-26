package com.chumpautomation.forgepal.forge.data

import android.content.SharedPreferences
import com.chumpautomation.forgepal.forge.model.ForgeGateState
import com.chumpautomation.forgepal.forge.model.ForgeProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class ForgeSettingsRepository(
    private val prefs: SharedPreferences
) {
    private val stateLock = Any()
    private val _gateState = MutableStateFlow(loadGateState())
    val gateState: StateFlow<ForgeGateState> = _gateState.asStateFlow()

    fun enableForge(acceptedVersion: Int, provider: ForgeProvider) {
        synchronized(stateLock) {
            val nextState = ForgeGateState(
                isEnabled = true,
                disclaimerAcceptedVersion = acceptedVersion,
                activeProvider = provider
            )
            prefs.edit()
                .putBoolean(KEY_FORGE_ENABLED, nextState.isEnabled)
                .putInt(KEY_DISCLAIMER_ACCEPTED_VERSION, nextState.disclaimerAcceptedVersion)
                .putString(KEY_ACTIVE_PROVIDER, nextState.activeProvider.name)
                .apply()
            _gateState.value = nextState
        }
    }

    fun disableAndPurgeKeys() {
        synchronized(stateLock) {
            val resetState = ForgeGateState(
                isEnabled = false,
                disclaimerAcceptedVersion = 0,
                activeProvider = ForgeProvider.LOCAL_ONLY
            )
            prefs.edit()
                .putBoolean(KEY_FORGE_ENABLED, false)
                .putInt(KEY_DISCLAIMER_ACCEPTED_VERSION, 0)
                .putString(KEY_ACTIVE_PROVIDER, ForgeProvider.LOCAL_ONLY.name)
                .remove(KEY_AI_STUDIO_KEY)
                .remove(KEY_OPENROUTER_KEY)
                .apply()
            _gateState.value = resetState
        }
    }

    fun saveApiKey(provider: ForgeProvider, key: String) {
        val prefKey = keyForProvider(provider) ?: return
        val sanitized = key.trim()
        synchronized(stateLock) {
            prefs.edit().apply {
                if (sanitized.isEmpty()) {
                    remove(prefKey)
                } else {
                    putString(prefKey, sanitized)
                }
            }.apply()
        }
    }

    fun getApiKey(provider: ForgeProvider): String? {
        val prefKey = keyForProvider(provider) ?: return null
        return synchronized(stateLock) {
            prefs.getString(prefKey, null)?.takeIf { it.isNotBlank() }
        }
    }

    private fun loadGateState(): ForgeGateState {
        val isEnabled = prefs.getBoolean(KEY_FORGE_ENABLED, false)
        val acceptedVersion = prefs.getInt(KEY_DISCLAIMER_ACCEPTED_VERSION, 0)
        val providerName = prefs.getString(KEY_ACTIVE_PROVIDER, null)
        val provider = ForgeProvider.entries.firstOrNull { it.name == providerName }
            ?: ForgeProvider.LOCAL_ONLY
        return ForgeGateState(
            isEnabled = isEnabled,
            disclaimerAcceptedVersion = acceptedVersion,
            activeProvider = provider
        )
    }

    private fun keyForProvider(provider: ForgeProvider): String? = when (provider) {
        ForgeProvider.AI_STUDIO -> KEY_AI_STUDIO_KEY
        ForgeProvider.OPENROUTER -> KEY_OPENROUTER_KEY
        ForgeProvider.LOCAL_ONLY -> null
    }

    private companion object {
        const val KEY_FORGE_ENABLED = "forge_is_enabled"
        const val KEY_DISCLAIMER_ACCEPTED_VERSION = "forge_disclaimer_accepted_version"
        const val KEY_ACTIVE_PROVIDER = "forge_active_provider"
        const val KEY_AI_STUDIO_KEY = "ai_studio_key"
        const val KEY_OPENROUTER_KEY = "openrouter_key"
    }
}
