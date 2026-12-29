package com.chumpautomation.forgepal.theforge.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.work.WorkInfo
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chumpautomation.forgepal.theforge.ForgeProjectType
import com.chumpautomation.forgepal.theforge.ForgeWorkspacePaths
import com.chumpautomation.forgepal.theforge.WorkspaceMeta
import com.chumpautomation.forgepal.theforge.WorkspaceStatus
import com.chumpautomation.forgepal.theforge.compiler.ApkCompilerClient
import com.chumpautomation.forgepal.theforge.compiler.ApkInstallAction
import com.chumpautomation.forgepal.theforge.compiler.ApkInstallHelper
import com.chumpautomation.forgepal.theforge.compiler.CompilerToolchainManager
import com.chumpautomation.forgepal.theforge.compiler.ForgeZipExporter
import com.chumpautomation.forgepal.theforge.compiler.ReleaseKeystoreStore
import com.chumpautomation.forgepal.theforge.compiler.ToolchainStatus
import com.chumpautomation.forgepal.theforge.data.ForgeGateState
import com.chumpautomation.forgepal.theforge.data.ForgeIsolatedStore
import com.chumpautomation.forgepal.theforge.data.ForgeProvider
import com.chumpautomation.forgepal.theforge.data.ForgeWorkspaceStorage
import com.chumpautomation.forgepal.theforge.engine.ForgeEngine
import com.chumpautomation.forgepal.theforge.engine.ForgeRunProgress
import com.chumpautomation.forgepal.theforge.orchestrator.ForgeOrchestrator
import com.chumpautomation.forgepal.theforge.orchestrator.ForgeRunConfig
import com.chumpautomation.forgepal.theforge.orchestrator.defaultRoleBackends
import com.chumpautomation.forgepal.theforge.sandbox.ByoSandboxClient
import com.chumpautomation.forgepal.theforge.sandbox.ByoSandboxStore
import com.chumpautomation.forgepal.theforge.verify.VerifyTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

