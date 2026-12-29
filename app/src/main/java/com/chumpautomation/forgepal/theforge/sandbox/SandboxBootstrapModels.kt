package com.chumpautomation.forgepal.theforge.sandbox

import java.io.File

/**
 * Remote worker signing policy enforced on BYO sandbox bootstrap and builds.
 * Long-lived release signing keys (.jks/.keystore/.p12) must remain strictly on-device.
 */
enum class RemoteSigningPolicy(val wireValue: String) {
    EPHEMERAL_DEBUG_ONLY("EPHEMERAL_DEBUG_ONLY"),
}

data class SandboxSyncMetadata(
    val syncedServerUrl: String = "",
    val compilerVersion: String = "",
    val signerVersion: String = "",
    val bundleVersion: String = "",
    val bundleSha256: String = "",
    val signingPolicy: String = RemoteSigningPolicy.EPHEMERAL_DEBUG_ONLY.wireValue,
    val syncedAtEpochMs: Long = 0L,
) {
    val isSynced: Boolean
        get() = syncedServerUrl.isNotBlank() &&
            compilerVersion.isNotBlank() &&
            signerVersion.isNotBlank() &&
            bundleSha256.length == 64 &&
            signingPolicy == RemoteSigningPolicy.EPHEMERAL_DEBUG_ONLY.wireValue

    fun matchesServer(serverUrl: String): Boolean {
        val norm = serverUrl.trim().trimEnd('/')
        return isSynced && syncedServerUrl.trim().trimEnd('/').equals(norm, ignoreCase = true)
    }

    val shortSha256: String
        get() = if (bundleSha256.length >= 12) bundleSha256.take(12) else bundleSha256
}

sealed interface SandboxBootstrapState {
    data object Idle : SandboxBootstrapState
    data object Packaging : SandboxBootstrapState
    data object CheckingVersion : SandboxBootstrapState
    data class Uploading(
        val bytesSent: Long,
        val totalBytes: Long,
        val attempt: Int,
        val maxAttempts: Int,
        val message: String,
    ) : SandboxBootstrapState {
        val fraction: Float
            get() = if (totalBytes > 0L) (bytesSent.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
    }

    data object Verifying : SandboxBootstrapState
    data class Synced(
        val compilerVersion: String,
        val signerVersion: String,
        val bundleVersion: String,
        val bundleSha256: String,
        val signingPolicy: String,
        val skippedUpload: Boolean,
        val serverMessage: String = "",
    ) : SandboxBootstrapState

    data class Failed(
        val message: String,
        val rolledBack: Boolean,
        val localFallbackIntact: Boolean = true,
    ) : SandboxBootstrapState
}

data class StagedBootstrapBundle(
    val bundleFile: File,
    val compilerVersion: String,
    val signerVersion: String,
    val bundleVersion: String,
    val bundleSha256: String,
    val sizeBytes: Long,
    val signingPolicy: RemoteSigningPolicy = RemoteSigningPolicy.EPHEMERAL_DEBUG_ONLY,
    val includedArtifactCount: Int,
)
