package com.example

import android.Manifest
import android.content.ComponentCallbacks2
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.NavType
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.core.security.ApiProfile
import com.example.core.security.ProviderPreset
import com.example.core.server.LocalApiService
import com.example.data.local.entity.PersonaEntity
import com.example.ui.audit.ForgeGateApprovalDialog
import com.example.ui.audit.GovernanceAuditScreen
import com.example.ui.chat.ChatScreen
import com.example.ui.chat.TelemetryPillsRow
import com.example.ui.modelmanager.AddCustomModelDialog
import com.example.ui.modelmanager.ForgePalViewModel
import com.example.ui.modelmanager.ModelFilter
import com.example.ui.modelmanager.ModelManagerScreen
import com.chumpautomation.forgepal.theforge.TheForgeModule
import com.chumpautomation.forgepal.theforge.faq.ForgeFaqEntryPoint
import com.chumpautomation.forgepal.theforge.faq.ForgeFaqParser
import com.chumpautomation.forgepal.theforge.faq.ForgeFaqScreen
import com.chumpautomation.forgepal.theforge.sandbox.ByoSandboxSetupDialog
import com.chumpautomation.forgepal.theforge.ui.TheForgeEntryPoint
import com.chumpautomation.forgepal.theforge.ui.TheForgeScreen
import com.example.ui.navigation.ForgePalRoute
import com.example.ui.navigation.ForgePalTopLevelTab
import com.example.ui.navigation.ROUTE_FORGE_FAQ
import com.example.ui.navigation.ROUTE_THE_FORGE
import com.example.ui.personas.AddPersonaDialog
import com.example.ui.personas.PersonasScreen
import com.example.ui.providers.ApiProfileEditorDialog
import com.example.ui.providers.ProvidersSettingsScreen
import com.example.ui.settings.SettingsHubScreen
import com.example.ui.theme.ForgePalTheme
import com.example.ui.voiceapi.VoiceAndApiScreen

class MainActivity : FragmentActivity() {
    private var attachedViewModel: ForgePalViewModel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val container = (application as ForgePalApp).container
        val prefillPrompt = intent?.getStringExtra(com.example.ui.everyday.ShareQuickActionActivity.EXTRA_PREFILL_PROMPT)
        val preferredPersonaId = intent?.getStringExtra(com.example.ui.everyday.ShareQuickActionActivity.EXTRA_PREFERRED_PERSONA_ID)

