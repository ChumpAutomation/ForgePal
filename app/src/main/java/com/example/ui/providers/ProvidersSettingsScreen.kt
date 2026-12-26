package com.example.ui.providers

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.github.GitHubPushConfig
import com.example.core.github.GitHubPushResult
import com.example.core.github.GitHubPushSource
import com.example.core.inference.ConnectivityTestResult
import com.example.core.inference.ModelProviderRouter
import com.example.core.security.ApiProfile
import com.example.core.security.ProviderPreset
import com.example.ui.theme.ForgePalTheme
import com.example.ui.theme.MonoMetricLarge
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProvidersSettingsScreen(
    profiles: List<ApiProfile>,
    activeProfileId: String?,
    spendCapUsd: Double,
    totalSessionSpendUsd: Double,
    testResults: Map<String, ConnectivityTestResult>,
    testingProfileId: String?,
    onSelectPreset: (ProviderPreset) -> Unit,
    onAddBlankProfile: () -> Unit,
    onEditProfile: (ApiProfile) -> Unit,
    onSetActiveProfile: (String) -> Unit,
    onDeleteProfile: (ApiProfile) -> Unit,
    onTestProfile: (ApiProfile) -> Unit,
    onUpdateSpendCap: (Double) -> Unit,
    onResetSpend: () -> Unit,
    modifier: Modifier = Modifier,
    gitHubConfig: GitHubPushConfig = GitHubPushConfig(),
    workspaceFileCount: Int = 0,
    pushSources: List<GitHubPushSource> = emptyList(),
    gitHubLastResult: GitHubPushResult? = null,
    isGitHubBusy: Boolean = false,
    onSaveGitHubConfig: (ownerRepo: String, branch: String, subdir: String, token: String) -> Unit = { _, _, _, _ -> },
    onTestGitHubAccess: (ownerRepo: String, branch: String, subdir: String, token: String) -> Unit = { _, _, _, _ -> },
    onPushWorkspaceToGitHub: (
        ownerRepo: String,
        branch: String,
        subdir: String,
        token: String,
        commitMessage: String,
        includePersonaBundle: Boolean,
        sourceId: String?,
    ) -> Unit = { _, _, _, _, _, _, _ -> },
    onClearGitHubToken: () -> Unit = {},
    onRefreshGitHubSources: () -> Unit = {},
) {
    LaunchedEffect(Unit) {
        onRefreshGitHubSources()
    }

    val semantic = ForgePalTheme.semanticColors
    var customCapText by remember(spendCapUsd) {
        mutableStateOf(String.format(Locale.US, "%.2f", spendCapUsd))
    }

    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .testTag("providers_list"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "spend_guard_card") {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("spend_guard_card"),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Shield,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(22.dp),
                                )
                                Column {
                                    Text(
                                        text = "Cloud Egress & Spend Guard",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = "Keys encrypted via Android Keystore (AES-256-GCM)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            Column {
                                Text(
                                    text = "SESSION SPEND CAP",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = "$${String.format(Locale.US, "%.2f", spendCapUsd)}",
                                    style = MonoMetricLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    text = "TRACKED SPEND",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = "$${ModelProviderRouter.formatUsd(totalSessionSpendUsd)}",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = if (totalSessionSpendUsd >= spendCapUsd) semantic.incompatible else semantic.optimal,
                                )
                            }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf(0.10, 0.50, 1.00, 5.00).forEach { cap ->
                                FilterChip(
                                    selected = kotlin.math.abs(spendCapUsd - cap) < 0.001,
                                    onClick = { onUpdateSpendCap(cap) },
                                    label = { Text("$${String.format(Locale.US, "%.2f", cap)}") },
                                    modifier = Modifier.testTag("spend_cap_chip_${(cap * 100).toInt()}"),
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = customCapText,
                                onValueChange = { customCapText = it },
                                label = { Text("Custom Cap (USD)") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(
                                onClick = {
                                    customCapText.trim().toDoubleOrNull()?.let { onUpdateSpendCap(it) }
                                },
                            ) {
                                Text("Apply")
                            }
                            if (totalSessionSpendUsd > 0.0) {
                                TextButton(onClick = onResetSpend) {
                                    Text("Reset")
                                }
                            }
                        }
                    }
                }
            }

            item(key = "presets") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "One-Tap Endpoint Presets",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ProviderPreset.entries.forEach { preset ->
                            OutlinedButton(
                                onClick = { onSelectPreset(preset) },
                                modifier = Modifier.testTag("preset_btn_${preset.name.lowercase()}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Cloud,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(preset.providerName)
                            }
                        }
                        TextButton(onClick = onAddBlankProfile) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Custom")
                        }
                    }
                }
            }

            item(key = "profiles_header") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Saved BYOK Profiles",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "${profiles.size} stored",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (profiles.isEmpty()) {
                item(key = "empty_profiles") {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Key,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(32.dp),
                            )
                            Text(
                                text = "Offline-only mode active",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Tap a preset above (OpenRouter, OpenAI, Anthropic-Compatible, or Groq) to add an encrypted Bring-Your-Own-Key profile for optional cloud escalation.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            } else {
                items(profiles, key = { it.id }) { profile ->
                    val isActive = profile.id == activeProfileId || (activeProfileId == null && profiles.firstOrNull()?.id == profile.id)
                    val isTesting = testingProfileId == profile.id
                    val testResult = testResults[profile.id]

                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(
                            1.dp,
                            if (isActive) semantic.optimal.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outlineVariant,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("api_profile_card_${profile.id}"),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.Top,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = profile.providerName,
                                        style = MaterialTheme.typography.titleLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = profile.baseUrl,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (isActive) {
                                    Surface(
                                        shape = RoundedCornerShape(7.dp),
                                        color = semantic.optimalContainer,
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.CheckCircle,
                                                contentDescription = null,
                                                tint = semantic.optimal,
                                                modifier = Modifier.size(12.dp),
                                            )
                                            Text(
                                                text = "ACTIVE",
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                                color = semantic.optimal,
                                            )
                                        }
                                    }
                                }
                            }

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(7.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                ) {
                                    Text(
                                        text = profile.defaultModelId,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(7.dp),
                                    color = MaterialTheme.colorScheme.tertiaryContainer,
                                ) {
                                    Text(
                                        text = "Key: ${profile.maskedApiKey}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }

                            if (testResult != null) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (testResult.success) semantic.optimalContainer else semantic.incompatibleContainer,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        text = testResult.message,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (testResult.success) semantic.optimal else semantic.incompatible,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    OutlinedButton(
                                        onClick = { onTestProfile(profile) },
                                        enabled = !isTesting,
                                        modifier = Modifier.testTag("test_profile_${profile.id}"),
                                    ) {
                                        if (isTesting) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(15.dp),
                                                strokeWidth = 2.dp,
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Filled.NetworkCheck,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                        Spacer(Modifier.width(6.dp))
                                        Text("Test")
                                    }
                                    if (!isActive) {
                                        TextButton(onClick = { onSetActiveProfile(profile.id) }) {
                                            Text("Use Active")
                                        }
                                    }
                                }
                                Row {
                                    IconButton(onClick = { onEditProfile(profile) }) {
                                        Icon(
                                            imageVector = Icons.Outlined.Edit,
                                            contentDescription = "Edit API profile",
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                    IconButton(onClick = { onDeleteProfile(profile) }) {
                                        Icon(
                                            imageVector = Icons.Outlined.DeleteOutline,
                                            contentDescription = "Delete API profile",
                                            tint = semantic.incompatible,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "github_push_card") {
                GitHubPushCard(
                    config = gitHubConfig,
                    workspaceFileCount = workspaceFileCount,
                    pushSources = pushSources,
                    lastResult = gitHubLastResult,
                    isBusy = isGitHubBusy,
                    onSaveConfig = onSaveGitHubConfig,
                    onTestAccess = onTestGitHubAccess,
                    onPushWorkspace = onPushWorkspaceToGitHub,
                    onClearToken = onClearGitHubToken,
                )
            }
        }
    }
}

@Composable
fun ApiProfileEditorDialog(
    initialProfile: ApiProfile?,
    preset: ProviderPreset?,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onSave: (
        existingId: String?,
        providerName: String,
        baseUrl: String,
        apiKey: String,
        defaultModelId: String,
        inputPrice: Double,
        outputPrice: Double,
    ) -> Unit,
) {
    var providerName by remember {
        mutableStateOf(initialProfile?.providerName ?: preset?.providerName ?: "")
    }
    var baseUrl by remember {
        mutableStateOf(initialProfile?.baseUrl ?: preset?.baseUrl ?: "https://openrouter.ai/api/v1")
    }
    var apiKey by remember { mutableStateOf("") }
    var defaultModelId by remember {
        mutableStateOf(initialProfile?.defaultModelId ?: preset?.defaultModelId ?: "")
    }
    var inputPrice by remember {
        mutableStateOf(
            String.format(
                Locale.US,
                "%.2f",
                initialProfile?.inputPricePer1MUsd ?: preset?.inputPricePer1MUsd ?: 0.50,
            ),
        )
    }
    var outputPrice by remember {
        mutableStateOf(
            String.format(
                Locale.US,
                "%.2f",
                initialProfile?.outputPricePer1MUsd ?: preset?.outputPricePer1MUsd ?: 1.50,
            ),
        )
    }
    var showKey by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(if (initialProfile != null) "Edit API Profile" else "Add API Profile")
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "Close dialog")
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = providerName,
                    onValueChange = { providerName = it },
                    label = { Text("Provider Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("profile_name_input"),
                )
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Base URL (HTTPS or local/LAN HTTP)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("profile_url_input"),
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = {
                        Text(
                            if (initialProfile != null) {
                                "API Key (leave blank to keep existing)"
                            } else {
                                "API Key"
                            },
                        )
                    },
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(
                                imageVector = if (showKey) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = if (showKey) "Hide API key" else "Show API key",
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("profile_key_input"),
                )
                OutlinedTextField(
                    value = defaultModelId,
                    onValueChange = { defaultModelId = it },
                    label = { Text("Default Model ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("profile_model_input"),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = inputPrice,
                        onValueChange = { inputPrice = it },
                        label = { Text("$/1M Input") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = outputPrice,
                        onValueChange = { outputPrice = it },
                        label = { Text("$/1M Output") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f),
                    )
                }
                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        initialProfile?.id,
                        providerName,
                        baseUrl,
                        apiKey,
                        defaultModelId,
                        inputPrice.trim().toDoubleOrNull() ?: 0.50,
                        outputPrice.trim().toDoubleOrNull() ?: 1.50,
                    )
                },
                modifier = Modifier.testTag("save_api_profile_button"),
            ) {
                Text("Save Encrypted")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
