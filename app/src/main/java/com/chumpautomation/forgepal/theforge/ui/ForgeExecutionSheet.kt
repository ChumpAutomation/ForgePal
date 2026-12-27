package com.chumpautomation.forgepal.theforge.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.chumpautomation.forgepal.theforge.CompilerDiagnostic
import com.chumpautomation.forgepal.theforge.orchestrator.AgentRole
import com.chumpautomation.forgepal.theforge.orchestrator.ForgeExecutionUiState
import com.chumpautomation.forgepal.theforge.orchestrator.OrchestratorStage
import com.chumpautomation.forgepal.theforge.orchestrator.RoleBackendConfig
import com.chumpautomation.forgepal.theforge.orchestrator.SigningMode
import com.chumpautomation.forgepal.theforge.stableId
import com.chumpautomation.forgepal.theforge.verify.VerifyTransport
import com.example.data.local.entity.ForgePatchEntity
import java.util.Locale

private val STEPPER_STAGES = listOf(
    OrchestratorStage.ARCHITECT to "Architect",
    OrchestratorStage.BUILDER to "Builder",
    OrchestratorStage.AUDITOR to "Audit",
    OrchestratorStage.COMPILE to "Compile",
    OrchestratorStage.FIX to "Fix",
)

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ForgeExecutionSheet(
    state: ForgeExecutionUiState,
    onToggleAutoFix: (Boolean) -> Unit,
    onSelectMaxRetries: (Int) -> Unit,
    onSelectRoleBackend: (AgentRole, RoleBackendConfig) -> Unit,
    onSelectTransport: (VerifyTransport) -> Unit,
    onSelectSigningMode: (SigningMode) -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onSendSelectedDiagnostics: (Set<String>) -> Unit,
    onAcceptPatch: (String) -> Unit,
    onRejectPatch: (String) -> Unit,
    onInstallApk: (String) -> Unit,
    onExportZip: () -> Unit,
    onShareApk: (String) -> Unit,
    onPushGitHub: (() -> Unit)? = null,
    onOpenByoSandboxSetup: () -> Unit,
    onOpenFaq: (String?) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectedDiagnosticIds = remember(state.runId) { mutableStateListOf<String>() }
    var diagFilter by remember { mutableStateOf("ALL") }
    val clipboard = LocalClipboardManager.current
    val scrollState = rememberScrollState()

    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier
            .fillMaxWidth()
            .testTag("forge_execution_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.projectName.ifBlank { "Multi-Agent Execution" },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "${state.status} · ${state.currentStage.name} · ${formatElapsed(state.elapsedMs)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { onOpenFaq("forge-error-loop") }) {
                    Icon(Icons.AutoMirrored.Filled.HelpOutline, contentDescription = "FAQ")
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "Close")
                }
            }

            // 5-Step Stage Stepper
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val activeIndex = STEPPER_STAGES.indexOfFirst { it.first == state.currentStage }.let {
                    if (it >= 0) it else if (state.currentStage == OrchestratorStage.COMPLETED) STEPPER_STAGES.size else 0
                }
                STEPPER_STAGES.forEachIndexed { idx, (_, label) ->
                    val isDone = idx < activeIndex || state.currentStage == OrchestratorStage.COMPLETED
                    val isCurrent = idx == activeIndex && state.currentStage != OrchestratorStage.COMPLETED
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = when {
                            isCurrent -> MaterialTheme.colorScheme.primaryContainer
                            isDone -> MaterialTheme.colorScheme.secondaryContainer
                            else -> MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        border = BorderStroke(
                            1.dp,
                            if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                        ),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isDone || isCurrent) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.outlineVariant,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = if (isDone) "✓" else "${idx + 1}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                            }
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                            )
                        }
                    }
                }
            }

            // Live Compile Progress Bar
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = state.compileProgressMessage.ifBlank { "Ready" },
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "${state.compileProgressPercent.coerceIn(0, 100)}%",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                    )
                }
                LinearProgressIndicator(
                    progress = { (state.compileProgressPercent.coerceIn(0, 100) / 100f) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // Telemetry Strip
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Tokens: ${state.totalPromptTokens + state.totalCompletionTokens}",
                        style = MaterialTheme.typography.labelSmall,
                    )
                    Text(
                        text = "Est. Cost: $${String.format(Locale.US, "%.4f", state.estimatedCostUsd)}",
                        style = MaterialTheme.typography.labelSmall,
                    )
                    Text(
                        text = "Retries: ${state.retryCount}/${state.maxAutoFixRetries}",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }

            // Auto-Fix Loop Controls
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Run Compile Errors Through Loop",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "Automatically send structured diagnostics to Patcher Agent",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = state.enableAutoFixLoop,
                            onCheckedChange = onToggleAutoFix,
                            modifier = Modifier.testTag("forge_autofix_toggle"),
                        )
                    }

                    Text(
                        text = "Max Auto-Fix Retries",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (0..5).forEach { cap ->
                            FilterChip(
                                selected = state.maxAutoFixRetries == cap,
                                onClick = { onSelectMaxRetries(cap) },
                                label = { Text("$cap") },
                                modifier = Modifier.testTag("forge_retry_cap_$cap"),
                            )
                        }
                    }
                }
            }

            // Role Backends, Transport & Signing
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Agent Role Routing", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AgentRole.entries.forEach { role ->
                            val current = state.roleBackends[role] ?: RoleBackendConfig.LocalGguf()
                            val label = when (current) {
                                is RoleBackendConfig.LocalGguf -> "Local"
                                is RoleBackendConfig.LanOpenAi -> "LAN"
                                is RoleBackendConfig.ByokCloud -> "Cloud"
                            }
                            FilterChip(
                                selected = true,
                                onClick = {
                                    val next = when (current) {
                                        is RoleBackendConfig.LocalGguf -> RoleBackendConfig.ByokCloud(
                                            source = com.chumpautomation.forgepal.theforge.orchestrator.CloudSource.FORGE_AI_STUDIO,
                                        )
                                        is RoleBackendConfig.ByokCloud -> RoleBackendConfig.LanOpenAi(
                                            baseUrl = "http://127.0.0.1:11434/v1",
                                            modelId = "default",
                                        )
                                        is RoleBackendConfig.LanOpenAi -> RoleBackendConfig.LocalGguf()
                                    }
                                    onSelectRoleBackend(role, next)
                                },
                                label = { Text("${role.name.lowercase().replaceFirstChar { it.uppercase() }}: $label") },
                                modifier = Modifier.testTag("forge_role_${role.name.lowercase()}"),
                            )
                        }
                    }

                    Text("Compile Transport", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        VerifyTransport.entries.forEach { transport ->
                            FilterChip(
                                selected = state.verifyTransport == transport,
                                onClick = { onSelectTransport(transport) },
                                label = { Text(transportLabel(transport)) },
                                modifier = Modifier.testTag("forge_sheet_transport_${transport.name.lowercase()}"),
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Signing:", style = MaterialTheme.typography.labelSmall)
                        SigningMode.entries.forEach { mode ->
                            FilterChip(
                                selected = state.signingMode == mode,
                                onClick = { onSelectSigningMode(mode) },
                                label = { Text(if (mode == SigningMode.DEBUG_AUTO) "Debug" else "Release") },
                            )
                        }
                        TextButton(onClick = onOpenByoSandboxSetup) {
                            Icon(Icons.Filled.Cloud, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("BYO Sandbox")
                        }
                    }
                }
            }

            // Full Gradle Escalation Banner
            if (state.requiresFullGradleEscalation) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                            Text(
                                text = "Full Gradle Build Recommended",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                        Text(
                            text = state.escalationReasons.joinToString("; ").ifBlank {
                                "This project uses features requiring Gradle (KSP/Room/Hilt/NDK/.aab)."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = onExportZip) { Text("Export Gradle .zip") }
                            TextButton(onClick = onOpenByoSandboxSetup) { Text("Configure BYO Sandbox") }
                        }
                    }
                }
            }

            // Run Controls
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.isRunning) {
                    OutlinedButton(onClick = onPause) {
                        Icon(Icons.Filled.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Pause")
                    }
                    OutlinedButton(onClick = onCancel) {
                        Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Cancel")
                    }
                } else if (state.runId != null && state.currentStage != OrchestratorStage.COMPLETED) {
                    Button(onClick = onResume) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Resume")
                    }
                }
            }

            // Streaming Log Console
            if (state.logs.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Build & Agent Log (${state.logs.size})", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                            IconButton(
                                onClick = {
                                    val text = state.logs.joinToString("\n") { "[${it.stage}] ${it.message}" }
                                    clipboard.setText(AnnotatedString(text))
                                },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(Icons.Filled.ContentCopy, contentDescription = "Copy log", modifier = Modifier.size(16.dp))
                            }
                        }
                        val tailLogs = state.logs.takeLast(60)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 180.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            tailLogs.forEach { entry ->
                                Text(
                                    text = "[${entry.stage}] ${entry.message}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = if (entry.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                }
            }

            // Compiler Diagnostics Selection & Manual Patcher Trigger
            if (state.diagnostics.isNotEmpty()) {
                Text(
                    text = "Compiler Diagnostics (${state.diagnostics.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("ALL", "ERROR", "WARNING").forEach { sev ->
                        FilterChip(
                            selected = diagFilter == sev,
                            onClick = { diagFilter = sev },
                            label = { Text(sev) },
                        )
                    }
                }
                val visibleDiags = state.diagnostics.filter {
                    diagFilter == "ALL" || it.severity.equals(diagFilter, ignoreCase = true)
                }
                visibleDiags.forEach { diag ->
                    DiagnosticRow(
                        diag = diag,
                        checked = selectedDiagnosticIds.contains(diag.stableId()),
                        onCheckedChange = { isChecked ->
                            val id = diag.stableId()
                            if (isChecked) {
                                if (!selectedDiagnosticIds.contains(id)) selectedDiagnosticIds.add(id)
                            } else {
                                selectedDiagnosticIds.remove(id)
                            }
                        },
                    )
                }
                Button(
                    onClick = { onSendSelectedDiagnostics(selectedDiagnosticIds.toSet()) },
                    enabled = selectedDiagnosticIds.isNotEmpty(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("forge_send_selected_errors_button"),
                ) {
                    Text("Send Selected Errors to Patcher Agent (${selectedDiagnosticIds.size})")
                }
            }

            // Unified Diff Cards (Swipe right = Accept, Swipe left = Reject + accessible buttons)
            val pendingPatches = state.patches.filter { it.status == "PENDING_REVIEW" }
            if (pendingPatches.isNotEmpty()) {
                Text(
                    text = "Pending Diffs (${pendingPatches.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                pendingPatches.forEach { patch ->
                    UnifiedDiffCard(
                        patch = patch,
                        onAccept = { onAcceptPatch(patch.patchId) },
                        onReject = { onRejectPatch(patch.patchId) },
                    )
                }
            }

            // Completion Actions Bar
            if (state.outputApkPath != null || state.currentStage == OrchestratorStage.COMPLETED) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    state.outputApkPath?.let { apkPath ->
                        Button(
                            onClick = { onInstallApk(apkPath) },
                            modifier = Modifier.testTag("forge_install_apk_button"),
                        ) {
                            Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Install APK")
                        }
                        OutlinedButton(onClick = { onShareApk(apkPath) }) {
                            Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Share APK")
                        }
                    }
                    OutlinedButton(onClick = onExportZip) {
                        Icon(Icons.Filled.FolderZip, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Export Gradle .zip")
                    }
                    if (onPushGitHub != null) {
                        OutlinedButton(onClick = onPushGitHub) {
                            Text("Push to GitHub")
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun DiagnosticRow(
    diag: CompilerDiagnostic,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = checked,
                onCheckedChange = onCheckedChange,
                modifier = Modifier.testTag("forge_diag_checkbox_${diag.stableId()}"),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "[${diag.severity}] ${diag.filePath}:${diag.line}",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (diag.severity.equals("ERROR", true)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = diag.message,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UnifiedDiffCard(
    patch: ForgePatchEntity,
    onAccept: () -> Unit,
    onReject: () -> Unit,
) {
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            when (value) {
                SwipeToDismissBoxValue.StartToEnd -> {
                    onAccept()
                    true
                }
                SwipeToDismissBoxValue.EndToStart -> {
                    onReject()
                    true
                }
                SwipeToDismissBoxValue.Settled -> false
            }
        },
    )

    SwipeToDismissBox(
        state = dismissState,
        backgroundContent = {
            val isAccept = dismissState.targetValue == SwipeToDismissBoxValue.StartToEnd
            val bg = if (isAccept) Color(0xFF1B5E20) else Color(0xFF8E0000)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(bg, RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                contentAlignment = if (isAccept) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                Text(
                    text = if (isAccept) "Accept Patch" else "Reject Patch",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                )
            }
        },
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "${patch.targetFilePath} — ${patch.rationale.ifBlank { "Patch" }}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(8.dp))
                        .padding(8.dp),
                ) {
                    patch.unifiedDiff.lines().forEach { line ->
                        val color = when {
                            line.startsWith("+") && !line.startsWith("+++") -> Color(0xFF4CAF50)
                            line.startsWith("-") && !line.startsWith("---") -> MaterialTheme.colorScheme.error
                            line.startsWith("@@") -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Text(
                            text = line,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = color,
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onAccept,
                        modifier = Modifier.testTag("forge_diff_accept_${patch.patchId}"),
                    ) {
                        Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Accept")
                    }
                    OutlinedButton(
                        onClick = onReject,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.testTag("forge_diff_reject_${patch.patchId}"),
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Reject")
                    }
                }
            }
        }
    }
}

private fun transportLabel(transport: VerifyTransport): String = when (transport) {
    VerifyTransport.ON_DEVICE_COMPILER -> "On-Device APK"
    VerifyTransport.BYO_REMOTE_SANDBOX -> "BYO Sandbox"
    VerifyTransport.TERMUX_LOCAL -> "Termux"
    VerifyTransport.GITHUB_ACTIONS -> "GitHub Actions"
    VerifyTransport.PASTED_LOG -> "Pasted Log"
}

private fun formatElapsed(elapsedMs: Long): String {
    val totalSec = (elapsedMs / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return if (min > 0L) "${min}m ${sec}s" else "${sec}s"
}
