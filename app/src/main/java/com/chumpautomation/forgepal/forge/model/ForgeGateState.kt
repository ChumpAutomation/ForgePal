package com.chumpautomation.forgepal.forge.model

import kotlinx.serialization.Serializable

@Serializable
enum class ForgeProvider {
    LOCAL_ONLY,
    AI_STUDIO,
    OPENROUTER
}

@Serializable
data class ForgeGateState(
    val isEnabled: Boolean = false,
    val disclaimerAcceptedVersion: Int = 0,
    val activeProvider: ForgeProvider = ForgeProvider.LOCAL_ONLY
)

@Serializable
data class ForgeFileTask(
    val path: String,
    val purpose: String,
    val status: String
)
