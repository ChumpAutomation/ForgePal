package com.chumpautomation.forgepal.theforge.sandbox

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private val PairingJson = Json { ignoreUnknownKeys = true }

@Composable
fun ByoSandboxSetupDialog(
    initialConfig: ByoSandboxConfig,
    onDismiss: () -> Unit,
    onSave: (ByoSandboxConfig) -> Result<ByoSandboxConfig>,
    onClear: () -> Unit,
    onTestConnection: suspend (serverUrl: String, apiToken: String, allowHttpOnLan: Boolean) -> Result<SandboxHealthInfo>,
    onOpenHostGuideFaq: () -> Unit,
    onBootstrapToolchain: (
        suspend (
            serverUrl: String,
            apiToken: String,
            allowHttpOnLan: Boolean,
            onState: (SandboxBootstrapState) -> Unit,
        ) -> Result<SandboxBootstrapState.Synced>
    )? = null,
) {
    var serverUrl by rememberSaveable { mutableStateOf(initialConfig.serverUrl) }
    var apiToken by rememberSaveable { mutableStateOf(initialConfig.apiToken) }
    var displayName by rememberSaveable { mutableStateOf(initialConfig.displayName) }
    var allowHttpOnLan by rememberSaveable { mutableStateOf(initialConfig.allowHttpOnLan) }
    var autoSyncOnSave by rememberSaveable { mutableStateOf(onBootstrapToolchain != null) }
    var showToken by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    var isTesting by remember { mutableStateOf(false) }
    var isSyncing by remember { mutableStateOf(false) }
    var syncState by remember { mutableStateOf<SandboxBootstrapState>(SandboxBootstrapState.Idle) }
    var didCompleteSaveAndSync by remember { mutableStateOf(false) }
    var activeSyncJob by remember { mutableStateOf<Job?>(null) }

    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    fun launchSync() {
        val bootstrapper = onBootstrapToolchain ?: return
        if (isSyncing) return
        isSyncing = true
        isError = false
        syncState = SandboxBootstrapState.Packaging
        statusText = "Preparing compiler & signer bundle..."
        val job = scope.launch {
            val res = bootstrapper(serverUrl, apiToken, allowHttpOnLan) { next ->
                syncState = next
            }
            isSyncing = false
            activeSyncJob = null
            res.fold(
                onSuccess = { synced ->
                    isError = false
                    syncState = synced
                    didCompleteSaveAndSync = true
                    val modeLabel = if (synced.skippedUpload) "Up to date (upload skipped)" else "Uploaded & SHA-256 verified"
                    statusText = "$modeLabel · Compiler ${synced.compilerVersion} · Signer ${synced.signerVersion} · SHA-256 ${synced.bundleSha256.take(12)}"
                },
                onFailure = { err ->
                    isError = true
                    syncState = SandboxBootstrapState.Failed(
                        message = err.message ?: "Toolchain sync failed",
                        rolledBack = true,
                        localFallbackIntact = true,
                    )
                    statusText = "${err.message ?: "Toolchain sync failed"} (rolled back; local compiler intact)"
                },
            )
        }
        activeSyncJob = job
    }

    AlertDialog(
        onDismissRequest = { if (!isSyncing) onDismiss() },
        title = { Text("BYO Remote Cloud Sandbox") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Optional: connect your own self-hosted build server for remote compilation. Leave blank to stay 100% on-device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text("Display Name (optional)") },
                    placeholder = { Text("My Build Server") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = {
                        serverUrl = it
                        didCompleteSaveAndSync = false
                    },
                    label = { Text("Server URL") },
                    placeholder = { Text("https://your-sandbox.example.com") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("byo_sandbox_url_input"),
                )

                OutlinedTextField(
                    value = apiToken,
                    onValueChange = {
                        apiToken = it
                        didCompleteSaveAndSync = false
                    },
                    label = { Text("API Token") },
                    singleLine = true,
                    visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showToken = !showToken }) {
                            Icon(
                                imageVector = if (showToken) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = if (showToken) "Hide token" else "Show token",
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("byo_sandbox_token_input"),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Allow HTTP on LAN / localhost",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Switch(
                        checked = allowHttpOnLan,
                        onCheckedChange = {
                            allowHttpOnLan = it
                            didCompleteSaveAndSync = false
                        },
                        modifier = Modifier.testTag("byo_sandbox_lan_http_toggle"),
                    )
                }

                // Ephemeral signing policy & toolchain bootstrap status card
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Signing policy: EPHEMERAL_DEBUG_ONLY",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = "Release signing keys (.jks/.keystore/.p12) stay strictly on-device and are never uploaded.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        // Active/latest sync state ALWAYS takes precedence over previously persisted metadata
                        val persistedMeta = initialConfig.syncMetadata
                        when (val current = syncState) {
                            is SandboxBootstrapState.Synced -> {
                                Text(
                                    text = "Synced compiler: ${current.compilerVersion}\nSigner: ${current.signerVersion}\nSHA-256: ${current.bundleSha256}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.testTag("byo_sandbox_sync_status"),
                                )
                            }
                            is SandboxBootstrapState.Uploading -> {
                                LinearProgressIndicator(
                                    progress = { current.fraction },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Text(
                                    text = current.message,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.testTag("byo_sandbox_sync_status"),
                                )
                            }
                            is SandboxBootstrapState.Packaging,
                            is SandboxBootstrapState.CheckingVersion,
                            is SandboxBootstrapState.Verifying,
                            -> {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                val phaseLabel = when (current) {
                                    is SandboxBootstrapState.Packaging -> "Packaging compiler & signer bundle..."
                                    is SandboxBootstrapState.CheckingVersion -> "Checking remote version (idempotent)..."
                                    else -> "Verifying server SHA-256 receipt..."
                                }
                                Text(
                                    text = phaseLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.testTag("byo_sandbox_sync_status"),
                                )
                            }
                            is SandboxBootstrapState.Failed -> {
                                Text(
                                    text = current.message,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.testTag("byo_sandbox_sync_status"),
                                )
                            }
                            SandboxBootstrapState.Idle -> {
                                if (persistedMeta.matchesServer(serverUrl)) {
                                    Text(
                                        text = "Last synced compiler: ${persistedMeta.compilerVersion}\nSigner: ${persistedMeta.signerVersion}\nSHA-256: ${persistedMeta.bundleSha256}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.testTag("byo_sandbox_sync_status"),
                                    )
                                }
                            }
                        }

                        if (onBootstrapToolchain != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "Sync compiler/signer on Save",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Switch(
                                    checked = autoSyncOnSave,
                                    onCheckedChange = { autoSyncOnSave = it },
                                    modifier = Modifier.testTag("byo_sandbox_auto_sync_toggle"),
                                )
                            }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        enabled = !isSyncing,
                        onClick = {
                            val pasted = clipboard.getText()?.text.orEmpty()
                            runCatching {
                                val obj = PairingJson.parseToJsonElement(pasted.trim()).jsonObject
                                val u = obj["serverUrl"]?.jsonPrimitive?.content.orEmpty()
                                val t = obj["apiToken"]?.jsonPrimitive?.content.orEmpty()
                                require(u.isNotBlank() && t.isNotBlank())
                                serverUrl = u
                                apiToken = t
                                didCompleteSaveAndSync = false
                            }.onSuccess {
                                isError = false
                                statusText = "Loaded Pairing JSON from clipboard."
                            }.onFailure {
                                isError = true
                                statusText = "Clipboard does not contain valid Pairing JSON."
                            }
                        },
                    ) {
                        Text("Paste Pairing JSON")
                    }

                    OutlinedButton(
                        enabled = !isTesting && !isSyncing && serverUrl.isNotBlank() && apiToken.isNotBlank(),
                        onClick = {
                            isTesting = true
                            statusText = "Testing /health..."
                            scope.launch {
                                val res = onTestConnection(serverUrl, apiToken, allowHttpOnLan)
                                isTesting = false
                                res.fold(
                                    onSuccess = { info ->
                                        isError = false
                                        val sdkLabel = info.androidSdkVersion?.let { " · SDK $it" }.orEmpty()
                                        statusText = "Connected (${info.status}$sdkLabel)"
                                    },
                                    onFailure = { err ->
                                        isError = true
                                        statusText = err.message ?: "Connection failed"
                                    },
                                )
                            }
                        },
                        modifier = Modifier.testTag("byo_sandbox_test_button"),
                    ) {
                        Text(if (isTesting) "Testing..." else "Test")
                    }
                }

                if (onBootstrapToolchain != null) {
                    OutlinedButton(
                        enabled = !isSyncing && !isTesting && serverUrl.isNotBlank() && apiToken.isNotBlank(),
                        onClick = { launchSync() },
                        modifier = Modifier.testTag("byo_sandbox_sync_button"),
                    ) {
                        Text(
                            when {
                                isSyncing -> "Syncing..."
                                syncState is SandboxBootstrapState.Failed -> "Retry Sync"
                                else -> "Sync Toolchain"
                            },
                        )
                    }
                }

                TextButton(
                    onClick = onOpenHostGuideFaq,
                    modifier = Modifier.testTag("byo_sandbox_host_guide_button"),
                ) {
                    Text("How to host your own sandbox")
                }

                if (!statusText.isNullOrBlank()) {
                    Text(
                        text = statusText.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (isSyncing) {
                    TextButton(
                        onClick = {
                            activeSyncJob?.cancel()
                        },
                        modifier = Modifier.testTag("byo_sandbox_cancel_sync_button"),
                    ) {
                        Text("Cancel Sync", color = MaterialTheme.colorScheme.error)
                    }
                } else {
                    if (initialConfig.isConfigured) {
                        TextButton(
                            onClick = {
                                onClear()
                                serverUrl = ""
                                apiToken = ""
                                displayName = ""
                                syncState = SandboxBootstrapState.Idle
                                didCompleteSaveAndSync = false
                                isError = false
                                statusText = "Disconnected and cleared credentials."
                            },
                        ) {
                            Text("Disconnect", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    TextButton(onClick = onDismiss) {
                        Text(if (syncState is SandboxBootstrapState.Failed) "Keep Local Fallback" else "Cancel")
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isSyncing,
                onClick = {
                    if (didCompleteSaveAndSync) {
                        onDismiss()
                        return@Button
                    }
                    val res = onSave(
                        ByoSandboxConfig(
                            serverUrl = serverUrl,
                            apiToken = apiToken,
                            displayName = displayName,
                            allowHttpOnLan = allowHttpOnLan,
                        ),
                    )
                    res.fold(
                        onSuccess = { saved ->
                            serverUrl = saved.serverUrl
                            if (autoSyncOnSave && onBootstrapToolchain != null) {
                                launchSync()
                            } else {
                                onDismiss()
                            }
                        },
                        onFailure = { err ->
                            isError = true
                            statusText = err.message ?: "Invalid configuration"
                        },
                    )
                },
                modifier = Modifier.testTag("byo_sandbox_save_button"),
            ) {
                Text(
                    when {
                        isSyncing -> "Syncing..."
                        didCompleteSaveAndSync -> "Done"
                        autoSyncOnSave && onBootstrapToolchain != null -> "Save & Sync"
                        else -> "Save"
                    },
                )
            }
        },
    )
}