        setContent {
            var isDarkTheme by rememberSaveable { mutableStateOf(true) }
            ForgePalTheme(darkTheme = isDarkTheme) {
                val viewModel: ForgePalViewModel = viewModel(
                    factory = ForgePalViewModel.Factory(container),
                )
                attachedViewModel = viewModel
                ForgePalRoot(
                    viewModel = viewModel,
                    theForgeProvider = { container.theForge },
                    isDarkTheme = isDarkTheme,
                    onToggleTheme = { isDarkTheme = !isDarkTheme },
                    container = container,
                    initialPrefillPrompt = prefillPrompt,
                    initialPreferredPersonaId = preferredPersonaId,
                )
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val isCritical = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        val isRealPressure = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            isCritical ||
            level == ComponentCallbacks2.TRIM_MEMORY_MODERATE
        if (isRealPressure) {
            attachedViewModel?.onLowMemoryTrim(isCritical = isCritical)
        }
    }

    override fun onDestroy() {
        val app = application as? ForgePalApp
        app?.container?.providerRouter?.abortAll()
        app?.container?.voiceSessionManager?.stopSession()
        app?.container?.teardownTheForgeIfInitialized()
        attachedViewModel = null
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ForgePalRoot(
    viewModel: ForgePalViewModel,
    theForgeProvider: () -> TheForgeModule,
    isDarkTheme: Boolean,
    onToggleTheme: () -> Unit,
    container: AppContainer,
    initialPrefillPrompt: String? = null,
    initialPreferredPersonaId: String? = null,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val chatState by viewModel.chatState.collectAsStateWithLifecycle()
    val exportPreviewJson by viewModel.exportPreviewJson.collectAsStateWithLifecycle()
    val gitHubConfig by viewModel.gitHubConfig.collectAsStateWithLifecycle()
    val gitHubLastResult by viewModel.gitHubLastResult.collectAsStateWithLifecycle()
    val gitHubBusy by viewModel.gitHubBusy.collectAsStateWithLifecycle()
    val workspaceFileCount by viewModel.workspaceFileCount.collectAsStateWithLifecycle()
    val gitHubPushSources by viewModel.gitHubPushSources.collectAsStateWithLifecycle()
    val quickNotes by (viewModel.quickNotesFlow ?: kotlinx.coroutines.flow.flowOf(emptyList()))
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val allToolBindings by (viewModel.allToolBindingsFlow ?: kotlinx.coroutines.flow.flowOf(emptyList()))
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    var experienceMode by remember {
        mutableStateOf(
            if (container.experienceMode == "BUILDER_PRO") {
                com.example.ui.everyday.AppExperienceMode.BUILDER_PRO
            } else {
                com.example.ui.everyday.AppExperienceMode.EVERYDAY
            },
        )
    }
    var pendingPrefillPrompt by remember { mutableStateOf(initialPrefillPrompt) }
    var knowledgePersona by remember { mutableStateOf<PersonaEntity?>(null) }
    var showStarterOnboarding by remember {
        mutableStateOf(
            !"robolectric".equals(Build.FINGERPRINT, ignoreCase = true) &&
                !container.starterOnboardingDismissed,
        )
    }
    LaunchedEffect(initialPreferredPersonaId, uiState.personas) {
        if (!initialPreferredPersonaId.isNullOrBlank()) {
            uiState.personas.firstOrNull { it.id == initialPreferredPersonaId }?.let {
                viewModel.selectChatPersona(it)
            }
        }
    }

    val pdfMultiPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        val persona = knowledgePersona ?: return@rememberLauncherForActivityResult
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        uris.forEach { uri ->
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            val displayName = runCatching {
                context.contentResolver.query(
                    uri,
                    arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Guide.pdf"
            com.example.core.knowledge.PdfIngestionWorker.enqueuePdfImport(
                context = context,
                personaId = persona.id,
                pdfUri = uri,
                displayName = displayName,
            )
        }
        viewModel.notifyMessage("Queued ${uris.size} PDF(s) for offline indexing.")
    }

    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination

    val activeTopLevelTab = ForgePalTopLevelTab.entries.firstOrNull { tab ->
        currentDestination?.hasRoute(tab.route::class) == true
    }
    val isProvidersRoute = currentDestination?.hasRoute(ForgePalRoute.Providers::class) == true
    val isVoiceApiRoute = currentDestination?.hasRoute(ForgePalRoute.VoiceApi::class) == true
    val isAuditRoute = currentDestination?.hasRoute(ForgePalRoute.Audit::class) == true
    val isToolBindingsRoute = currentDestination?.hasRoute(ForgePalRoute.ToolBindings::class) == true
    val isTheForgeRoute = currentDestination?.route == ROUTE_THE_FORGE
    val isForgeFaqRoute = currentDestination?.route?.startsWith(ROUTE_FORGE_FAQ) == true
    val isSubRoute = isProvidersRoute || isVoiceApiRoute || isAuditRoute || isToolBindingsRoute || isTheForgeRoute || isForgeFaqRoute
    val currentTopTab = activeTopLevelTab ?: ForgePalTopLevelTab.CHAT

    var showByoSandboxDialog by remember { mutableStateOf(false) }

    fun navigateTopLevel(tab: ForgePalTopLevelTab) {
        navController.navigate(tab.route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    var showAddPersonaDialog by remember { mutableStateOf(false) }
    var editingPersona by remember { mutableStateOf<PersonaEntity?>(null) }
    var showProfileEditor by remember { mutableStateOf(false) }
    var editingProfile by remember { mutableStateOf<ApiProfile?>(null) }
    var editorPreset by remember { mutableStateOf<ProviderPreset?>(null) }

    var pendingDownloadAfterPermission by remember { mutableStateOf<com.example.data.local.entity.ModelEntity?>(null) }
    var pendingVoicePackAfterPermission by remember { mutableStateOf<com.example.core.voice.VoicePackSpec?>(null) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val pending = pendingDownloadAfterPermission
        val pendingVoice = pendingVoicePackAfterPermission
        pendingDownloadAfterPermission = null
        pendingVoicePackAfterPermission = null
        if (pending != null) {
            if (!granted) {
                viewModel.notifyMessage("Notifications denied — downloading in background without alert.")
            }
            viewModel.startDownload(pending)
        } else if (pendingVoice != null) {
            if (!granted) {
                viewModel.notifyMessage("Notifications denied — downloading voice pack in background without alert.")
            }
            viewModel.startVoicePackDownload(pendingVoice)
        }
    }

    val recordAudioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            viewModel.startVoiceSession()
        } else {
            viewModel.notifyMessage("Microphone permission is required for hands-free voice.")
        }
    }

    val exportJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            runCatching {
                val json = viewModel.buildPersonasExportJson()
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(json.toByteArray(Charsets.UTF_8))
                }
                viewModel.notifyMessage("Exported personas & tool rules JSON.")
            }.onFailure {
                viewModel.showExportPreview()
                viewModel.notifyMessage("File write failed; opened copyable JSON preview.")
            }
        }
    }

    val importJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            runCatching {
                val text = context.contentResolver.openInputStream(uri)?.use { inp ->
                    inp.bufferedReader(Charsets.UTF_8).readText()
                }.orEmpty()
                viewModel.importPersonasJson(text)
            }.onFailure {
                viewModel.notifyMessage("Unable to read selected JSON file.")
            }
        }
    }

    val crashReports by com.example.core.diagnostics.CrashReporter.reports.collectAsStateWithLifecycle()
    val unseenCrash by com.example.core.diagnostics.CrashReporter.unseenCrashBanner.collectAsStateWithLifecycle()
    var showCrashDialog by remember { mutableStateOf(false) }
    var crashDialogInitialTab by remember { mutableIntStateOf(0) }
    var pendingExportReportText by remember { mutableStateOf("") }

    val exportReportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        val payload = pendingExportReportText
        pendingExportReportText = ""
        if (uri != null && payload.isNotBlank()) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(payload.toByteArray(Charsets.UTF_8))
                }
                viewModel.notifyMessage("Saved crash/diagnostic report.")
            }.onFailure {
                viewModel.notifyMessage("Unable to save report file.")
            }
        }
    }

    val biometricAvailable = remember(context) {
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        BiometricManager.from(context).canAuthenticate(authenticators) == BiometricManager.BIOMETRIC_SUCCESS
    }

    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 840.dp
        val showTopTelemetryPills = maxWidth >= 420.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets.safeDrawing,
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                if (!isTheForgeRoute && !isForgeFaqRoute) {
                    TopAppBar(
                    navigationIcon = {
                        if (isSubRoute) {
                            IconButton(
                                onClick = { navController.navigateUp() },
                                modifier = Modifier.testTag("nav_back_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                )
                            }
                        }
                    },
                    title = {
                        val titleText = when {
                            isProvidersRoute -> stringResource(R.string.title_providers)
                            isVoiceApiRoute -> stringResource(R.string.title_voice_api)
                            isAuditRoute -> stringResource(R.string.nav_audit)
                            else -> when (currentTopTab) {
                                ForgePalTopLevelTab.CHAT -> stringResource(R.string.app_name)
                                ForgePalTopLevelTab.MODELS -> stringResource(R.string.title_model_manager)
                                ForgePalTopLevelTab.PERSONAS -> stringResource(R.string.nav_personas)
                                ForgePalTopLevelTab.SETTINGS -> stringResource(R.string.title_settings)
                            }
                        }
                        val subtitleText = when {
                            isProvidersRoute -> stringResource(R.string.subtitle_providers)
                            isVoiceApiRoute -> stringResource(R.string.subtitle_voice_api)
                            isAuditRoute -> "Tamper-evident SHA-256 audit chain"
                            else -> when (currentTopTab) {
                                ForgePalTopLevelTab.CHAT -> null
                                ForgePalTopLevelTab.MODELS -> stringResource(R.string.subtitle_model_manager)
                                ForgePalTopLevelTab.PERSONAS -> "Portable profiles & tool permissions"
                                ForgePalTopLevelTab.SETTINGS -> stringResource(R.string.subtitle_settings)
                            }
                        }
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (!isSubRoute) {
                                    Surface(
                                        modifier = Modifier.size(8.dp),
                                        shape = CircleShape,
                                        color = ForgePalTheme.semanticColors.optimal,
                                    ) {}
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text(
                                    text = titleText,
                                    style = MaterialTheme.typography.headlineSmall,
                                )
                            }
                            if (!subtitleText.isNullOrBlank()) {
                                Text(
                                    text = subtitleText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    actions = {
                        if (isProvidersRoute) {
                            FilledTonalButton(
                                onClick = {
                                    editingProfile = null
                                    editorPreset = ProviderPreset.OPENROUTER
                                    viewModel.clearProfileDialogError()
                                    showProfileEditor = true
                                },
                                modifier = Modifier
                                    .padding(end = 8.dp)
                                    .heightIn(min = 48.dp)
                                    .testTag("add_api_profile_fab"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Add,
                                    contentDescription = "Add API profile",
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("Add Key", maxLines = 1, softWrap = false)
                            }
                        }
                        if (!isSubRoute && currentTopTab == ForgePalTopLevelTab.CHAT && showTopTelemetryPills) {
                            TelemetryPillsRow(
                                tokensPerSecond = chatState.lastTokensPerSecond,
                                hardwareProfile = uiState.hardwareProfile,
                                modifier = Modifier.padding(end = 2.dp),
                            )
                        }
                        if (!isSubRoute) {
                            IconButton(
                                onClick = {
                                    com.example.core.diagnostics.CrashReporter.refreshReports()
                                    crashDialogInitialTab = if (crashReports.isNotEmpty()) 0 else 1
                                    showCrashDialog = true
                                },
                                modifier = Modifier.testTag("open_crash_reports_button"),
                            ) {
                                Box {
                                    Icon(
                                        imageVector = Icons.Filled.BugReport,
                                        contentDescription = "Crash & diagnostic reports",
                                        tint = if (crashReports.isNotEmpty()) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                    if (unseenCrash != null) {
                                        Surface(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .align(Alignment.TopEnd),
                                            shape = CircleShape,
                                            color = MaterialTheme.colorScheme.error,
                                        ) {}
                                    }
                                }
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        titleContentColor = MaterialTheme.colorScheme.onBackground,
                    ),
                    )
                }
            },
            bottomBar = {
                if (!useRail && !isSubRoute) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        ForgePalTopLevelTab.entries.forEach { tab ->
                            val selected = currentTopTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTopLevel(tab) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes),
                                    )
                                },
                                label = {
                                    Text(
                                        text = stringResource(tab.labelRes),
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                    )
                                },
                                modifier = Modifier.testTag(tab.testTag),
                            )
                        }
                    }
                }
            },
            floatingActionButton = {
                when {
                    !isSubRoute && currentTopTab == ForgePalTopLevelTab.MODELS -> {
                        ExtendedFloatingActionButton(
                            onClick = viewModel::openAddCustomDialog,
                            icon = { Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.cd_add_custom_model)) },
                            text = { Text(stringResource(R.string.action_add_gguf)) },
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.testTag("add_custom_gguf_fab"),
                        )
                    }

                    !isSubRoute && currentTopTab == ForgePalTopLevelTab.PERSONAS -> {
                        ExtendedFloatingActionButton(
                            onClick = {
                                editingPersona = null
                                showAddPersonaDialog = true
                            },
                            icon = { Icon(Icons.Filled.Add, contentDescription = "Add persona") },
                            text = { Text("New Persona") },
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.testTag("add_persona_fab"),
                        )
                    }

                    else -> Unit
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .imePadding(),
            ) {
                if (useRail && !isSubRoute) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        ForgePalTopLevelTab.entries.forEach { tab ->
                            val selected = currentTopTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTopLevel(tab) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes),
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                modifier = Modifier.testTag(tab.testTag),
                            )
                        }
                    }
                }

                Column(modifier = Modifier.weight(1f).fillMaxSize()) {
                    unseenCrash?.let { detected ->
                        com.example.ui.diagnostics.CrashDetectedBanner(
                            report = detected,
                            onViewReport = {
                                crashDialogInitialTab = 0
                                showCrashDialog = true
                            },
                            onDismiss = {
                                com.example.core.diagnostics.CrashReporter.dismissCrashBanner()
                            },
                        )
                    }

                    NavHost(
                        navController = navController,
                        startDestination = ForgePalRoute.Chat,
                        enterTransition = { fadeIn(animationSpec = tween(160)) },
                        exitTransition = { fadeOut(animationSpec = tween(160)) },
                        modifier = Modifier.weight(1f).fillMaxSize(),
                    ) {
                        composable<ForgePalRoute.Chat> {
                            ChatScreen(
                                chatState = chatState,
                                hardwareProfile = uiState.hardwareProfile,
                                personas = uiState.personas,
                                models = uiState.allModels,
                                apiProfiles = uiState.apiProfiles,
                                activeApiProfileId = uiState.activeApiProfileId,
                                onSelectPersona = viewModel::selectChatPersona,
                                onSelectLocalModel = viewModel::selectChatLocalModel,
                                onSelectCloudProfile = viewModel::selectChatCloudProfile,
                                onSetGovernanceMode = viewModel::setActivePersonaGovernance,
                                onToggleCloudEscalate = viewModel::toggleChatCloudEscalate,
                                onToggleTools = viewModel::toggleChatTools,
                                onSendMessage = viewModel::sendChatMessage,
                                onAbortStreaming = viewModel::abortChatStreaming,
                                onRetryLast = viewModel::retryLastChatMessage,
                                onNewChat = viewModel::startNewChatSession,
                                onOpenProviders = {
                                    navController.navigate(ForgePalRoute.Providers) {
                                        launchSingleTop = true
                                    }
                                },
                                onOpenModels = { navigateTopLevel(ForgePalTopLevelTab.MODELS) },
                                onSwitchCloudEscalate = viewModel::escalateCloudAndRetry,
                                isLocalNativeAvailable = uiState.isLocalNativeAvailable,
                                onNotify = viewModel::notifyMessage,
                                experienceMode = experienceMode,
                                recentQuickNotes = quickNotes,
                                onSwitchExperienceMode = { mode ->
                                    experienceMode = mode
                                    container.experienceMode = mode.name
                                },
                                onOpenTheForge = {
                                    navController.navigate(ROUTE_THE_FORGE) { launchSingleTop = true }
                                },
                                onCancelOutsideFetch = viewModel::cancelOutsideFetch,
                                onConfirmToolAction = viewModel::confirmPendingToolAction,
                                onCancelToolAction = viewModel::dismissPendingToolAction,
                                onQuickTuneChange = viewModel::schedulePersonaTone,
                                onQuickTuneCommit = viewModel::flushPersonaTone,
                                prefillPrompt = pendingPrefillPrompt,
                                onPrefillConsumed = { pendingPrefillPrompt = null },
                            )
                        }

                        composable<ForgePalRoute.Models> {
                            ModelManagerScreen(
                                uiState = uiState,
                                onRefreshTelemetry = viewModel::refreshTelemetry,
                                onSearchQueryChange = viewModel::updateSearchQuery,
                                onSelectFilter = viewModel::selectFilter,
                                onStartDownload = { model ->
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                        ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.POST_NOTIFICATIONS,
                                        ) != PackageManager.PERMISSION_GRANTED
                                    ) {
                                        pendingDownloadAfterPermission = model
                                        val launched = runCatching {
                                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                            true
                                        }.getOrDefault(false)
                                        if (!launched) {
                                            pendingDownloadAfterPermission = null
                                            viewModel.startDownload(model)
                                        }
                                    } else {
                                        viewModel.startDownload(model)
                                    }
                                },
                                onPauseDownload = viewModel::pauseDownload,
                                onCancelDownload = viewModel::cancelDownload,
                                onVerifyModel = viewModel::verifyModel,
                                onDeleteModelFile = viewModel::deleteModelFile,
                                onRemoveCustomModel = viewModel::removeCustomModel,
                                onClearAllStorage = viewModel::clearAllReadyFiles,
                                onRefreshAllUrls = viewModel::refreshAllModelUrls,
                                onRefreshModelUrl = viewModel::refreshSingleModelUrl,
                                onStartVoicePackDownload = { spec ->
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                        ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.POST_NOTIFICATIONS,
                                        ) != PackageManager.PERMISSION_GRANTED
                                    ) {
                                        pendingVoicePackAfterPermission = spec
                                        val launched = runCatching {
                                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                            true
                                        }.getOrDefault(false)
                                        if (!launched) {
                                            pendingVoicePackAfterPermission = null
                                            viewModel.startVoicePackDownload(spec)
                                        }
                                    } else {
                                        viewModel.startVoicePackDownload(spec)
                                    }
                                },
                                onPauseVoicePackDownload = viewModel::pauseVoicePackDownload,
                                onCancelVoicePackDownload = viewModel::cancelVoicePackDownload,
                                onVerifyVoicePack = viewModel::verifyVoicePack,
                                onDeleteVoicePack = viewModel::deleteVoicePack,
                                onSelectActiveVoicePack = viewModel::selectActiveVoicePack,
                                onRefreshVoicePackUrl = viewModel::refreshVoicePackUrl,
                                onNotify = viewModel::notifyMessage,
                            )
                        }

                        composable<ForgePalRoute.Personas> {
                            PersonasScreen(
                                personas = uiState.personas,
                                models = uiState.allModels,
                                policyRules = uiState.policyRules,
                                onEditPersona = { persona ->
                                    editingPersona = persona
                                    showAddPersonaDialog = true
                                },
                                onDeletePersona = viewModel::deletePersona,
                                onUpdatePolicyRule = viewModel::updatePolicyRule,
                                onExportJson = { exportJsonLauncher.launch("forgepal-personas.json") },
                                onImportJsonFile = { importJsonLauncher.launch(arrayOf("application/json", "text/*")) },
                                onImportJsonText = viewModel::importPersonasJson,
                                exportPreviewJson = exportPreviewJson,
                                onClearExportPreview = viewModel::clearExportPreview,
                                onClonePersona = viewModel::clonePersona,
                                onOpenPersonaKnowledge = { persona -> knowledgePersona = persona },
                                onUpdatePersonaTone = viewModel::updatePersonaTone,
                                onTogglePersonaTool = viewModel::togglePersonaBoundTool,
                                activePersonaId = chatState.activePersonaId,
                                onUsePersona = { persona ->
                                    viewModel.selectChatPersona(persona)
                                    navigateTopLevel(ForgePalTopLevelTab.CHAT)
                                },
                            )
                        }

                        composable<ForgePalRoute.Settings> {
                            val activeProfile = uiState.apiProfiles.firstOrNull { it.id == uiState.activeApiProfileId }
                            val providerSummary = if (activeProfile != null) {
                                "${activeProfile.providerName} active · ${uiState.apiProfiles.size} profile(s)"
                            } else {
                                "No cloud keys configured · Local-only active"
                            }
                            val voiceSummary = if (uiState.serverState.isRunning) {
                                "Local API running on :${uiState.serverConfig.port} · Voice ${uiState.voiceState.state.name.lowercase()}"
                            } else {
                                "Voice ${uiState.voiceState.state.name.lowercase()} · Local API stopped"
                            }
                            val auditSummary = "${uiState.auditLogs.size} audit entries · Semantic judge ${if (uiState.gateConfig.semanticJudgeEnabled) "ON" else "OFF"}"
                            val theForge = remember { theForgeProvider() }
                            val forgeGateState by theForge.store.gateState.collectAsStateWithLifecycle()
                            val byoCfg by theForge.byoSandboxStore.config.collectAsStateWithLifecycle()
                            val byoSummary = when {
                                !byoCfg.isConfigured -> "Not configured · On-device only"
                                byoCfg.syncMetadata.matchesServer(byoCfg.serverUrl) ->
                                    "Connected: ${byoCfg.displayName.ifBlank { byoCfg.serverUrl }} · Synced ${byoCfg.syncMetadata.compilerVersion} (${byoCfg.syncMetadata.shortSha256})"
                                else -> "Connected: ${byoCfg.displayName.ifBlank { byoCfg.serverUrl }} · Not synced"
                            }
                            val forgeSummary = when {
                                !forgeGateState.isEnabled -> "Dormant · Air-gapped (0 sockets)"
                                forgeGateState.activeProvider == com.chumpautomation.forgepal.theforge.data.ForgeProvider.LOCAL_ONLY ->
                                    "LOCAL-ONLY MODE · Air-gapped"
                                else -> "HYBRID MODE ACTIVE · ${forgeGateState.activeProvider.name}"
                            }

                            SettingsHubScreen(
                                activeProviderSummary = providerSummary,
                                voiceApiSummary = voiceSummary,
                                governanceSummary = auditSummary,
                                crashReportCount = crashReports.size,
                                isDarkTheme = isDarkTheme,
                                isTheForgeEnabled = forgeGateState.isEnabled,
                                theForgeSummary = forgeSummary,
                                onToggleTheme = onToggleTheme,
                                onOpenProviders = {
                                    navController.navigate(ForgePalRoute.Providers) { launchSingleTop = true }
                                },
                                onOpenVoiceApi = {
                                    navController.navigate(ForgePalRoute.VoiceApi) { launchSingleTop = true }
                                },
                                onOpenAudit = {
                                    navController.navigate(ForgePalRoute.Audit) { launchSingleTop = true }
                                },
                                onOpenTheForge = {
                                    navController.navigate(ROUTE_THE_FORGE) { launchSingleTop = true }
                                },
                                onToggleTheForge = { wantsEnable ->
                                    if (wantsEnable) {
                                        navController.navigate(ROUTE_THE_FORGE) { launchSingleTop = true }
                                    } else {
                                        theForge.store.disableAndPurgeKeys()
                                        viewModel.notifyMessage("The Forge disabled and keys purged.")
                                    }
                                },
                                onOpenDiagnostics = {
                                    com.example.core.diagnostics.CrashReporter.refreshReports()
                                    crashDialogInitialTab = if (crashReports.isNotEmpty()) 0 else 1
                                    showCrashDialog = true
                                },
                                onOpenForgeFaq = {
                                    navController.navigate(ForgeFaqEntryPoint.routeFor(null)) { launchSingleTop = true }
                                },
                                byoSandboxSummary = byoSummary,
                                onOpenByoSandbox = { showByoSandboxDialog = true },
                                isEverydayMode = experienceMode == com.example.ui.everyday.AppExperienceMode.EVERYDAY,
                                onToggleEverydayMode = { everyday ->
                                    val next = if (everyday) {
                                        com.example.ui.everyday.AppExperienceMode.EVERYDAY
                                    } else {
                                        com.example.ui.everyday.AppExperienceMode.BUILDER_PRO
                                    }
                                    experienceMode = next
                                    container.experienceMode = next.name
                                },
                                onOpenToolBindings = {
                                    navController.navigate(ForgePalRoute.ToolBindings) { launchSingleTop = true }
                                },
                            )
                        }

                        composable<ForgePalRoute.Providers> {
                            ProvidersSettingsScreen(
                                profiles = uiState.apiProfiles,
                                activeProfileId = uiState.activeApiProfileId,
                                spendCapUsd = uiState.spendCapUsd,
                                totalSessionSpendUsd = uiState.totalSessionSpendUsd,
                                testResults = uiState.connectivityResults,
                                testingProfileId = uiState.testingProfileId,
                                onSelectPreset = { preset ->
                                    editingProfile = null
                                    editorPreset = preset
                                    viewModel.clearProfileDialogError()
                                    showProfileEditor = true
                                },
                                onAddBlankProfile = {
                                    editingProfile = null
                                    editorPreset = null
                                    viewModel.clearProfileDialogError()
                                    showProfileEditor = true
                                },
                                onEditProfile = { profile ->
                                    editingProfile = profile
                                    editorPreset = null
                                    viewModel.clearProfileDialogError()
                                    showProfileEditor = true
                                },
                                onSetActiveProfile = viewModel::setActiveApiProfile,
                                onDeleteProfile = viewModel::deleteApiProfile,
                                onTestProfile = viewModel::testApiProfile,
                                onUpdateSpendCap = viewModel::updateSpendCapUsd,
                                onResetSpend = viewModel::resetTrackedSpend,
                                gitHubConfig = gitHubConfig,
                                workspaceFileCount = workspaceFileCount,
                                pushSources = gitHubPushSources,
                                gitHubLastResult = gitHubLastResult,
                                isGitHubBusy = gitHubBusy,
                                onSaveGitHubConfig = viewModel::saveGitHubConfig,
                                onTestGitHubAccess = { ownerRepo, branch, subdir, token ->
                                    viewModel.testGitHubAccess(
                                        ownerRepo = ownerRepo,
                                        branch = branch,
                                        subdir = subdir,
                                        token = token,
                                    )
                                },
                                onPushWorkspaceToGitHub = { ownerRepo, branch, subdir, token, commitMessage, includePersonaBundle, sourceId ->
                                    viewModel.pushWorkspaceToGitHub(
                                        commitMessage = commitMessage,
                                        includePersonaBundle = includePersonaBundle,
                                        ownerRepo = ownerRepo,
                                        branch = branch,
                                        subdir = subdir,
                                        token = token,
                                        sourceId = sourceId,
                                    )
                                },
                                onClearGitHubToken = viewModel::clearGitHubToken,
                                onRefreshGitHubSources = viewModel::refreshWorkspaceFileCount,
                            )
                        }

                        composable<ForgePalRoute.VoiceApi> {
                            VoiceAndApiScreen(
                                voiceState = uiState.voiceState,
                                serverConfig = uiState.serverConfig,
                                serverState = uiState.serverState,
                                onStartVoice = {
                                    if (ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.RECORD_AUDIO,
                                        ) == PackageManager.PERMISSION_GRANTED
                                    ) {
                                        viewModel.startVoiceSession()
                                    } else {
                                        recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                },
                                onStopVoice = viewModel::stopVoiceSession,
                                onBargeIn = viewModel::triggerVoiceBargeIn,
                                onToggleBindLan = viewModel::toggleServerBindLan,
                                onUpdatePort = viewModel::updateServerPort,
                                onToggleAuth = viewModel::toggleServerAuth,
                                onRegenerateToken = viewModel::regenerateServerToken,
                                onToggleRouteToolsForgeGate = viewModel::toggleServerRouteToolsForgeGate,
                                onStartServer = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                        ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.POST_NOTIFICATIONS,
                                        ) != PackageManager.PERMISSION_GRANTED
                                    ) {
                                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                    LocalApiService.startService(context)
                                },
                                onStopServer = { LocalApiService.stopService(context) },
                                onNotify = viewModel::notifyMessage,
                                onOpenModels = {
                                    viewModel.selectFilter(ModelFilter.VOICE_PACKS)
                                    navigateTopLevel(ForgePalTopLevelTab.MODELS)
                                },
                            )
                        }

                        composable<ForgePalRoute.Audit> {
                            GovernanceAuditScreen(
                                logs = uiState.auditLogs,
                                policyRules = uiState.policyRules,
                                gateConfig = uiState.gateConfig,
                                report = uiState.chainReport,
                                isVerifying = uiState.isVerifyingChain,
                                onVerifyChain = viewModel::verifyAuditChain,
                                onUpdatePolicyRule = viewModel::updatePolicyRule,
                                onToggleSemanticJudge = viewModel::toggleSemanticJudge,
                                onSelectJudgeProvider = viewModel::selectJudgeProvider,
                            )
                        }

                        composable(TheForgeEntryPoint.ROUTE) {
                            val theForge = remember { theForgeProvider() }
                            TheForgeScreen(
                                store = theForge.store,
                                storage = theForge.storage,
                                engine = theForge.engine,
                                onNavigateBack = { navController.navigateUp() },
                                onPushWorkspaceToGitHub = { meta ->
                                    theForge.pushWorkspaceToGitHub(workspaceId = meta.workspaceId)
                                },
                                onOpenGitHubSettings = {
                                    navController.navigate(ForgePalRoute.Providers) {
                                        launchSingleTop = true
                                    }
                                },
                                orchestrator = theForge.orchestrator,
                                toolchainManager = theForge.toolchainManager,
                                compilerClient = theForge.compilerClient,
                                byoSandboxStore = theForge.byoSandboxStore,
                                byoSandboxClient = theForge.byoSandboxClient,
                                releaseKeystoreStore = theForge.releaseKeystoreStore,
                                zipExporter = theForge.zipExporter,
                                onOpenFaq = { sectionId ->
                                    navController.navigate(ForgeFaqEntryPoint.routeFor(sectionId)) {
                                        launchSingleTop = true
                                    }
                                },
                                onOpenByoSandbox = { showByoSandboxDialog = true },
                            )
                        }

                        composable(
                            route = "$ROUTE_FORGE_FAQ?${ForgeFaqEntryPoint.ARG_SECTION}={${ForgeFaqEntryPoint.ARG_SECTION}}",
                            arguments = listOf(
                                navArgument(ForgeFaqEntryPoint.ARG_SECTION) {
                                    type = NavType.StringType
                                    nullable = true
                                    defaultValue = null
                                },
                            ),
                        ) { entry ->
                            val sectionArg = entry.arguments?.getString(ForgeFaqEntryPoint.ARG_SECTION)
                            val faqSections = remember(context) {
                                runCatching {
                                    context.assets.open("faq_build_deploy.md")
                                        .bufferedReader(Charsets.UTF_8)
                                        .use { ForgeFaqParser.parse(it.readText()) }
                                }.getOrDefault(emptyList())
                            }
                            ForgeFaqScreen(
                                sections = faqSections,
                                initialSectionId = sectionArg,
                                onNavigateBack = { navController.navigateUp() },
                            )
                        }

                        composable<ForgePalRoute.ToolBindings> {
                            com.example.ui.everyday.ToolBindingsScreen(
                                customBindings = allToolBindings,
                                activePersonaId = chatState.activePersonaId ?: uiState.personas.firstOrNull()?.id.orEmpty().ifBlank { "persona-offline-general" },
                                isGlobalAirGapActive = container.isGlobalAirGapActive(),
                                onAddCustomBinding = viewModel::addCustomToolBinding,
                                onDeleteBinding = viewModel::deleteCustomToolBinding,
                                onNotify = viewModel::notifyMessage,
                            )
                        }
                    }
                }
            }
        }
    }

    uiState.pendingApproval?.let { pending ->
        val activity = context as? FragmentActivity
        val biometricCallback: (() -> Unit)? = if (biometricAvailable && activity != null) {
            {
                val executor = ContextCompat.getMainExecutor(activity)
                val prompt = BiometricPrompt(
                    activity,
                    executor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            viewModel.respondToApproval(pending.id, approved = true)
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                            viewModel.notifyMessage("Biometric verification canceled: $errString")
                        }
                    },
                )
                val info = BiometricPrompt.PromptInfo.Builder()
                    .setTitle("Confirm Tool Execution")
                    .setSubtitle("Approve ${pending.toolName}")
                    .setAllowedAuthenticators(
                        BiometricManager.Authenticators.BIOMETRIC_STRONG or
                            BiometricManager.Authenticators.DEVICE_CREDENTIAL,
                    )
                    .build()
                prompt.authenticate(info)
            }
        } else {
            null
        }
        ForgeGateApprovalDialog(
            request = pending,
            onApprove = { viewModel.respondToApproval(pending.id, approved = true) },
            onDeny = { viewModel.respondToApproval(pending.id, approved = false) },
            onBiometricApprove = biometricCallback,
        )
    }

    if (uiState.showAddCustomDialog) {
        AddCustomModelDialog(
            isSubmitting = uiState.isAddingCustom,
            errorMessage = uiState.addCustomError,
            onDismiss = viewModel::dismissAddCustomDialog,
            onSubmit = viewModel::submitCustomModel,
        )
    }

    if (showAddPersonaDialog) {
        AddPersonaDialog(
            models = uiState.allModels,
            initialPersona = editingPersona,
            onDismiss = {
                showAddPersonaDialog = false
                editingPersona = null
            },
            onSave = { id, name, prompt, provider, modelId, temp, ctx, gov, airGap ->
                viewModel.savePersona(
                    existingId = id,
                    name = name,
                    systemPrompt = prompt,
                    provider = provider,
                    modelId = modelId,
                    temperature = temp,
                    contextLength = ctx,
                    governanceMode = gov,
                    isAirGapped = airGap,
                )
            },
        )
    }

    if (showProfileEditor) {
        ApiProfileEditorDialog(
            initialProfile = editingProfile,
            preset = editorPreset,
            errorMessage = uiState.profileDialogError,
            onDismiss = {
                showProfileEditor = false
                viewModel.clearProfileDialogError()
            },
            onSave = { existingId, name, url, key, modelId, inPrice, outPrice ->
                viewModel.saveApiProfile(
                    existingId = existingId,
                    providerName = name,
                    baseUrl = url,
                    apiKey = key,
                    defaultModelId = modelId,
                    inputPricePer1MUsd = inPrice,
                    outputPricePer1MUsd = outPrice,
                    onSuccess = { showProfileEditor = false },
                )
            },
        )
    }

    if (showCrashDialog) {
        val liveDiagnosticText = remember(showCrashDialog, crashReports, uiState.allModels, uiState.hardwareProfile) {
            viewModel.buildLiveDiagnosticReport()
        }
        com.example.ui.diagnostics.CrashReportsDialog(
            reports = crashReports,
            liveDiagnosticText = liveDiagnosticText,
            initialTab = crashDialogInitialTab,
            onCopyText = { text ->
                val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("ForgePal Crash Report", text))
                viewModel.notifyMessage("Copied report to clipboard.")
            },
            onShareText = { title, text ->
                runCatching {
                    val shareIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(android.content.Intent.EXTRA_SUBJECT, title)
                        putExtra(android.content.Intent.EXTRA_TEXT, text)
                    }
                    context.startActivity(android.content.Intent.createChooser(shareIntent, "Share ForgePal Report"))
                }.onFailure {
                    viewModel.notifyMessage("Unable to open share sheet; use Copy instead.")
                }
            },
            onExportText = { fileName, text ->
                pendingExportReportText = text
                exportReportLauncher.launch(fileName)
            },
            onRefresh = { com.example.core.diagnostics.CrashReporter.refreshReports() },
            onDeleteReport = { id -> com.example.core.diagnostics.CrashReporter.deleteReport(id) },
            onClearAll = { com.example.core.diagnostics.CrashReporter.clearAllReports() },
            onDismiss = {
                showCrashDialog = false
                com.example.core.diagnostics.CrashReporter.dismissCrashBanner()
            },
        )
    }

    if (showByoSandboxDialog) {
        val theForge = remember { theForgeProvider() }
        val byoConfig by theForge.byoSandboxStore.config.collectAsStateWithLifecycle()
        ByoSandboxSetupDialog(
            initialConfig = byoConfig,
            onDismiss = { showByoSandboxDialog = false },
            onSave = { cfg ->
                theForge.byoSandboxStore.save(
                    serverUrl = cfg.serverUrl,
                    apiToken = cfg.apiToken,
                    displayName = cfg.displayName,
                    allowHttpOnLan = cfg.allowHttpOnLan,
                )
            },
            onClear = { theForge.byoSandboxStore.clear() },
            onTestConnection = { url, token, allowLan ->
                theForge.byoSandboxClient.checkHealth(url, token, allowLan)
            },
            onBootstrapToolchain = { url, token, allowLan, onState ->
                theForge.byoSandboxClient.bootstrapToolchain(url, token, allowLan, onState)
            },
            onOpenHostGuideFaq = {
                showByoSandboxDialog = false
                navController.navigate(ForgeFaqEntryPoint.routeFor("byo-cloud-sandbox")) {
                    launchSingleTop = true
                }
            },
        )
    }

    knowledgePersona?.let { kp ->
        val freshPersona = uiState.personas.firstOrNull { it.id == kp.id } ?: kp
        val docsFlow = remember(freshPersona.id) {
            viewModel.observeDocumentsForPersona(freshPersona.id) ?: kotlinx.coroutines.flow.flowOf(emptyList())
        }
        val docs by docsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
        com.example.ui.everyday.PersonaKnowledgeSheet(
            persona = freshPersona,
            documents = docs,
            isGlobalAirGapActive = container.isGlobalAirGapActive(),
            onAddPdfs = {
                pdfMultiPickerLauncher.launch(arrayOf("application/pdf"))
            },
            onDeleteDocument = viewModel::deletePersonaDocument,
            onUpdateOutsideFetch = { allow, mode ->
                viewModel.updatePersonaOutsideFetch(freshPersona.id, allow, mode)
            },
            onDismiss = { knowledgePersona = null },
        )
    }

    val hasReadyModel = uiState.allModels.any { it.status == com.example.data.local.entity.ModelStatus.READY }
    if (showStarterOnboarding && !hasReadyModel && uiState.allModels.isNotEmpty()) {
        val recommendation = remember(uiState.hardwareProfile, uiState.allModels) {
            com.example.ui.everyday.DeviceStarterProfiler.recommendStarterModel(
                profile = uiState.hardwareProfile,
                models = uiState.allModels,
            )
        }
        if (recommendation != null) {
            com.example.ui.everyday.StarterOnboardingSheet(
                recommendation = recommendation,
                onDownloadStarter = { model ->
                    container.starterOnboardingDismissed = true
                    showStarterOnboarding = false
                    viewModel.startDownload(model)
                    navigateTopLevel(ForgePalTopLevelTab.MODELS)
                },
                onDismiss = {
                    container.starterOnboardingDismissed = true
                    showStarterOnboarding = false
                },
            )
        }
    }
}
