package com.example.ui.modelmanager

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FilterListOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.hardware.ModelCompatibility
import com.example.core.voice.VoicePackItem
import com.example.core.voice.VoicePackSpec
import com.example.core.voice.VoicePackDownloadStatus
import com.example.data.local.entity.ModelEntity
import com.example.data.local.entity.ModelStatus
import com.example.data.worker.ModelDownloadWorker
import com.example.ui.theme.ForgePalTheme
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelManagerScreen(
    uiState: ModelManagerUiState,
    onRefreshTelemetry: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSelectFilter: (ModelFilter) -> Unit,
    onStartDownload: (ModelEntity) -> Unit,
    onPauseDownload: (ModelEntity) -> Unit,
    onCancelDownload: (String) -> Unit,
    onVerifyModel: (ModelEntity) -> Unit,
    onDeleteModelFile: (ModelEntity) -> Unit,
    onRemoveCustomModel: (ModelEntity) -> Unit,
    onClearAllStorage: () -> Unit,
    modifier: Modifier = Modifier,
    onRefreshAllUrls: () -> Unit = {},
    onRefreshModelUrl: (ModelEntity) -> Unit = {},
    onStartVoicePackDownload: (VoicePackSpec) -> Unit = {},
    onPauseVoicePackDownload: (VoicePackSpec) -> Unit = {},
    onCancelVoicePackDownload: (String) -> Unit = {},
    onVerifyVoicePack: (VoicePackSpec) -> Unit = {},
    onDeleteVoicePack: (VoicePackSpec) -> Unit = {},
    onSelectActiveVoicePack: (VoicePackSpec) -> Unit = {},
    onRefreshVoicePackUrl: (VoicePackSpec) -> Unit = {},
    onNotify: (String) -> Unit = {},
) {
    val context = LocalContext.current
    var pendingDeleteModel by remember { mutableStateOf<ModelEntity?>(null) }
    var pendingDeleteVoicePack by remember { mutableStateOf<VoicePackSpec?>(null) }
    var pendingDownloadPromptId by remember { mutableStateOf<String?>(null) }
    var pendingVoicePackPromptId by remember { mutableStateOf<String?>(null) }
    var showClearAllConfirm by remember { mutableStateOf(false) }

    val trimmedQuery = uiState.searchQuery.trim().lowercase()
    val filteredVoicePacks = remember(uiState.voicePacks, trimmedQuery, uiState.selectedFilter) {
        uiState.voicePacks.filter { item ->
            val matchesFilter = when (uiState.selectedFilter) {
                ModelFilter.ALL, ModelFilter.VOICE_PACKS -> true
                ModelFilter.READY -> item.status == VoicePackDownloadStatus.READY
                ModelFilter.OPTIMAL, ModelFilter.TIGHT_FIT -> false
            }
            val matchesQuery = trimmedQuery.isEmpty() ||
                item.spec.name.lowercase().contains(trimmedQuery) ||
                item.spec.fileName.lowercase().contains(trimmedQuery) ||
                item.spec.language.lowercase().contains(trimmedQuery) ||
                item.spec.bestUseTag.lowercase().contains(trimmedQuery) ||
                item.spec.description.lowercase().contains(trimmedQuery) ||
                "voice".contains(trimmedQuery) ||
                "whisper".contains(trimmedQuery)
            matchesFilter && matchesQuery
        }
    }
    val showLlmCatalog = uiState.selectedFilter != ModelFilter.VOICE_PACKS

    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .testTag("model_catalog_list"),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 8.dp,
                bottom = 96.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "telemetry") {
                DeviceTelemetryCard(
                    profile = uiState.hardwareProfile,
                    optimalCount = uiState.optimalCount,
                    onRefresh = onRefreshTelemetry,
                )
            }

            item(key = "storage") {
                StorageManagementBar(
                    profile = uiState.hardwareProfile,
                    readyCount = uiState.readyCount,
                    downloadingCount = uiState.downloadingCount,
                    onClearAll = { showClearAllConfirm = true },
                )
            }

            item(key = "search_and_filters") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = uiState.searchQuery,
                        onValueChange = onSearchQueryChange,
                        placeholder = {
                            Text(
                                text = stringResource(R.string.hint_search_models),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.Search,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        trailingIcon = {
                            if (uiState.searchQuery.isNotEmpty()) {
                                IconButton(
                                    onClick = { onSearchQueryChange("") },
                                    modifier = Modifier.testTag("clear_search_button"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = stringResource(R.string.cd_clear_search),
                                    )
                                }
                            }
                        },
                        singleLine = true,
                        shape = MaterialTheme.shapes.medium,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("model_search_input"),
                    )

                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(ModelFilter.entries, key = { it.name }) { filter ->
                            val selected = uiState.selectedFilter == filter
                            FilterChip(
                                selected = selected,
                                onClick = { onSelectFilter(filter) },
                                label = {
                                    val count = when (filter) {
                                        ModelFilter.ALL -> uiState.allModels.size + uiState.voicePacks.size
                                        ModelFilter.OPTIMAL -> uiState.optimalCount
                                        ModelFilter.TIGHT_FIT -> uiState.allModels.count { model ->
                                            uiState.hardwareProfile?.evaluateModelCompatibility(model.fileSizeGb) ==
                                                ModelCompatibility.TIGHT_FIT
                                        }
                                        ModelFilter.READY -> uiState.readyCount + uiState.voicePacks.count { it.status == VoicePackDownloadStatus.READY }
                                        ModelFilter.VOICE_PACKS -> uiState.voicePacks.size
                                    }
                                    Text(
                                        text = "${filter.label} ($count)",
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                ),
                                modifier = Modifier.testTag("filter_chip_${filter.name.lowercase()}"),
                            )
                        }
                    }
                }
            }

            if (showLlmCatalog) {
                item(key = "catalog_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text(
                                text = stringResource(R.string.section_model_catalog),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "${uiState.items.size} shown" +
                                    if (uiState.customCount > 0) " · ${uiState.customCount} custom" else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(
                            onClick = onRefreshAllUrls,
                            enabled = !uiState.isRefreshingUrls && uiState.refreshingUrlModelId == null && uiState.refreshingVoicePackId == null,
                            modifier = Modifier.testTag("refresh_all_urls_button"),
                        ) {
                            if (uiState.isRefreshingUrls) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("Refreshing…")
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.Refresh,
                                    contentDescription = "Refresh model download URLs from Hugging Face",
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("Refresh URLs")
                            }
                        }
                    }
                }

                if (uiState.items.isEmpty() && filteredVoicePacks.isEmpty()) {
                    item(key = "empty") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 36.dp, horizontal = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.FilterListOff,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(36.dp),
                            )
                            Text(
                                text = stringResource(R.string.empty_models_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = stringResource(R.string.empty_models_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                } else {
                    items(
                        items = uiState.items,
                        key = { it.entity.id },
                    ) { item ->
                        ModelCatalogCard(
                            item = item,
                            isVerifying = uiState.isVerifyingModelId == item.entity.id,
                            onDownloadClick = { model, _ ->
                                if (!ModelDownloadWorker.isValidHttpsUrl(model.repoUrl)) {
                                    onNotify("Invalid model download URL for ${model.name}.")
                                } else if (model.status == ModelStatus.PAUSED || model.status == ModelStatus.CORRUPT) {
                                    onStartDownload(model)
                                } else {
                                    pendingDownloadPromptId = model.id
                                }
                            },
                            onPauseClick = onPauseDownload,
                            onCancelClick = { model -> onCancelDownload(model.id) },
                            onVerifyClick = onVerifyModel,
                            onDeleteFileClick = { model -> pendingDeleteModel = model },
                            onRemoveCustomClick = onRemoveCustomModel,
                            onOpenLinkClick = { url ->
                                if (!ModelDownloadWorker.isValidHttpsUrl(url)) {
                                    onNotify("Invalid or unsupported URL.")
                                } else {
                                    pendingDownloadPromptId = item.entity.id
                                }
                            },
                        )
                    }
                }
            }

            if (filteredVoicePacks.isNotEmpty() || uiState.selectedFilter == ModelFilter.VOICE_PACKS) {
                item(key = "voice_packs_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = if (showLlmCatalog) 12.dp else 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Offline Voice Packs (whisper.cpp)",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = if (uiState.isWhisperNativeAvailable) {
                                    "${filteredVoicePacks.size} speech-to-text packs · saved in voice/"
                                } else {
                                    "Saved in voice/ · Native STT .so not bundled in this build"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (uiState.isWhisperNativeAvailable) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    ForgePalTheme.semanticColors.tightFit
                                },
                            )
                        }
                        if (!showLlmCatalog) {
                            TextButton(
                                onClick = onRefreshAllUrls,
                                enabled = !uiState.isRefreshingUrls && uiState.refreshingVoicePackId == null,
                                modifier = Modifier.testTag("refresh_voice_urls_button"),
                            ) {
                                if (uiState.isRefreshingUrls) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Checking…")
                                } else {
                                    Icon(Icons.Filled.Refresh, contentDescription = "Refresh voice pack URLs", modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Refresh")
                                }
                            }
                        }
                    }
                }

                if (filteredVoicePacks.isEmpty()) {
                    item(key = "empty_voice_packs") {
                        Text(
                            text = "No matching voice packs.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 24.dp),
                        )
                    }
                } else {
                    items(
                        items = filteredVoicePacks,
                        key = { it.spec.id },
                    ) { packItem ->
                        VoicePackCatalogCard(
                            item = packItem,
                            isVerifying = uiState.isVerifyingVoicePackId == packItem.spec.id,
                            onDownloadClick = { spec ->
                                if (!ModelDownloadWorker.isValidHttpsUrl(spec.repoUrl)) {
                                    onNotify("Invalid voice pack URL for ${spec.name}.")
                                } else if (packItem.status == VoicePackDownloadStatus.PAUSED || packItem.status == VoicePackDownloadStatus.CORRUPT) {
                                    onStartVoicePackDownload(spec)
                                } else {
                                    pendingVoicePackPromptId = spec.id
                                }
                            },
                            onPauseClick = onPauseVoicePackDownload,
                            onCancelClick = { spec -> onCancelVoicePackDownload(spec.id) },
                            onVerifyClick = onVerifyVoicePack,
                            onDeleteClick = { spec -> pendingDeleteVoicePack = spec },
                            onSelectActiveClick = onSelectActiveVoicePack,
                            onOpenLinkClick = { spec -> pendingVoicePackPromptId = spec.id },
                        )
                    }
                }
            }
        }
    }

    pendingDeleteModel?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteModel = null },
            title = { Text(stringResource(R.string.dialog_delete_title)) },
            text = {
                Text(
                    "Remove local GGUF file for ${target.name} (${formatGb(target.fileSizeGb)} GB)? The catalog entry remains available to re-download.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteModelFile(target)
                        pendingDeleteModel = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ForgePalTheme.semanticColors.incompatible,
                    ),
                    modifier = Modifier.testTag("confirm_delete_model_button"),
                ) {
                    Text(stringResource(R.string.action_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteModel = null }) {
                    Text(stringResource(R.string.action_keep))
                }
            },
        )
    }

    val activePromptItem = pendingDownloadPromptId?.let { id ->
        uiState.items.firstOrNull { it.entity.id == id }
    }
    activePromptItem?.let { promptItem ->
        val target = promptItem.entity
        val isIncompatible = promptItem.compatibility == ModelCompatibility.INCOMPATIBLE
        val freeDiskGb = uiState.hardwareProfile?.storage?.freeDiskGb
        val repoPageUrl = ModelDownloadWorker.resolveRepoPageUrl(target.repoUrl)
        val isRefreshingThis = uiState.refreshingUrlModelId == target.id

        AlertDialog(
            onDismissRequest = { pendingDownloadPromptId = null },
            icon = {
                Icon(
                    imageVector = if (isIncompatible) Icons.Filled.WarningAmber else Icons.Filled.Download,
                    contentDescription = null,
                    tint = if (isIncompatible) {
                        ForgePalTheme.semanticColors.incompatible
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                )
            },
            title = {
                Text(if (isIncompatible) "Memory Warning & Download" else "Download ${target.name}?")
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = buildString {
                            append("${target.fileName} (${formatGb(target.fileSizeGb)} GB, ${target.quant})\n")
                            append("Estimated RAM: ≈${formatGb(promptItem.estimatedRamGb)} GB")
                            if (freeDiskGb != null) {
                                append(" · Free storage: ${formatGb(freeDiskGb)} GB")
                            }
                            if (isIncompatible) {
                                append("\n\nWarning: This model exceeds your device's detected RAM and may fail to load.")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        text = target.repoUrl,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        TextButton(
                            onClick = { onRefreshModelUrl(target) },
                            enabled = !isRefreshingThis && !uiState.isRefreshingUrls,
                            modifier = Modifier.testTag("prompt_refresh_url_button"),
                        ) {
                            if (isRefreshingThis) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("Checking…")
                            } else {
                                Text("Refresh URL")
                            }
                        }
                        TextButton(
                            onClick = {
                                val opened = openExternalHttpsUrl(context, repoPageUrl)
                                if (!opened) {
                                    onNotify("No browser app available to open link. URL copied instead.")
                                    copyUrlToClipboard(context, target.repoUrl)
                                }
                                pendingDownloadPromptId = null
                            },
                            modifier = Modifier.testTag("prompt_open_browser_button"),
                        ) {
                            Text("Open Repo")
                        }
                        TextButton(
                            onClick = {
                                copyUrlToClipboard(context, target.repoUrl)
                                onNotify("Copied download URL to clipboard.")
                            },
                            modifier = Modifier.testTag("prompt_copy_url_button"),
                        ) {
                            Text("Copy")
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onStartDownload(target)
                        pendingDownloadPromptId = null
                    },
                    enabled = !isRefreshingThis,
                    colors = if (isIncompatible) {
                        ButtonDefaults.buttonColors(containerColor = ForgePalTheme.semanticColors.incompatible)
                    } else {
                        ButtonDefaults.buttonColors()
                    },
                    modifier = Modifier.testTag("confirm_download_model_button"),
                ) {
                    Text(if (isIncompatible) "Download Anyway" else "Start Download")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDownloadPromptId = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    pendingDeleteVoicePack?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteVoicePack = null },
            title = { Text("Delete Voice Pack?") },
            text = {
                Text("Remove local whisper.cpp file for ${target.name} (${target.fileSizeMb.roundToInt()} MB)? You can re-download it anytime.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteVoicePack(target)
                        pendingDeleteVoicePack = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ForgePalTheme.semanticColors.incompatible,
                    ),
                    modifier = Modifier.testTag("confirm_delete_voice_pack_button"),
                ) {
                    Text(stringResource(R.string.action_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteVoicePack = null }) {
                    Text(stringResource(R.string.action_keep))
                }
            },
        )
    }

    val activeVoicePrompt = pendingVoicePackPromptId?.let { id ->
        uiState.voicePacks.firstOrNull { it.spec.id == id }
    }
    activeVoicePrompt?.let { packItem ->
        val spec = packItem.spec
        val repoPageUrl = ModelDownloadWorker.resolveRepoPageUrl(spec.repoUrl)
        val isRefreshingThis = uiState.refreshingVoicePackId == spec.id
        AlertDialog(
            onDismissRequest = { pendingVoicePackPromptId = null },
            icon = {
                Icon(
                    imageVector = Icons.Filled.Download,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
            title = { Text("Download ${spec.name}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "${spec.fileName} (${spec.fileSizeMb.roundToInt()} MB · ${spec.language})\n" +
                            "Saved to app storage voice/ for whisper.cpp offline STT.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        text = spec.repoUrl,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        TextButton(
                            onClick = { onRefreshVoicePackUrl(spec) },
                            enabled = !isRefreshingThis && !uiState.isRefreshingUrls,
                            modifier = Modifier.testTag("prompt_refresh_voice_url_button"),
                        ) {
                            if (isRefreshingThis) {
                                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(4.dp))
                                Text("Checking…")
                            } else {
                                Text("Refresh URL")
                            }
                        }
                        TextButton(
                            onClick = {
                                val opened = openExternalHttpsUrl(context, repoPageUrl)
                                if (!opened) {
                                    onNotify("No browser app available. URL copied instead.")
                                    copyUrlToClipboard(context, spec.repoUrl)
                                }
                                pendingVoicePackPromptId = null
                            },
                            modifier = Modifier.testTag("prompt_open_voice_browser_button"),
                        ) {
                            Text("Open Repo")
                        }
                        TextButton(
                            onClick = {
                                copyUrlToClipboard(context, spec.repoUrl)
                                onNotify("Copied voice pack URL to clipboard.")
                            },
                            modifier = Modifier.testTag("prompt_copy_voice_url_button"),
                        ) {
                            Text("Copy")
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onStartVoicePackDownload(spec)
                        pendingVoicePackPromptId = null
                    },
                    enabled = !isRefreshingThis,
                    modifier = Modifier.testTag("confirm_download_voice_pack_button"),
                ) {
                    Text("Start Download")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingVoicePackPromptId = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    if (showClearAllConfirm) {
        AlertDialog(
            onDismissRequest = { showClearAllConfirm = false },
            title = { Text(stringResource(R.string.dialog_clear_all_title)) },
            text = { Text(stringResource(R.string.dialog_clear_all_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        onClearAllStorage()
                        showClearAllConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ForgePalTheme.semanticColors.incompatible,
                    ),
                    modifier = Modifier.testTag("confirm_clear_storage_button"),
                ) {
                    Text(stringResource(R.string.action_clear_storage))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearAllConfirm = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

internal fun openExternalHttpsUrl(context: Context, rawUrl: String): Boolean {
    if (!ModelDownloadWorker.isValidHttpsUrl(rawUrl)) return false
    return runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(rawUrl.trim())).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (intent.resolveActivity(context.packageManager) == null) {
            return false
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}

private fun copyUrlToClipboard(context: Context, url: String) {
    runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("Model Download URL", url))
    }
}
