package com.chumpautomation.forgepal.theforge.sandbox

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@Composable
fun ByoSandboxSetupDialog(
    initialConfig: ByoSandboxConfig,
    onDismiss: () -> Unit,
    onSave: (ByoSandboxConfig) -> Result<ByoSandboxConfig>,
    onClear: () -> Unit,
    onTestConnection: suspend (serverUrl: String, apiToken: String, allowHttpOnLan: Boolean) -> Result<SandboxHealthInfo>,
    onOpenHostGuideFaq: () -> Unit,
) {
    var serverUrl by remember { mutableStateOf(initialConfig.serverUrl) }
    var apiToken by remember { mutableStateOf(initialConfig.apiToken) }
    var displayName by remember { mutableStateOf(initialConfig.displayName) }
    var allowHttpOnLan by remember { mutableStateOf(initialConfig.allowHttpOnLan) }
    var showToken by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    var isTesting by remember { mutableStateOf(false) }

    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("BYO Remote Cloud Sandbox") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Optional: connect your own self-hosted Gradle build server for KSP, Room, Hilt, NDK, or Play Store .aab builds. Leave blank to stay 100% on-device.",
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
                    onValueChange = { serverUrl = it },
                    label = { Text("Server URL") },
                    placeholder = { Text("https://your-sandbox.example.com") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("byo_sandbox_url_input"),
                )

                OutlinedTextField(
                    value = apiToken,
                    onValueChange = { apiToken = it },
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
                        onCheckedChange = { allowHttpOnLan = it },
                        modifier = Modifier.testTag("byo_sandbox_lan_http_toggle"),
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val pasted = clipboard.getText()?.text.orEmpty()
                            runCatching {
                                val obj = Json { ignoreUnknownKeys = true }
                                    .parseToJsonElement(pasted.trim()).jsonObject
                                val u = obj["serverUrl"]?.jsonPrimitive?.content.orEmpty()
                                val t = obj["apiToken"]?.jsonPrimitive?.content.orEmpty()
                                require(u.isNotBlank() && t.isNotBlank())
                                serverUrl = u
                                apiToken = t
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
                        enabled = !isTesting && serverUrl.isNotBlank() && apiToken.isNotBlank(),
                        onClick = {
                            isTesting = true
                            statusText = "Testing /health..."
                            scope.launch {
                                val res = onTestConnection(serverUrl, apiToken, allowHttpOnLan)
                                isTesting = false
                                res.fold(
                                    onSuccess = { info ->
                                        isError = false
                                        statusText = "Connected (${info.status}${info.androidSdkVersion?.let { " · SDK $it" }.orEmpty()})"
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
                if (initialConfig.isConfigured) {
                    TextButton(
                        onClick = {
                            onClear()
                            serverUrl = ""
                            apiToken = ""
                            displayName = ""
                            isError = false
                            statusText = "Disconnected and cleared credentials."
                        },
                    ) {
                        Text("Disconnect", color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("Cancel")
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val res = onSave(
                        ByoSandboxConfig(
                            serverUrl = serverUrl,
                            apiToken = apiToken,
                            displayName = displayName,
                            allowHttpOnLan = allowHttpOnLan,
                        ),
                    )
                    res.fold(
                        onSuccess = { onDismiss() },
                        onFailure = { err ->
                            isError = true
                            statusText = err.message ?: "Invalid configuration"
                        },
                    )
                },
                modifier = Modifier.testTag("byo_sandbox_save_button"),
            ) {
                Text("Save")
            }
        },
    )
}