object TheForgeEntryPoint {
    const val ROUTE = "the_forge"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TheForgeScreen(
    store: ForgeIsolatedStore,
    storage: ForgeWorkspaceStorage,
    engine: ForgeEngine,
    onNavigateBack: () -> Unit,
    onPushWorkspaceToGitHub: (suspend (WorkspaceMeta) -> Result<String>)? = null,
    onOpenGitHubSettings: (() -> Unit)? = null,
    orchestrator: ForgeOrchestrator? = null,
    toolchainManager: CompilerToolchainManager? = null,
    compilerClient: ApkCompilerClient? = null,
    byoSandboxStore: ByoSandboxStore? = null,
    byoSandboxClient: ByoSandboxClient? = null,
    releaseKeystoreStore: ReleaseKeystoreStore? = null,
    zipExporter: ForgeZipExporter = ForgeZipExporter,
    onOpenFaq: (String?) -> Unit = {},
    onOpenByoSandbox: () -> Unit = {},
) {
    val context = LocalContext.current
    val gateState by store.gateState.collectAsStateWithLifecycle()
    val progress by engine.progress.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    var workspaces by remember { mutableStateOf<List<WorkspaceMeta>>(emptyList()) }
    var activeBuildJob by remember { mutableStateOf<Job?>(null) }
    var pushingWorkspaceId by remember { mutableStateOf<String?>(null) }
    var showKeysDialog by remember { mutableStateOf(false) }
    var showExecutionSheet by remember { mutableStateOf(false) }
    var pendingDeleteWorkspace by remember { mutableStateOf<WorkspaceMeta?>(null) }
    var toolchainStatus by remember { mutableStateOf<ToolchainStatus?>(null) }
    var downloadWorkInfo by remember { mutableStateOf<WorkInfo?>(null) }
    var isOptimizingDex by remember { mutableStateOf(false) }
    var optimizeDexStatus by remember { mutableStateOf<String?>(null) }

    val offlineImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null && toolchainManager != null) {
            coroutineScope.launch {
                val res = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        toolchainManager.importOfflineBundleZip(input)
                    } ?: Result.failure(IllegalStateException("Could not open selected archive."))
                }
                res.fold(
                    onSuccess = { status ->
                        toolchainStatus = status
                        snackbarHostState.showSnackbar("Toolchain bundle imported and verified.")
                    },
                    onFailure = { err ->
                        snackbarHostState.showSnackbar(err.message ?: "Offline import failed.")
                    },
                )
            }
        }
    }

    suspend fun refreshWorkspaces() {
        workspaces = withContext(Dispatchers.IO) {
            storage.listWorkspaces()
        }
    }

    LaunchedEffect(gateState.isEnabled, toolchainManager) {
        if (gateState.isEnabled) {
            refreshWorkspaces()
        }
        if (toolchainManager != null) {
            toolchainStatus = withContext(Dispatchers.IO) { toolchainManager.inspectStatus() }
        }
    }

    LaunchedEffect(toolchainManager) {
        val mgr = toolchainManager ?: return@LaunchedEffect
        val flow = mgr.observeDownloadWork(context) ?: return@LaunchedEffect
        runCatching {
            flow.collect { infos ->
                val latest = infos.lastOrNull { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
                    ?: infos.lastOrNull()
                val prevState = downloadWorkInfo?.state
                downloadWorkInfo = latest
                if (latest?.state != prevState && latest?.state?.isFinished == true) {
                    toolchainStatus = withContext(Dispatchers.IO) { mgr.inspectStatus() }
                }
            }
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.testTag("theforge_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
                title = {
                    Column {
                        Text(
                            text = "The Forge",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = when {
                                !gateState.isEnabled -> "Dormant · Air-Gap Enforced"
                                gateState.activeProvider == ForgeProvider.LOCAL_ONLY -> "Local-Only AI Project Builder"
                                else -> "Hybrid AI Project Builder"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { onOpenFaq(null) },
                        modifier = Modifier.testTag("theforge_open_faq_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                            contentDescription = "Build-to-Deploy FAQ",
                        )
                    }
                    if (gateState.isEnabled) {
                        IconButton(
                            onClick = { showKeysDialog = true },
                            modifier = Modifier.testTag("theforge_manage_keys_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Key,
                                contentDescription = "Manage BYOK API Keys",
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                ),
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            if (!gateState.isEnabled) {
                AirGapGateContent(
                    onEnableForge = { provider, apiKey ->
                        if (apiKey.isNotBlank()) {
                            store.saveApiKey(provider, apiKey)
                        }
                        store.enableForge(acceptedVersion = 1, provider = provider)
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 760.dp),
                )
            } else {
                ActiveForgeDashboard(
                    gateState = gateState,
                    progress = progress,
                    workspaces = workspaces,
                    onDisableAndPurge = {
                        activeBuildJob?.cancel()
                        activeBuildJob = null
                        store.disableAndPurgeKeys()
                        coroutineScope.launch {
                            snackbarHostState.showSnackbar("The Forge disabled and all BYOK keys purged.")
                        }
                    },
                    onStartBuild = { projectName, prompt, projectType, transport, pastedLog ->
                        if (activeBuildJob?.isActive == true) {
                            coroutineScope.launch {
                                snackbarHostState.showSnackbar("A Forge build is already running.")
                            }
                            return@ActiveForgeDashboard
                        }
                        val baseId = projectName
                            .trim()
                            .ifBlank { "project" }
                            .replace(Regex("[^A-Za-z0-9_-]"), "_")
                            .take(32)
                        val workspaceId = ForgeWorkspacePaths.sanitizeWorkspaceId(
                            "${baseId}_${System.currentTimeMillis()}",
                        )
                        activeBuildJob = coroutineScope.launch {
                            val result = engine.runFullBuild(
                                workspaceId = workspaceId,
                                userPrompt = prompt.trim(),
                                projectType = projectType,
                                transport = transport,
                                pastedLog = pastedLog?.takeIf { it.isNotBlank() },
                            )
                            refreshWorkspaces()
                            result.fold(
                                onSuccess = { meta ->
                                    val msg = if (meta.status == WorkspaceStatus.COMPLETED) {
                                        "Build completed: ${meta.projectName}"
                                    } else {
                                        "Build finished with status ${meta.status.name}"
                                    }
                                    snackbarHostState.showSnackbar(msg)
                                },
                                onFailure = { err ->
                                    snackbarHostState.showSnackbar(
                                        err.message ?: "Forge build failed.",
                                    )
                                },
                            )
                        }
                    },
                    onCancelBuild = {
                        activeBuildJob?.cancel()
                        activeBuildJob = null
                    },
                    pushingWorkspaceId = pushingWorkspaceId,
                    onRequestPushWorkspace = if (onPushWorkspaceToGitHub != null) {
                        { meta ->
                            if (pushingWorkspaceId == null) {
                                pushingWorkspaceId = meta.workspaceId
                                coroutineScope.launch {
                                    val pushRes = onPushWorkspaceToGitHub(meta)
                                    pushingWorkspaceId = null
                                    pushRes.fold(
                                        onSuccess = { summary ->
                                            snackbarHostState.showSnackbar(
                                                summary.lineSequence().firstOrNull().orEmpty()
                                                    .ifBlank { "Pushed ${meta.projectName} to GitHub." },
                                            )
                                        },
                                        onFailure = { err ->
                                            val message = err.message ?: "GitHub push failed."
                                            val canOpenSettings = onOpenGitHubSettings != null &&
                                                message.contains("Settings", ignoreCase = true)
                                            val action = snackbarHostState.showSnackbar(
                                                message = message,
                                                actionLabel = if (canOpenSettings) "Settings" else null,
                                                duration = SnackbarDuration.Long,
                                            )
                                            if (action == SnackbarResult.ActionPerformed) {
                                                onOpenGitHubSettings?.invoke()
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    } else {
                        null
                    },
                    onRequestDeleteWorkspace = { meta ->
                        pendingDeleteWorkspace = meta
                    },
                    toolchainStatus = toolchainStatus,
                    downloadWorkInfo = downloadWorkInfo,
                    isOptimizingDex = isOptimizingDex,
                    optimizeDexStatus = optimizeDexStatus,
                    onDownloadToolchain = {
                        toolchainManager?.enqueueDownload(context)
                        coroutineScope.launch {
                            snackbarHostState.showSnackbar("Toolchain download queued via WorkManager.")
                        }
                    },
                    onCancelToolchainDownload = {
                        toolchainManager?.cancelDownload(context)
                        coroutineScope.launch {
                            snackbarHostState.showSnackbar("Toolchain download cancelled.")
                        }
                    },
                    onOptimizeCompilerDex = {
                        if (compilerClient != null && !isOptimizingDex) {
                            isOptimizingDex = true
                            optimizeDexStatus = "Starting isolated :compiler DEX optimization..."
                            coroutineScope.launch {
                                val res = compilerClient.bootstrapToolchainDex(
                                    onProgress = { _, _, _, msg ->
                                        optimizeDexStatus = msg
                                    },
                                )
                                isOptimizingDex = false
                                toolchainStatus = toolchainManager?.let { mgr ->
                                    withContext(Dispatchers.IO) { mgr.inspectStatus() }
                                }
                                if (res.success) {
                                    optimizeDexStatus = "Compiler DEX optimization complete."
                                    snackbarHostState.showSnackbar("On-device compiler optimized in :compiler process.")
                                } else {
                                    val msg = res.errorSummary ?: "DEX optimization failed."
                                    optimizeDexStatus = msg
                                    snackbarHostState.showSnackbar(msg)
                                }
                            }
                        }
                    },
                    onImportOfflineToolchain = {
                        offlineImportLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
                    },
                    onOpenByoSandbox = onOpenByoSandbox,
                    onOpenExecutionSheet = { pName, prompt, transport ->
                        if (orchestrator != null && prompt.isNotBlank() && !orchestrator.state.value.isRunning) {
                            val current = orchestrator.state.value
                            val baseId = pName.trim().ifBlank { "ForgeApp" }
                                .replace(Regex("[^A-Za-z0-9_-]"), "_")
                                .take(32)
                            val wsId = ForgeWorkspacePaths.sanitizeWorkspaceId("${baseId}_${System.currentTimeMillis()}")
                            orchestrator.startRun(
                                ForgeRunConfig(
                                    workspaceId = wsId,
                                    projectName = pName.trim().ifBlank { "ForgeApp" },
                                    userPrompt = prompt.trim(),
                                    roleBackends = current.roleBackends,
                                    verifyTransport = transport,
                                    signingMode = current.signingMode,
                                    enableAutoFixLoop = current.enableAutoFixLoop,
                                    maxAutoFixRetries = current.maxAutoFixRetries,
                                ),
                            )
                        }
                        showExecutionSheet = true
                    },
                    hasOrchestrator = orchestrator != null,
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 760.dp),
                )
            }
        }
    }

    if (showExecutionSheet && orchestrator != null) {
        val execState by orchestrator.state.collectAsStateWithLifecycle()
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { showExecutionSheet = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
        ) {
            ForgeExecutionSheet(
                state = execState,
                onToggleAutoFix = { enabled ->
                    val runId = execState.runId
                    if (runId != null) {
                        coroutineScope.launch { orchestrator.updateLoopConfig(runId, enabled, execState.maxAutoFixRetries) }
                    } else {
                        orchestrator.updateDraftLoopConfig(enabled, execState.maxAutoFixRetries)
                    }
                },
                onSelectMaxRetries = { max ->
                    val runId = execState.runId
                    if (runId != null) {
                        coroutineScope.launch { orchestrator.updateLoopConfig(runId, execState.enableAutoFixLoop, max) }
                    } else {
                        orchestrator.updateDraftLoopConfig(execState.enableAutoFixLoop, max)
                    }
                },
                onSelectRoleBackend = { role, backend ->
                    orchestrator.updateRoleBackend(role, backend)
                },
                onSelectTransport = { transport ->
                    orchestrator.updateVerifyTransport(transport)
                },
                onSelectSigningMode = { mode ->
                    orchestrator.updateSigningMode(mode)
                },
                onPause = { orchestrator.pauseRun() },
                onResume = { execState.runId?.let { orchestrator.resumeRun(it) } },
                onCancel = { orchestrator.cancelRun() },
                onSendSelectedDiagnostics = { ids ->
                    execState.runId?.let { runId ->
                        coroutineScope.launch {
                            orchestrator.sendSelectedDiagnosticsToPatcher(runId, ids)
                        }
                    }
                },
                onAcceptPatch = { id ->
                    coroutineScope.launch {
                        orchestrator.acceptPatch(id)
                    }
                },
                onRejectPatch = { id ->
                    coroutineScope.launch {
                        orchestrator.rejectPatch(id)
                    }
                },
                onInstallApk = { apkPath ->
                    when (val action = ApkInstallHelper.buildInstallIntent(context, File(apkPath))) {
                        is ApkInstallAction.LaunchInstaller -> runCatching { context.startActivity(action.intent) }
                        is ApkInstallAction.RequestUnknownSources -> runCatching { context.startActivity(action.settingsIntent) }
                        is ApkInstallAction.Error -> coroutineScope.launch { snackbarHostState.showSnackbar(action.message) }
                    }
                },
                onExportZip = {
                    val wsId = execState.workspaceId.ifBlank { workspaces.firstOrNull()?.workspaceId.orEmpty() }
                    val pName = execState.projectName.ifBlank { "ForgePalProject" }
                    if (wsId.isNotBlank()) {
                        coroutineScope.launch {
                            val res = withContext(Dispatchers.IO) {
                                zipExporter.exportWorkspaceZip(storage, wsId, pName, File(context.cacheDir, "exports"))
                            }
                            res.fold(
                                onSuccess = { z -> snackbarHostState.showSnackbar("Exported ${z.name}") },
                                onFailure = { e -> snackbarHostState.showSnackbar(e.message ?: "Export failed") },
                            )
                        }
                    }
                },
                onShareApk = { apkPath ->
                    ApkInstallHelper.buildShareIntent(context, File(apkPath)).onSuccess { intent ->
                        runCatching { context.startActivity(android.content.Intent.createChooser(intent, "Share APK")) }
                    }
                },
                onPushGitHub = if (onPushWorkspaceToGitHub != null) {
                    {
                        val meta = workspaces.firstOrNull { it.workspaceId == execState.workspaceId }
                        if (meta != null) {
                            coroutineScope.launch {
                                onPushWorkspaceToGitHub(meta)
                            }
                        }
                    }
                } else {
                    null
                },
                onOpenByoSandboxSetup = onOpenByoSandbox,
                onOpenFaq = { section -> onOpenFaq(section) },
                onDismiss = { showExecutionSheet = false },
            )
        }
    }

    if (showKeysDialog && gateState.isEnabled) {
        ManageForgeKeysDialog(
            gateState = gateState,
            onDismiss = { showKeysDialog = false },
            onSaveKeys = { activeProvider, aiStudioKey, openRouterKey ->
                store.setProvider(activeProvider)
                if (aiStudioKey.isNotBlank()) {
                    store.saveApiKey(ForgeProvider.AI_STUDIO, aiStudioKey)
                }
                if (openRouterKey.isNotBlank()) {
                    store.saveApiKey(ForgeProvider.OPENROUTER, openRouterKey)
                }
                showKeysDialog = false
                coroutineScope.launch {
                    snackbarHostState.showSnackbar("Updated provider & encrypted BYOK keys.")
                }
            },
        )
    }

    pendingDeleteWorkspace?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteWorkspace = null },
            title = { Text("Delete Workspace?") },
            text = {
                Text(
                    "Permanently remove \"${target.projectName}\" (${target.workspaceId}) and all generated files in tree/?",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val id = target.workspaceId
                        pendingDeleteWorkspace = null
                        coroutineScope.launch {
                            withContext(Dispatchers.IO) {
                                storage.deleteWorkspace(id)
                            }
                            refreshWorkspaces()
                            snackbarHostState.showSnackbar("Deleted workspace $id.")
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    modifier = Modifier.testTag("theforge_confirm_delete_button"),
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteWorkspace = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AirGapGateContent(
    onEnableForge: (provider: ForgeProvider, apiKey: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var disclaimerChecked by rememberSaveable { mutableStateOf(false) }
    var selectedProvider by rememberSaveable { mutableStateOf(ForgeProvider.AI_STUDIO) }
    var apiKeyInput by rememberSaveable { mutableStateOf("") }
    var showApiKey by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Filled.Lock,
                                contentDescription = "Air-gap locked",
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    Column {
                        Text(
                            text = "Air-Gap Isolation Active",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "Zero sockets • Zero background sync",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Text(
                    text = "Core ForgePal operates 100% offline and air-gapped. Enabling The Forge unlocks the hybrid AI project builder, which connects to external cloud APIs (Google AI Studio / OpenRouter) and transmits project prompts, file snippets, and compiler logs off-device.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Text(
                    text = "Your BYOK API keys are stored encrypted on-device in isolated preferences and are wiped immediately when you tap \"Disable & Purge Keys\".",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Checkbox) {
                            disclaimerChecked = !disclaimerChecked
                        }
                        .padding(vertical = 4.dp)
                        .testTag("theforge_disclaimer_checkbox_row"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = disclaimerChecked,
                        onCheckedChange = null,
                        modifier = Modifier.testTag("theforge_disclaimer_checkbox"),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "I understand The Forge is not air-gapped and transmits project data to cloud providers",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }

        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Cloud Provider & Optional BYOK Key",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(ForgeProvider.AI_STUDIO, ForgeProvider.OPENROUTER, ForgeProvider.LOCAL_ONLY).forEach { provider ->
                        val label = when (provider) {
                            ForgeProvider.AI_STUDIO -> "Google AI Studio"
                            ForgeProvider.OPENROUTER -> "OpenRouter"
                            ForgeProvider.LOCAL_ONLY -> "Local Only (Air-Gapped)"
                        }
                        FilterChip(
                            selected = selectedProvider == provider,
                            onClick = { selectedProvider = provider },
                            label = { Text(label) },
                            modifier = Modifier.testTag("theforge_gate_provider_${provider.name.lowercase()}"),
                        )
                    }
                }

                if (selectedProvider != ForgeProvider.LOCAL_ONLY) {
                    OutlinedTextField(
                        value = apiKeyInput,
                        onValueChange = { apiKeyInput = it },
                        label = {
                            Text(
                                if (selectedProvider == ForgeProvider.AI_STUDIO) {
                                    "Google AI Studio API Key (optional)"
                                } else {
                                    "OpenRouter API Key (optional)"
                                },
                            )
                        },
                        singleLine = true,
                        visualTransformation = if (showApiKey) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(onClick = { showApiKey = !showApiKey }) {
                                Icon(
                                    imageVector = if (showApiKey) {
                                        Icons.Filled.VisibilityOff
                                    } else {
                                        Icons.Filled.Visibility
                                    },
                                    contentDescription = if (showApiKey) "Hide API key" else "Show API key",
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("theforge_gate_apikey_input"),
                    )
                }

                Button(
                    onClick = {
                        onEnableForge(
                            selectedProvider,
                            if (selectedProvider == ForgeProvider.LOCAL_ONLY) "" else apiKeyInput,
                        )
                    },
                    enabled = disclaimerChecked || selectedProvider == ForgeProvider.LOCAL_ONLY,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("theforge_enable_button"),
                ) {
                    Text(
                        if (selectedProvider == ForgeProvider.LOCAL_ONLY) {
                            "Enable The Forge (Local Only)"
                        } else {
                            "Enable The Forge"
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActiveForgeDashboard(
    gateState: ForgeGateState,
    progress: ForgeRunProgress?,
    workspaces: List<WorkspaceMeta>,
    onDisableAndPurge: () -> Unit,
    onStartBuild: (
        projectName: String,
        prompt: String,
        projectType: ForgeProjectType,
        transport: VerifyTransport,
        pastedLog: String?,
    ) -> Unit,
    onCancelBuild: () -> Unit,
    onRequestDeleteWorkspace: (WorkspaceMeta) -> Unit,
    modifier: Modifier = Modifier,
    pushingWorkspaceId: String? = null,
    onRequestPushWorkspace: ((WorkspaceMeta) -> Unit)? = null,
    toolchainStatus: ToolchainStatus? = null,
    downloadWorkInfo: WorkInfo? = null,
    isOptimizingDex: Boolean = false,
    optimizeDexStatus: String? = null,
    onDownloadToolchain: () -> Unit = {},
    onCancelToolchainDownload: () -> Unit = {},
    onOptimizeCompilerDex: () -> Unit = {},
    onImportOfflineToolchain: () -> Unit = {},
    onOpenByoSandbox: () -> Unit = {},
    onOpenExecutionSheet: (projectName: String, prompt: String, transport: VerifyTransport) -> Unit = { _, _, _ -> },
    hasOrchestrator: Boolean = false,
) {
    var projectName by rememberSaveable { mutableStateOf("") }
    var userPrompt by rememberSaveable { mutableStateOf("") }
    var selectedProjectType by rememberSaveable { mutableStateOf(ForgeProjectType.ANDROID) }
    var selectedTransport by rememberSaveable { mutableStateOf(VerifyTransport.PASTED_LOG) }
    var pastedErrorLog by rememberSaveable { mutableStateOf("") }

    Column(modifier = modifier) {
        val isLocalOnly = gateState.activeProvider == ForgeProvider.LOCAL_ONLY
        Surface(
            color = if (isLocalOnly) {
                MaterialTheme.colorScheme.secondaryContainer
            } else {
                MaterialTheme.colorScheme.tertiaryContainer
            },
            contentColor = if (isLocalOnly) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onTertiaryContainer
            },
            tonalElevation = 2.dp,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("theforge_hybrid_warning_banner"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = if (isLocalOnly) Icons.Filled.Lock else Icons.Filled.Warning,
                    contentDescription = if (isLocalOnly) "Local-only mode" else "Hybrid mode warning",
                    modifier = Modifier.size(20.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isLocalOnly) {
                            "LOCAL-ONLY MODE • AIR-GAPPED (LOCAL_ONLY)"
                        } else {
                            "HYBRID MODE • NOT AIR-GAPPED (${gateState.activeProvider.name})"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = if (isLocalOnly) {
                            "On-device models & compiler only · Cloud sockets blocked"
                        } else {
                            "Keys: AI Studio ${if (gateState.hasAiStudioKey) "SET" else "NONE"} • OpenRouter ${if (gateState.hasOpenRouterKey) "SET" else "NONE"}"
                        },
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                Button(
                    onClick = onDisableAndPurge,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("theforge_disable_purge_button"),
                ) {
                    Text(
                        text = "Disable & Purge Keys",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .testTag("theforge_dashboard_list"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (progress != null && progress.isRunning) {
                item(key = "live_progress") {
                    LiveProgressCard(
                        progress = progress,
                        onCancel = onCancelBuild,
                    )
                }
            }

            if (toolchainStatus != null || hasOrchestrator) {
                item(key = "toolchain_and_orchestrator") {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "On-Device Compiler & Multi-Agent Engine",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            val isDownloading = downloadWorkInfo?.state == WorkInfo.State.RUNNING ||
                                downloadWorkInfo?.state == WorkInfo.State.ENQUEUED
                            val dlPercent = downloadWorkInfo?.progress?.getInt("percent", 0) ?: 0
                            val dlArtifact = downloadWorkInfo?.progress?.getString("artifactId").orEmpty()
                            val needsDexOnly = toolchainStatus != null &&
                                !toolchainStatus.allArtifactsReady &&
                                toolchainStatus.missingArtifacts.any { it.endsWith(":dex") }

                            toolchainStatus?.let { ts ->
                                val summary = buildString {
                                    append("ABI arm64: ${if (ts.nativeAbiSupported) "OK" else "UNSUPPORTED"}")
                                    append(" · Binaries: ${if (ts.nativeBinariesPresent) "READY" else "MISSING"}")
                                    append(
                                        " · Artifacts: " + when {
                                            ts.allArtifactsReady -> "READY"
                                            ts.jarsDownloaded -> "DEX OPTIMIZATION NEEDED"
                                            else -> "${ts.missingArtifacts.size} missing"
                                        },
                                    )
                                }
                                Text(
                                    text = summary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = "Free disk: ${ts.freeDiskBytes / (1024L * 1024L)} MB · RAM: ${ts.totalRamMb} MB",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (isDownloading) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    LinearProgressIndicator(
                                        progress = { (dlPercent / 100f).coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Text(
                                        text = if (dlArtifact.isNotBlank()) {
                                            "Downloading $dlArtifact ($dlPercent%)..."
                                        } else {
                                            "Downloading toolchain ($dlPercent%)..."
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            if (isOptimizingDex || !optimizeDexStatus.isNullOrBlank()) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (isOptimizingDex) {
                                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                    }
                                    optimizeDexStatus?.let { status ->
                                        Text(
                                            text = status,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (toolchainStatus != null && !toolchainStatus.allArtifactsReady) {
                                    if (isDownloading) {
                                        OutlinedButton(
                                            onClick = onCancelToolchainDownload,
                                            modifier = Modifier.testTag("theforge_cancel_toolchain_download"),
                                        ) {
                                            Text("Cancel Download")
                                        }
                                    } else {
                                        OutlinedButton(onClick = onDownloadToolchain) {
                                            Text("Download Toolchain")
                                        }
                                    }
                                    if (needsDexOnly && !isOptimizingDex) {
                                        Button(
                                            onClick = onOptimizeCompilerDex,
                                            modifier = Modifier.testTag("theforge_optimize_compiler_dex"),
                                        ) {
                                            Text("Optimize Compiler (:compiler)")
                                        }
                                    }
                                    OutlinedButton(onClick = onImportOfflineToolchain) {
                                        Text("Import Offline .zip")
                                    }
                                }
                                OutlinedButton(
                                    onClick = onOpenByoSandbox,
                                    modifier = Modifier.testTag("theforge_open_byo_sandbox_button"),
                                ) {
                                    Icon(Icons.Filled.Cloud, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("BYO Sandbox")
                                }
                                if (hasOrchestrator) {
                                    Button(
                                        onClick = {
                                            onOpenExecutionSheet(projectName, userPrompt, selectedTransport)
                                        },
                                        modifier = Modifier.testTag("theforge_launch_execution_sheet_button"),
                                    ) {
                                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Launch Multi-Agent Execution")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "new_project_builder") {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Build,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = "New Project Builder",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }

                        OutlinedTextField(
                            value = projectName,
                            onValueChange = { projectName = it },
                            label = { Text("Project Name") },
                            placeholder = { Text("e.g. OfflineNotesApp") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("theforge_project_name_input"),
                        )

                        OutlinedTextField(
                            value = userPrompt,
                            onValueChange = { userPrompt = it },
                            label = { Text("Project Specification Prompt") },
                            placeholder = { Text("Describe features, architecture, and endpoints...") },
                            minLines = 3,
                            maxLines = 6,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("theforge_prompt_input"),
                        )

                        Text(
                            text = "Project Type",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ForgeProjectType.entries.forEach { type ->
                                FilterChip(
                                    selected = selectedProjectType == type,
                                    onClick = { selectedProjectType = type },
                                    label = { Text(type.name) },
                                    modifier = Modifier.testTag("theforge_type_${type.name.lowercase()}"),
                                )
                            }
                        }

                        Text(
                            text = "Verify & Patch Transport",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            VerifyTransport.entries.forEach { transport ->
                                FilterChip(
                                    selected = selectedTransport == transport,
                                    onClick = { selectedTransport = transport },
                                    label = { Text(transport.name) },
                                    modifier = Modifier.testTag("theforge_transport_${transport.name.lowercase()}"),
                                )
                            }
                        }

                        if (selectedTransport == VerifyTransport.PASTED_LOG) {
                            OutlinedTextField(
                                value = pastedErrorLog,
                                onValueChange = { pastedErrorLog = it },
                                label = { Text("Optional Compiler Log (for Verify & Patch)") },
                                placeholder = { Text("Leave blank if initial build, or paste compiler errors...") },
                                minLines = 2,
                                maxLines = 5,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("theforge_pasted_log_input"),
                            )
                        }

                        val canStart = userPrompt.isNotBlank() && progress?.isRunning != true
                        Button(
                            onClick = {
                                onStartBuild(
                                    projectName,
                                    userPrompt,
                                    selectedProjectType,
                                    selectedTransport,
                                    if (selectedTransport == VerifyTransport.PASTED_LOG) pastedErrorLog else null,
                                )
                            },
                            enabled = canStart,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("theforge_start_build_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Start Build")
                        }
                    }
                }
            }

            item(key = "workspaces_header") {
                Text(
                    text = "WORKSPACES (${workspaces.size})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            if (workspaces.isEmpty()) {
                item(key = "workspaces_empty") {
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "No generated workspaces yet. Configure a project above and tap Start Build.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            } else {
                items(workspaces, key = { it.workspaceId }) { workspace ->
                    WorkspaceCard(
                        workspace = workspace,
                        isPushing = pushingWorkspaceId == workspace.workspaceId,
                        onPushClick = if (onRequestPushWorkspace != null && workspace.generatedFiles.isNotEmpty()) {
                            { onRequestPushWorkspace(workspace) }
                        } else {
                            null
                        },
                        onDeleteClick = { onRequestDeleteWorkspace(workspace) },
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveProgressCard(
    progress: ForgeRunProgress,
    onCancel: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("theforge_live_progress_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Phase: ${progress.phase}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Abort")
                }
            }

            if (!progress.currentFile.isNullOrBlank()) {
                Text(
                    text = "File: ${progress.currentFile}",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (progress.totalFiles > 0) {
                val fraction = (progress.completedFiles.toFloat() / progress.totalFiles.toFloat())
                    .coerceIn(0f, 1f)
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "${progress.completedFiles} / ${progress.totalFiles} files",
                    style = MaterialTheme.typography.labelSmall,
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            if (!progress.lastError.isNullOrBlank()) {
                Text(
                    text = "Note: ${progress.lastError}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun WorkspaceCard(
    workspace: WorkspaceMeta,
    isPushing: Boolean = false,
    onPushClick: (() -> Unit)? = null,
    onDeleteClick: () -> Unit,
) {
    val badgeBg = when (workspace.status) {
        WorkspaceStatus.COMPLETED -> MaterialTheme.colorScheme.primaryContainer
        WorkspaceStatus.FAILED, WorkspaceStatus.ABORTED -> MaterialTheme.colorScheme.errorContainer
        else -> MaterialTheme.colorScheme.secondaryContainer
    }
    val badgeFg = when (workspace.status) {
        WorkspaceStatus.COMPLETED -> MaterialTheme.colorScheme.onPrimaryContainer
        WorkspaceStatus.FAILED, WorkspaceStatus.ABORTED -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.onSecondaryContainer
    }

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("theforge_workspace_card_${workspace.workspaceId}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = workspace.projectName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = badgeBg,
                        contentColor = badgeFg,
                    ) {
                        Text(
                            text = workspace.status.name,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                Text(
                    text = "${workspace.generatedFiles.size} files • ${workspace.activeProvider.name} (${workspace.activeModelId})",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "Compile attempts: ${workspace.compileAttempts} • Patch rounds: ${workspace.patchAttempts}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!workspace.lastErrorSummary.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = workspace.lastErrorSummary,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (onPushClick != null) {
                IconButton(
                    onClick = onPushClick,
                    enabled = !isPushing,
                    modifier = Modifier.testTag("theforge_push_${workspace.workspaceId}"),
                ) {
                    if (isPushing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.CloudUpload,
                            contentDescription = "Push ${workspace.projectName} to GitHub",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            IconButton(
                onClick = onDeleteClick,
                modifier = Modifier.testTag("theforge_delete_${workspace.workspaceId}"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = "Delete workspace ${workspace.projectName}",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ManageForgeKeysDialog(
    gateState: ForgeGateState,
    onDismiss: () -> Unit,
    onSaveKeys: (
        activeProvider: ForgeProvider,
        aiStudioKey: String,
        openRouterKey: String,
    ) -> Unit,
) {
    var selectedProvider by remember { mutableStateOf(gateState.activeProvider) }
    var aiStudioKey by remember { mutableStateOf("") }
    var openRouterKey by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("The Forge BYOK Keys") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Select active provider and optionally update encrypted API keys.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(ForgeProvider.AI_STUDIO, ForgeProvider.OPENROUTER).forEach { provider ->
                        FilterChip(
                            selected = selectedProvider == provider,
                            onClick = { selectedProvider = provider },
                            label = {
                                Text(
                                    if (provider == ForgeProvider.AI_STUDIO) "AI Studio" else "OpenRouter",
                                )
                            },
                        )
                    }
                }
                OutlinedTextField(
                    value = aiStudioKey,
                    onValueChange = { aiStudioKey = it },
                    label = {
                        Text(
                            if (gateState.hasAiStudioKey) {
                                "AI Studio Key (currently set)"
                            } else {
                                "AI Studio Key"
                            },
                        )
                    },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = openRouterKey,
                    onValueChange = { openRouterKey = it },
                    label = {
                        Text(
                            if (gateState.hasOpenRouterKey) {
                                "OpenRouter Key (currently set)"
                            } else {
                                "OpenRouter Key"
                            },
                        )
                    },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSaveKeys(selectedProvider, aiStudioKey, openRouterKey) },
                modifier = Modifier.testTag("theforge_save_keys_button"),
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}
