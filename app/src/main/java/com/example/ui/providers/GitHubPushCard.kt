package com.example.ui.providers

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.github.GitHubPushClient
import com.example.core.github.GitHubPushConfig
import com.example.core.github.GitHubPushResult
import com.example.core.github.GitHubPushSource
import com.example.ui.theme.ForgePalTheme

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GitHubPushCard(
    config: GitHubPushConfig,
    workspaceFileCount: Int,
    lastResult: GitHubPushResult?,
    isBusy: Boolean,
    onSaveConfig: (ownerRepo: String, branch: String, subdir: String, token: String) -> Unit,
    onTestAccess: (ownerRepo: String, branch: String, subdir: String, token: String) -> Unit,
    onPushWorkspace: (
        ownerRepo: String,
        branch: String,
        subdir: String,
        token: String,
        commitMessage: String,
        includePersonaBundle: Boolean,
        sourceId: String?,
    ) -> Unit,
    onClearToken: () -> Unit,
    modifier: Modifier = Modifier,
    pushSources: List<GitHubPushSource> = emptyList(),
) {
    val context = LocalContext.current
    val semantic = ForgePalTheme.semanticColors

    var ownerRepo by remember(config.ownerRepo) { mutableStateOf(config.ownerRepo) }
    var branch by remember(config.branch) { mutableStateOf(config.branch.ifBlank { "main" }) }
    var subdir by remember(config.remoteSubdir) { mutableStateOf(config.remoteSubdir) }
    var tokenInput by remember { mutableStateOf("") }
    var showToken by remember { mutableStateOf(false) }
    var commitMessage by remember { mutableStateOf("Push ForgePal workspace") }
    var includePersonaBundle by remember { mutableStateOf(true) }

    LaunchedEffect(config.hasToken, config.maskedToken) {
        if (config.hasToken) {
            tokenInput = ""
        }
    }
    var selectedSourceId by remember(pushSources) {
        mutableStateOf(
            pushSources.firstOrNull { it.id == GitHubPushClient.DEFAULT_SOURCE_ID }?.id
                ?: pushSources.firstOrNull()?.id,
        )
    }

    val activeSource = pushSources.firstOrNull { it.id == selectedSourceId } ?: pushSources.firstOrNull()
    val sourceFileCount = activeSource?.fileCount ?: workspaceFileCount
    val queuedFileCount = sourceFileCount + if (includePersonaBundle) 1 else 0
    val normalizedRepoPreview = remember(ownerRepo) { GitHubPushClient.validateOwnerRepo(ownerRepo) }
    val hasEffectiveToken = config.hasToken || tokenInput.isNotBlank()
    val canSubmit = !isBusy && ownerRepo.isNotBlank() && hasEffectiveToken

    val openUrl: (String) -> Unit = { url ->
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .testTag("github_push_card"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.CloudUpload,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Direct GitHub Project Push",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val tokenBadge = if (config.hasToken) "Encrypted PAT" else "PAT required"
                        Text(
                            text = "$tokenBadge · $queuedFileCount file(s) ready",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (config.hasToken) {
                    TextButton(
                        onClick = onClearToken,
                        enabled = !isBusy,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("github_clear_pat_button"),
                    ) {
                        Text(
                            text = "Clear PAT",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (pushSources.size > 1) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Project Source",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        pushSources.forEach { source ->
                            FilterChip(
                                selected = activeSource?.id == source.id,
                                onClick = { selectedSourceId = source.id },
                                label = {
                                    Text(
                                        text = "${source.label} (${source.fileCount})",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                modifier = Modifier.testTag("github_source_${source.id}"),
                            )
                        }
                    }
                }
            }

            OutlinedTextField(
                value = ownerRepo,
                onValueChange = { ownerRepo = it },
                label = {
                    Text(
                        text = "Repository (owner/repo or URL)",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                placeholder = { Text("owner/repo or https://github.com/owner/repo") },
                supportingText = when {
                    ownerRepo.isBlank() -> null
                    normalizedRepoPreview == null -> {
                        { Text("Enter valid owner/repo (e.g. ChumpAutomation/ForgePal)") }
                    }
                    normalizedRepoPreview != ownerRepo.trim() -> {
                        { Text("Normalized target: $normalizedRepoPreview") }
                    }
                    else -> null
                },
                isError = ownerRepo.isNotBlank() && normalizedRepoPreview == null,
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("github_repo_input"),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = branch,
                    onValueChange = { branch = it },
                    label = {
                        Text(
                            text = "Branch",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    placeholder = { Text("main") },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("github_branch_input"),
                )
                OutlinedTextField(
                    value = subdir,
                    onValueChange = { subdir = it },
                    label = {
                        Text(
                            text = "Subfolder",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    placeholder = { Text("optional, e.g. apps/demo") },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("github_subdir_input"),
                )
            }

            OutlinedTextField(
                value = tokenInput,
                onValueChange = { tokenInput = it },
                label = {
                    Text(
                        text = if (config.hasToken) {
                            "GitHub PAT (${config.maskedToken})"
                        } else {
                            "GitHub Personal Access Token"
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                placeholder = {
                    Text(
                        if (config.hasToken) {
                            "Leave blank to keep saved PAT"
                        } else {
                            "ghp_... or github_pat_..."
                        },
                    )
                },
                supportingText = if (!config.hasToken) {
                    { Text("Classic PAT ('repo' scope) or Fine-grained ('Contents: Read & write').") }
                } else {
                    null
                },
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
                    .testTag("github_token_input"),
            )

            if (!config.hasToken) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = {
                            openUrl("https://github.com/settings/tokens/new?scopes=repo&description=ForgePal")
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("github_create_pat_link"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Create PAT on GitHub",
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            OutlinedTextField(
                value = commitMessage,
                onValueChange = { commitMessage = it },
                label = { Text("Commit Message", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("github_commit_input"),
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(role = Role.Checkbox) {
                        includePersonaBundle = !includePersonaBundle
                    },
            ) {
                Checkbox(
                    checked = includePersonaBundle,
                    onCheckedChange = null,
                    modifier = Modifier.testTag("github_include_personas_checkbox"),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Include forgepal-personas.json bundle",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        onSaveConfig(ownerRepo, branch, subdir, tokenInput)
                    },
                    enabled = canSubmit,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("github_save_button"),
                ) {
                    Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Save", maxLines = 1, softWrap = false)
                }

                OutlinedButton(
                    onClick = {
                        onTestAccess(ownerRepo, branch, subdir, tokenInput)
                    },
                    enabled = canSubmit,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("github_test_button"),
                ) {
                    Icon(Icons.Filled.NetworkCheck, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Test", maxLines = 1, softWrap = false)
                }
            }

            Button(
                onClick = {
                    onPushWorkspace(
                        ownerRepo,
                        branch,
                        subdir,
                        tokenInput,
                        commitMessage,
                        includePersonaBundle,
                        activeSource?.id,
                    )
                },
                enabled = canSubmit && queuedFileCount > 0,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("github_push_button"),
            ) {
                if (isBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    Icon(Icons.Filled.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (isBusy) {
                        "Working..."
                    } else {
                        "Push to GitHub ($queuedFileCount file${if (queuedFileCount == 1) "" else "s"})"
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (lastResult != null) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = if (lastResult.success) semantic.optimalContainer else semantic.incompatibleContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("github_status_banner"),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = lastResult.message,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (lastResult.success) semantic.optimal else semantic.incompatible,
                        )
                        val url = lastResult.repoUrl
                        if (lastResult.success && !url.isNullOrBlank()) {
                            TextButton(
                                onClick = { openUrl(url) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("Open on GitHub", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }
        }
    }
}
