package com.example.ui.modelmanager

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.AppContainer
import com.example.core.github.GitHubCredentialStore
import com.example.core.github.GitHubFilePayload
import com.example.core.github.GitHubPushClient
import com.example.core.github.GitHubPushConfig
import com.example.core.github.GitHubPushResult
import com.example.core.github.GitHubPushSource
import com.example.core.governance.ApprovalRequest
import com.example.core.governance.ForgeGateConfig
import com.example.core.governance.ForgeGateInterceptor
import com.example.core.governance.InterceptionOutcome
import com.example.core.governance.ToolExecutionResult
import com.example.core.governance.ToolRegistry
import com.example.core.hardware.DeviceHardwareProfile
import com.example.core.hardware.DeviceHardwareProfiler
import com.example.core.hardware.ModelCompatibility
import com.example.core.inference.AgentEvent
import com.example.core.inference.ChatTurn
import com.example.core.inference.ConnectivityTestResult
import com.example.core.inference.InferenceRequest
import com.example.core.inference.ModelProviderRouter
import com.example.core.inference.OpenRouterCloudEngine
import com.example.core.portability.PersonaImportResult
import com.example.core.portability.PersonaPortability
import com.example.core.security.ApiCredentialStore
import com.example.core.security.ApiProfile
import com.example.core.security.ProfileSaveResult
import com.example.core.server.LocalApiServer
import com.example.core.server.LocalServerConfig
import com.example.core.server.LocalServerState
import com.example.core.voice.VoicePackItem
import com.example.core.voice.VoicePackManager
import com.example.core.voice.VoicePackSpec
import com.example.core.voice.VoicePackDownloadStatus
import com.example.core.voice.VoiceSessionManager
import com.example.core.voice.VoiceSessionUiState
import com.example.core.voice.WhisperJniBridge
import com.example.core.inference.LlamaJniBridge
import com.example.data.local.entity.AuditLogEntity
import com.example.data.local.entity.ChatMessageEntity
import com.example.data.local.entity.ChatSessionEntity
import com.example.data.local.entity.GovernanceMode
import com.example.data.local.entity.GovernanceStatus
import com.example.data.local.entity.InferenceProvider
import com.example.data.local.entity.MessageRole
import com.example.data.local.entity.ModelEntity
import com.example.data.local.entity.ModelStatus
import com.example.data.local.entity.PersonaEntity
import com.example.data.local.entity.PolicyDecision
import com.example.data.local.entity.PolicyRuleEntity
import com.example.data.repository.AddCustomModelResult
import com.example.data.repository.AuditLogRepository
import com.example.data.repository.ChatRepository
import com.example.data.repository.CustomGgufRequest
import com.example.data.repository.ModelCatalogRepository
import com.example.data.repository.ModelStorageManager
import com.example.data.repository.PersonaRepository
import com.example.data.repository.PolicyRuleRepository
import com.example.data.repository.StorageActionResult
import com.example.ui.chat.ChatUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

enum class ModelFilter(val label: String) {
    ALL("All"),
    OPTIMAL("Optimal"),
    TIGHT_FIT("Tight Fit"),
    READY("Ready"),
    VOICE_PACKS("Voice Packs"),
}

data class ModelListItem(
    val entity: ModelEntity,
    val compatibility: ModelCompatibility,
    val estimatedRamGb: Float,
)

data class ModelManagerUiState(
    val hardwareProfile: DeviceHardwareProfile? = null,
    val items: List<ModelListItem> = emptyList(),
    val allModels: List<ModelEntity> = emptyList(),
    val searchQuery: String = "",
    val selectedFilter: ModelFilter = ModelFilter.ALL,
    val readyCount: Int = 0,
    val downloadingCount: Int = 0,
    val optimalCount: Int = 0,
    val customCount: Int = 0,
    val showAddCustomDialog: Boolean = false,
    val addCustomError: String? = null,
    val isAddingCustom: Boolean = false,
    val isVerifyingModelId: String? = null,
    val isRefreshingUrls: Boolean = false,
    val refreshingUrlModelId: String? = null,
    val personas: List<PersonaEntity> = emptyList(),
    val auditLogs: List<AuditLogEntity> = emptyList(),
    val chainReport: AuditLogRepository.ChainVerificationReport? = null,
    val isVerifyingChain: Boolean = false,
    val apiProfiles: List<ApiProfile> = emptyList(),
    val activeApiProfileId: String? = null,
    val spendCapUsd: Double = ApiCredentialStore.DEFAULT_SPEND_CAP_USD,
    val totalSessionSpendUsd: Double = 0.0,
    val connectivityResults: Map<String, ConnectivityTestResult> = emptyMap(),
    val testingProfileId: String? = null,
    val profileDialogError: String? = null,
    val policyRules: List<PolicyRuleEntity> = emptyList(),
    val gateConfig: ForgeGateConfig = ForgeGateConfig(),
    val pendingApproval: ApprovalRequest? = null,
    val voiceState: VoiceSessionUiState = VoiceSessionUiState(),
    val voicePacks: List<VoicePackItem> = emptyList(),
    val refreshingVoicePackId: String? = null,
    val isVerifyingVoicePackId: String? = null,
    val isLocalNativeAvailable: Boolean = LlamaJniBridge.isNativeAvailable,
    val isWhisperNativeAvailable: Boolean = WhisperJniBridge.isLibraryLoaded,
    val serverConfig: LocalServerConfig = LocalServerConfig(),
    val serverState: LocalServerState = LocalServerState(),
)

class ForgePalViewModel(
    private val hardwareProfiler: DeviceHardwareProfiler,
    private val catalogRepository: ModelCatalogRepository,
    private val storageManager: ModelStorageManager,
    private val personaRepository: PersonaRepository,
    private val auditLogRepository: AuditLogRepository,
    private val credentialStore: ApiCredentialStore,
    private val cloudEngine: OpenRouterCloudEngine,
    private val providerRouter: ModelProviderRouter,
    private val policyRuleRepository: PolicyRuleRepository,
    private val forgeGateInterceptor: ForgeGateInterceptor,
    private val voiceSessionManager: VoiceSessionManager,
    private val voicePackManager: VoicePackManager,
    private val localApiServer: LocalApiServer,
    private val chatRepository: ChatRepository,
    private val hfUrlResolver: com.example.data.remote.HuggingFaceUrlResolver,
    private val toolRegistry: ToolRegistry? = null,
    private val onActivePersonaChanged: ((String) -> Unit)? = null,
    private val initialActivePersonaId: String? = null,
    private val initialLastUsedLocalModelId: String? = null,
    private val onLastUsedModelChanged: ((provider: InferenceProvider, localModelId: String?, cloudProfileId: String?) -> Unit)? = null,
    private val gitHubCredentialStore: GitHubCredentialStore? = null,
    private val gitHubPushClient: GitHubPushClient? = null,
    private val personaCatalogRepository: com.example.data.repository.PersonaCatalogRepository? = null,
    private val personaKnowledgeDao: com.example.data.local.dao.PersonaKnowledgeDao? = null,
    private val personaContextRetriever: com.example.core.knowledge.PersonaContextRetriever? = null,
    private val outsideInfoFetcher: com.example.core.knowledge.OutsideInfoFetcher? = null,
    private val toolBindingRegistry: com.example.core.tools.ToolBindingRegistry? = null,
    private val androidAppBridge: com.example.core.tools.AndroidAppBridge? = null,
    private val isGlobalAirGapActiveProvider: () -> Boolean = { true },
) : ViewModel() {

    val quickNotesFlow = personaKnowledgeDao?.observeQuickNotes()
    val allToolBindingsFlow = personaKnowledgeDao?.observeAllBindings()
    private var outsideFetchJob: Job? = null

    private val _gitHubConfig = MutableStateFlow(gitHubCredentialStore?.config?.value ?: GitHubPushConfig())
    val gitHubConfig: StateFlow<GitHubPushConfig> = _gitHubConfig.asStateFlow()
    private val _gitHubLastResult = MutableStateFlow<GitHubPushResult?>(null)
    val gitHubLastResult: StateFlow<GitHubPushResult?> = _gitHubLastResult.asStateFlow()
    private val _gitHubBusy = MutableStateFlow(false)
    val gitHubBusy: StateFlow<Boolean> = _gitHubBusy.asStateFlow()
    private val _workspaceFileCount = MutableStateFlow(gitHubPushClient?.listWorkspaceFiles()?.size ?: 0)
    val workspaceFileCount: StateFlow<Int> = _workspaceFileCount.asStateFlow()
    private val _gitHubPushSources = MutableStateFlow(discoverGitHubSources())
    val gitHubPushSources: StateFlow<List<GitHubPushSource>> = _gitHubPushSources.asStateFlow()

    private fun discoverGitHubSources(): List<GitHubPushSource> {
        val client = gitHubPushClient ?: return emptyList()
        return GitHubPushClient.discoverPushSources(
            filesDir = client.rootDirectory.parentFile,
            defaultWorkspace = client.rootDirectory,
        )
    }

    private val refreshingVoicePackIdFlow = MutableStateFlow<String?>(null)
    private val isVerifyingVoicePackIdFlow = MutableStateFlow<String?>(null)
    private val hardwareProfileFlow = MutableStateFlow<DeviceHardwareProfile?>(null)
    private val searchQueryFlow = MutableStateFlow("")
    private val selectedFilterFlow = MutableStateFlow(ModelFilter.ALL)
    private val dialogStateFlow = MutableStateFlow(DialogState())
    private val chainReportFlow = MutableStateFlow<AuditLogRepository.ChainVerificationReport?>(null)
    private val isVerifyingChainFlow = MutableStateFlow(false)
    private val connectivityResultsFlow = MutableStateFlow<Map<String, ConnectivityTestResult>>(emptyMap())
    private val testingProfileIdFlow = MutableStateFlow<String?>(null)
    private val profileDialogErrorFlow = MutableStateFlow<String?>(null)
    private val _exportPreviewJson = MutableStateFlow<String?>(null)
    val exportPreviewJson: StateFlow<String?> = _exportPreviewJson.asStateFlow()

    private val activeSessionIdFlow = MutableStateFlow(ChatUiState.DEFAULT_SESSION_ID)
    private val chatTransientFlow = MutableStateFlow(
        ChatUiState(
            activePersonaId = initialActivePersonaId,
            activeLocalModelId = initialLastUsedLocalModelId,
        ),
    )
    private var lastUsedLocalModelId: String? = initialLastUsedLocalModelId
    private var chatStreamJob: Job? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    private val activeSessionMessagesFlow = activeSessionIdFlow.flatMapLatest { sessionId ->
        chatRepository.observeMessages(sessionId)
    }

    val chatState: StateFlow<ChatUiState> = combine(
        activeSessionIdFlow,
        activeSessionMessagesFlow,
        chatTransientFlow,
    ) { sessionId, messages, transient ->
        transient.copy(
            sessionId = sessionId,
            messages = messages,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ChatUiState(),
    )

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private data class DialogState(
        val showAddCustomDialog: Boolean = false,
        val addCustomError: String? = null,
        val isAddingCustom: Boolean = false,
        val isVerifyingModelId: String? = null,
        val isRefreshingUrls: Boolean = false,
        val refreshingUrlModelId: String? = null,
    )

    internal val personaToneDebouncer = com.example.core.inference.PersonaToneDebouncer(
        scope = viewModelScope,
        debounceMs = 250L,
        onCommit = { personaId, values ->
            personaCatalogRepository?.updateToneSliders(
                personaId = personaId,
                sarcasm = values.sarcasm,
                verbosity = values.verbosity,
                chaos = values.chaos,
            )
        },
    )

    val uiState: StateFlow<ModelManagerUiState> = combine(
        hardwareProfileFlow,
        catalogRepository.models,
        searchQueryFlow,
        selectedFilterFlow,
        dialogStateFlow,
    ) { profile, models, query, filter, dialog ->
        val mapped = models.map { model ->
            val compat = profile?.evaluateModelCompatibility(model.fileSizeGb)
                ?: ModelCompatibility.TIGHT_FIT
            ModelListItem(
                entity = model,
                compatibility = compat,
                estimatedRamGb = DeviceHardwareProfiler.estimateRequiredRamGb(model.fileSizeGb),
            )
        }

        val trimmed = query.trim().lowercase()
        val filtered = mapped.filter { item ->
            val matchesFilter = when (filter) {
                ModelFilter.ALL -> true
                ModelFilter.OPTIMAL -> item.compatibility == ModelCompatibility.OPTIMAL
                ModelFilter.TIGHT_FIT -> item.compatibility == ModelCompatibility.TIGHT_FIT
                ModelFilter.READY -> item.entity.status == ModelStatus.READY
                ModelFilter.VOICE_PACKS -> false
            }
            val matchesQuery = trimmed.isEmpty() ||
                item.entity.name.lowercase().contains(trimmed) ||
                item.entity.bestUseTag.lowercase().contains(trimmed) ||
                item.entity.quant.lowercase().contains(trimmed) ||
                item.entity.description.lowercase().contains(trimmed) ||
                item.entity.ramTier.lowercase().contains(trimmed)
            matchesFilter && matchesQuery
        }

        ModelManagerUiState(
            hardwareProfile = profile,
            items = filtered,
            allModels = models,
            searchQuery = query,
            selectedFilter = filter,
            readyCount = models.count { it.status == ModelStatus.READY },
            downloadingCount = models.count { it.status == ModelStatus.DOWNLOADING },
            optimalCount = mapped.count { it.compatibility == ModelCompatibility.OPTIMAL },
            customCount = models.count { it.isCustom },
            showAddCustomDialog = dialog.showAddCustomDialog,
            addCustomError = dialog.addCustomError,
            isAddingCustom = dialog.isAddingCustom,
            isVerifyingModelId = dialog.isVerifyingModelId,
            isRefreshingUrls = dialog.isRefreshingUrls,
            refreshingUrlModelId = dialog.refreshingUrlModelId,
        )
    }.combine(
        combine(
            personaRepository.personas,
            personaToneDebouncer.pendingByPersona,
            auditLogRepository.logs,
            chainReportFlow,
            isVerifyingChainFlow,
        ) { personas, pendingTones, logs, report, verifying ->
            val overlaid = if (pendingTones.isEmpty()) {
                personas
            } else {
                personas.map { p ->
                    pendingTones[p.id]?.let { vals ->
                        com.example.core.inference.PersonaToneTuning.applyValues(p, vals)
                    } ?: p
                }
            }
            GovernanceSlice(overlaid, logs, report, verifying)
        },
    ) { state, gov ->
        state.copy(
            personas = gov.personas,
            auditLogs = gov.logs,
            chainReport = gov.report,
            isVerifyingChain = gov.isVerifyingChain,
        )
    }.combine(
        combine(
            credentialStore.profiles,
            credentialStore.activeProfileId,
            credentialStore.spendCapUsd,
            providerRouter.sessionSpendUsd,
            combine(connectivityResultsFlow, testingProfileIdFlow, profileDialogErrorFlow) { a, b, c ->
                Triple(a, b, c)
            },
        ) { profiles, activeId, cap, spendMap, testingTriple ->
            ProviderSlice(
                profiles = profiles,
                activeProfileId = activeId,
                spendCapUsd = cap,
                totalSpendUsd = spendMap.values.sum(),
                testResults = testingTriple.first,
                testingId = testingTriple.second,
                dialogError = testingTriple.third,
            )
        },
    ) { state, prov ->
        state.copy(
            apiProfiles = prov.profiles,
            activeApiProfileId = prov.activeProfileId,
            spendCapUsd = prov.spendCapUsd,
            totalSessionSpendUsd = prov.totalSpendUsd,
            connectivityResults = prov.testResults,
            testingProfileId = prov.testingId,
            profileDialogError = prov.dialogError,
        )
    }.combine(
        combine(
            policyRuleRepository.rules,
            forgeGateInterceptor.config,
            forgeGateInterceptor.pendingApproval,
        ) { rules, gateCfg, pending ->
            Triple(rules, gateCfg, pending)
        },
    ) { state, gate ->
        state.copy(
            policyRules = gate.first,
            gateConfig = gate.second,
            pendingApproval = gate.third,
        )
    }.combine(
        combine(
            voiceSessionManager.uiState,
            localApiServer.config,
            localApiServer.state,
            combine(
                voicePackManager.items,
                refreshingVoicePackIdFlow,
                isVerifyingVoicePackIdFlow,
            ) { packs, refreshingId, verifyingId -> Triple(packs, refreshingId, verifyingId) },
        ) { voice, srvCfg, srvState, packSlice ->
            VoiceApiSlice(voice, srvCfg, srvState, packSlice.first, packSlice.second, packSlice.third)
        },
    ) { state, voiceApi ->
        state.copy(
            voiceState = voiceApi.voice,
            serverConfig = voiceApi.serverConfig,
            serverState = voiceApi.serverState,
            voicePacks = voiceApi.voicePacks,
            refreshingVoicePackId = voiceApi.refreshingVoicePackId,
            isVerifyingVoicePackId = voiceApi.verifyingVoicePackId,
            isLocalNativeAvailable = LlamaJniBridge.isNativeAvailable,
            isWhisperNativeAvailable = WhisperJniBridge.isLibraryLoaded,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ModelManagerUiState(),
    )

    private data class ProviderSlice(
        val profiles: List<ApiProfile>,
        val activeProfileId: String?,
        val spendCapUsd: Double,
        val totalSpendUsd: Double,
        val testResults: Map<String, ConnectivityTestResult>,
        val testingId: String?,
        val dialogError: String?,
    )

    private data class GovernanceSlice(
        val personas: List<PersonaEntity>,
        val logs: List<AuditLogEntity>,
        val report: AuditLogRepository.ChainVerificationReport?,
        val isVerifyingChain: Boolean,
    )

    private data class VoiceApiSlice(
        val voice: VoiceSessionUiState,
        val serverConfig: LocalServerConfig,
        val serverState: LocalServerState,
        val voicePacks: List<VoicePackItem>,
        val refreshingVoicePackId: String?,
        val verifyingVoicePackId: String?,
    )

    init {
        viewModelScope.launch {
            catalogRepository.ensureDefaultCatalogSeeded()
            personaRepository.ensureDefaultPersonasSeeded()
            chatRepository.createOrUpdateSession(
                ChatSessionEntity(
                    id = ChatUiState.DEFAULT_SESSION_ID,
                    title = "Main Session",
                ),
            )
            refreshTelemetry()
            voicePackManager.refreshFromDisk()
            voiceSessionManager.refreshVoicePackStatus()
            verifyAuditChain()
        }
        viewModelScope.launch {
            storageManager.downloadErrors.collect { errorMsg ->
                _messages.emit(errorMsg)
            }
        }
    }

    fun refreshTelemetry() {
        viewModelScope.launch(Dispatchers.IO) {
            val captured = hardwareProfiler.captureProfile()
            hardwareProfileFlow.value = captured
            if (!captured.isLowMemory && captured.availMemGb >= 2.0f) {
                chatTransientFlow.update {
                    if (it.isLowMemoryWarning) it.copy(isLowMemoryWarning = false) else it
                }
            }
        }
    }

    fun updateSearchQuery(query: String) {
        searchQueryFlow.value = query
    }

    fun selectFilter(filter: ModelFilter) {
        selectedFilterFlow.value = filter
    }

    fun openAddCustomDialog() {
        dialogStateFlow.update { it.copy(showAddCustomDialog = true, addCustomError = null) }
    }

    fun dismissAddCustomDialog() {
        dialogStateFlow.update {
            it.copy(showAddCustomDialog = false, addCustomError = null, isAddingCustom = false)
        }
    }

    fun submitCustomModel(request: CustomGgufRequest) {
        viewModelScope.launch {
            dialogStateFlow.update { it.copy(isAddingCustom = true, addCustomError = null) }
            when (val result = withContext(Dispatchers.IO) { catalogRepository.insertCustomModel(request) }) {
                is AddCustomModelResult.Success -> {
                    auditLogRepository.appendEntry(
                        sessionId = ModelStorageManager.SYSTEM_SESSION_ID,
                        toolName = "model.catalog.add_custom",
                        argumentsJson = """{"modelId":"${result.model.id}","fileName":"${result.model.fileName}","sizeGb":${result.model.fileSizeGb}}""",
                        policyDecision = PolicyDecision.ALLOW,
                        userApproved = true,
                    )
                    dialogStateFlow.update {
                        it.copy(showAddCustomDialog = false, isAddingCustom = false, addCustomError = null)
                    }
                    _messages.emit("Added ${result.model.name} to catalog.")
                    verifyAuditChain()
                }

                is AddCustomModelResult.ValidationError -> {
                    dialogStateFlow.update {
                        it.copy(isAddingCustom = false, addCustomError = result.message)
                    }
                }

                is AddCustomModelResult.Failure -> {
                    dialogStateFlow.update {
                        it.copy(isAddingCustom = false, addCustomError = result.message)
                    }
                }
            }
        }
    }

    fun startDownload(model: ModelEntity) {
        storageManager.startOrResumeDownload(model) { result ->
            viewModelScope.launch {
                val msg = when (result) {
                    is StorageActionResult.Success -> result.message
                    is StorageActionResult.Failure -> result.message
                }
                _messages.emit(msg)
                refreshTelemetry()
                verifyAuditChain()
            }
        }
    }

    fun pauseDownload(model: ModelEntity) {
        viewModelScope.launch {
            val result = storageManager.pauseDownload(model)
            _messages.emit(
                when (result) {
                    is StorageActionResult.Success -> result.message
                    is StorageActionResult.Failure -> result.message
                },
            )
            refreshTelemetry()
            verifyAuditChain()
        }
    }

    fun cancelDownload(modelId: String) {
        viewModelScope.launch {
            val result = storageManager.cancelDownload(modelId)
            _messages.emit(
                when (result) {
                    is StorageActionResult.Success -> result.message
                    is StorageActionResult.Failure -> result.message
                },
            )
            refreshTelemetry()
            verifyAuditChain()
        }
    }

    fun refreshAllModelUrls() {
        if (dialogStateFlow.value.isRefreshingUrls) return
        viewModelScope.launch {
            dialogStateFlow.update { it.copy(isRefreshingUrls = true) }
            val candidates = uiState.value.allModels.filter {
                it.status != ModelStatus.READY && it.status != ModelStatus.DOWNLOADING
            }
            if (candidates.isEmpty()) {
                dialogStateFlow.update { it.copy(isRefreshingUrls = false) }
                _messages.emit("No pending models need URL refresh.")
                return@launch
            }

            val usedKeys = uiState.value.allModels
                .map { "${it.repoUrl}|${it.fileName}" }
                .toMutableSet()
            var updatedCount = 0
            var verifiedCount = 0
            var failedCount = 0

            for (model in candidates) {
                dialogStateFlow.update { it.copy(refreshingUrlModelId = model.id) }
                val ownKey = "${model.repoUrl}|${model.fileName}"
                val exclude = usedKeys - ownKey
                when (val res = hfUrlResolver.resolveLatestSource(model, excludeKeys = exclude)) {
                    is com.example.data.remote.UrlRefreshResult.Updated -> {
                        val saved = withContext(Dispatchers.IO) {
                            catalogRepository.updateModelSource(
                                id = model.id,
                                source = res.source,
                                fallbackSizeGb = model.fileSizeGb,
                            )
                        }
                        if (saved) {
                            usedKeys.remove(ownKey)
                            usedKeys.add(res.source.uniqueKey)
                            updatedCount++
                        } else {
                            failedCount++
                        }
                    }

                    is com.example.data.remote.UrlRefreshResult.AlreadyValid -> {
                        verifiedCount++
                    }

                    is com.example.data.remote.UrlRefreshResult.Failed -> {
                        failedCount++
                    }
                }
            }

            for (packItem in uiState.value.voicePacks) {
                if (packItem.status == VoicePackDownloadStatus.READY || packItem.status == VoicePackDownloadStatus.DOWNLOADING) continue
                refreshingVoicePackIdFlow.value = packItem.spec.id
                when (
                    val res = hfUrlResolver.resolveVoicePackSource(
                        repoUrl = packItem.spec.repoUrl,
                        fileName = packItem.spec.fileName,
                        displayName = packItem.spec.name,
                        currentSha256 = packItem.spec.sha256,
                    )
                ) {
                    is com.example.data.remote.UrlRefreshResult.Updated -> {
                        val bytes = (res.source.fileSizeGb * 1024f * 1024f * 1024f).toLong()
                        voicePackManager.updatePackSource(
                            packId = packItem.spec.id,
                            repoUrl = res.source.repoUrl,
                            fileSizeBytes = bytes,
                            sha256 = res.source.sha256,
                        )
                        updatedCount++
                    }
                    is com.example.data.remote.UrlRefreshResult.AlreadyValid -> verifiedCount++
                    is com.example.data.remote.UrlRefreshResult.Failed -> failedCount++
                }
            }
            refreshingVoicePackIdFlow.value = null

            dialogStateFlow.update { it.copy(isRefreshingUrls = false, refreshingUrlModelId = null) }
            auditLogRepository.appendEntry(
                sessionId = ModelStorageManager.SYSTEM_SESSION_ID,
                toolName = "model.urls.refresh_all",
                argumentsJson = """{"updated":$updatedCount,"verified":$verifiedCount,"failed":$failedCount}""",
                policyDecision = PolicyDecision.ALLOW,
                userApproved = true,
            )
            _messages.emit(
                buildString {
                    append("URL refresh complete: $updatedCount updated")
                    if (verifiedCount > 0) append(", $verifiedCount verified")
                    if (failedCount > 0) append(", $failedCount unavailable")
                    append(".")
                },
            )
            verifyAuditChain()
        }
    }

    fun startVoicePackDownload(pack: VoicePackSpec) {
        val result = voicePackManager.startOrResumeDownload(pack)
        viewModelScope.launch {
            _messages.emit(
                result.getOrElse { it.message ?: "Failed to start download for ${pack.name}." },
            )
        }
    }

    fun pauseVoicePackDownload(pack: VoicePackSpec) {
        viewModelScope.launch {
            _messages.emit(voicePackManager.pauseDownload(pack))
        }
    }

    fun cancelVoicePackDownload(packId: String) {
        viewModelScope.launch {
            _messages.emit(voicePackManager.cancelDownload(packId))
        }
    }

    fun verifyVoicePack(pack: VoicePackSpec) {
        viewModelScope.launch {
            isVerifyingVoicePackIdFlow.value = pack.id
            val (_, msg) = voicePackManager.verifyPack(pack)
            isVerifyingVoicePackIdFlow.value = null
            voiceSessionManager.refreshVoicePackStatus()
            _messages.emit(msg)
        }
    }

    fun deleteVoicePack(pack: VoicePackSpec) {
        viewModelScope.launch {
            val msg = voicePackManager.deletePack(pack)
            voiceSessionManager.refreshVoicePackStatus()
            _messages.emit(msg)
        }
    }

    fun selectActiveVoicePack(pack: VoicePackSpec) {
        if (voicePackManager.selectActivePack(pack.id)) {
            voiceSessionManager.refreshVoicePackStatus()
            viewModelScope.launch { _messages.emit("Selected ${pack.name} as active voice pack.") }
        }
    }

    fun refreshVoicePackUrl(pack: VoicePackSpec) {
        if (refreshingVoicePackIdFlow.value != null) return
        viewModelScope.launch {
            refreshingVoicePackIdFlow.value = pack.id
            when (
                val res = hfUrlResolver.resolveVoicePackSource(
                    repoUrl = pack.repoUrl,
                    fileName = pack.fileName,
                    displayName = pack.name,
                    currentSha256 = pack.sha256,
                )
            ) {
                is com.example.data.remote.UrlRefreshResult.Updated -> {
                    val bytes = (res.source.fileSizeGb * 1024f * 1024f * 1024f).toLong()
                    voicePackManager.updatePackSource(
                        packId = pack.id,
                        repoUrl = res.source.repoUrl,
                        fileSizeBytes = bytes,
                        sha256 = res.source.sha256,
                    )
                    _messages.emit("Updated ${pack.name} URL & checksum from Hugging Face.")
                }
                is com.example.data.remote.UrlRefreshResult.AlreadyValid -> {
                    _messages.emit("Verified ${pack.name}: link is up to date.")
                }
                is com.example.data.remote.UrlRefreshResult.Failed -> {
                    _messages.emit(res.reason)
                }
            }
            refreshingVoicePackIdFlow.value = null
        }
    }

    fun refreshSingleModelUrl(model: ModelEntity) {
        if (dialogStateFlow.value.refreshingUrlModelId != null) return
        viewModelScope.launch {
            dialogStateFlow.update { it.copy(refreshingUrlModelId = model.id) }
            val ownKey = "${model.repoUrl}|${model.fileName}"
            val exclude = uiState.value.allModels
                .map { "${it.repoUrl}|${it.fileName}" }
                .filter { it != ownKey }
                .toSet()

            when (val res = hfUrlResolver.resolveLatestSource(model, excludeKeys = exclude)) {
                is com.example.data.remote.UrlRefreshResult.Updated -> {
                    val saved = withContext(Dispatchers.IO) {
                        catalogRepository.updateModelSource(
                            id = model.id,
                            source = res.source,
                            fallbackSizeGb = model.fileSizeGb,
                        )
                    }
                    if (saved) {
                        _messages.emit("Updated ${model.name} link to ${res.source.repoId}/${res.source.fileName}.")
                    } else {
                        _messages.emit("Found ${res.source.fileName}, but it conflicts with an existing catalog entry.")
                    }
                }

                is com.example.data.remote.UrlRefreshResult.AlreadyValid -> {
                    _messages.emit("Verified ${model.name}: link is up to date.")
                }

                is com.example.data.remote.UrlRefreshResult.Failed -> {
                    _messages.emit(res.reason)
                }
            }
            dialogStateFlow.update { it.copy(refreshingUrlModelId = null) }
        }
    }

    fun verifyModel(model: ModelEntity) {
        viewModelScope.launch {
            dialogStateFlow.update { it.copy(isVerifyingModelId = model.id) }
            val result = storageManager.verifyModelIntegrity(model)
            dialogStateFlow.update { it.copy(isVerifyingModelId = null) }
            _messages.emit(
                when (result) {
                    is StorageActionResult.Success -> result.message
                    is StorageActionResult.Failure -> result.message
                },
            )
            refreshTelemetry()
            verifyAuditChain()
        }
    }

    fun deleteModelFile(model: ModelEntity) {
        viewModelScope.launch {
            val result = storageManager.deleteModelFile(model)
            _messages.emit(
                when (result) {
                    is StorageActionResult.Success -> result.message
                    is StorageActionResult.Failure -> result.message
                },
            )
            refreshTelemetry()
            verifyAuditChain()
        }
    }

    fun removeCustomModel(model: ModelEntity) {
        viewModelScope.launch {
            storageManager.deleteModelFile(model)
            val removed = catalogRepository.removeCustomModel(model.id)
            if (removed) {
                auditLogRepository.appendEntry(
                    sessionId = ModelStorageManager.SYSTEM_SESSION_ID,
                    toolName = "model.catalog.remove_custom",
                    argumentsJson = """{"modelId":"${model.id}"}""",
                    policyDecision = PolicyDecision.ALLOW,
                    userApproved = true,
                )
                _messages.emit("Removed ${model.name} from catalog.")
                refreshTelemetry()
                verifyAuditChain()
            }
        }
    }

    fun clearAllReadyFiles() {
        viewModelScope.launch {
            val result = storageManager.clearAllDownloadedFiles()
            _messages.emit(
                when (result) {
                    is StorageActionResult.Success -> result.message
                    is StorageActionResult.Failure -> result.message
                },
            )
            refreshTelemetry()
            verifyAuditChain()
        }
    }

    fun savePersona(
        existingId: String? = null,
        name: String,
        systemPrompt: String,
        provider: InferenceProvider,
        modelId: String? = null,
        temperature: Float,
        contextLength: Int = 4096,
        governanceMode: GovernanceMode,
        isAirGapped: Boolean,
        category: String? = null,
    ) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return
        viewModelScope.launch {
            val existing = existingId?.let { id ->
                uiState.value.personas.firstOrNull { it.id == id }
                    ?.let { personaToneDebouncer.effectivePersona(it) }
            }
            val effectiveProvider = if (isAirGapped) InferenceProvider.LOCAL else provider
            val persona = (existing ?: PersonaEntity(
                id = existingId ?: "persona-${UUID.randomUUID().toString().take(8)}",
                name = cleanName,
                systemPrompt = "",
            )).copy(
                name = cleanName,
                systemPrompt = systemPrompt.trim().ifEmpty {
                    "You are a concise, privacy-first local AI assistant."
                },
                preferredProvider = effectiveProvider,
                modelId = null,
                temperature = temperature.coerceIn(0f, 1.5f),
                contextLength = contextLength.coerceIn(512, 32768),
                governanceMode = governanceMode,
                isAirGapped = isAirGapped,
                category = category?.trim()?.ifEmpty { null } ?: existing?.category ?: "Everyday Helpers",
                allowOutsideFetch = if (isAirGapped) false else (existing?.allowOutsideFetch ?: false),
                outsideFetchMode = if (isAirGapped) {
                    com.example.data.local.entity.OutsideFetchMode.OFF
                } else {
                    existing?.outsideFetchMode ?: com.example.data.local.entity.OutsideFetchMode.OFF
                },
            )
            personaRepository.upsertPersona(persona)
            auditLogRepository.appendEntry(
                sessionId = ModelStorageManager.SYSTEM_SESSION_ID,
                toolName = if (existingId == null) "persona.create" else "persona.update",
                argumentsJson = """{"personaId":"${persona.id}","provider":"${persona.preferredProvider.name}","governance":"${persona.governanceMode.name}","ctx":${persona.contextLength},"airGapped":${persona.isAirGapped}}""",
                policyDecision = PolicyDecision.ALLOW,
                userApproved = true,
            )
            _messages.emit("Saved persona $cleanName.")
            verifyAuditChain()
        }
    }

    fun deletePersona(persona: PersonaEntity) {
        viewModelScope.launch {
            personaRepository.deletePersona(persona.id)
            auditLogRepository.appendEntry(
                sessionId = ModelStorageManager.SYSTEM_SESSION_ID,
                toolName = "persona.delete",
                argumentsJson = """{"personaId":"${persona.id}"}""",
                policyDecision = PolicyDecision.ALLOW,
                userApproved = true,
            )
            _messages.emit("Deleted persona ${persona.name}.")
            verifyAuditChain()
        }
    }

    fun clearProfileDialogError() {
        profileDialogErrorFlow.value = null
    }

    fun saveApiProfile(
        existingId: String?,
        providerName: String,
        baseUrl: String,
        apiKey: String,
        defaultModelId: String,
        inputPricePer1MUsd: Double,
        outputPricePer1MUsd: Double,
        onSuccess: () -> Unit,
    ) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                credentialStore.upsertProfile(
                    existingId = existingId,
                    providerName = providerName,
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                    defaultModelId = defaultModelId,
                    inputPricePer1MUsd = inputPricePer1MUsd,
                    outputPricePer1MUsd = outputPricePer1MUsd,
                )
            }
            when (result) {
                is ProfileSaveResult.Success -> {
                    profileDialogErrorFlow.value = null
                    // Never log raw API keys into AuditLogEntity.
                    auditLogRepository.appendEntry(
                        sessionId = ModelStorageManager.SYSTEM_SESSION_ID,
                        toolName = "provider.profile.upsert",
                        argumentsJson = """{"profileId":"${result.profile.id}","host":"${result.profile.hostLabel}","model":"${result.profile.defaultModelId}"}""",
                        policyDecision = PolicyDecision.ALLOW,
                        userApproved = true,
                    )
                    _messages.emit("Saved encrypted profile ${result.profile.providerName}.")
                    verifyAuditChain()
                    onSuccess()
                }

                is ProfileSaveResult.ValidationError -> {
                    profileDialogErrorFlow.value = result.message
                }
            }
        }
    }

    fun setActiveApiProfile(profileId: String) {
        credentialStore.setActiveProfile(profileId)
    }

    fun deleteApiProfile(profile: ApiProfile) {
        viewModelScope.launch {
            credentialStore.deleteProfile(profile.id)
            connectivityResultsFlow.update { it - profile.id }
            auditLogRepository.appendEntry(
                sessionId = ModelStorageManager.SYSTEM_SESSION_ID,
                toolName = "provider.profile.delete",
                argumentsJson = """{"profileId":"${profile.id}","host":"${profile.hostLabel}"}""",
                policyDecision = PolicyDecision.ALLOW,
                userApproved = true,
            )
            _messages.emit("Deleted profile ${profile.providerName}.")
            verifyAuditChain()
        }
    }

    fun testApiProfile(profile: ApiProfile) {
        viewModelScope.launch {
            testingProfileIdFlow.value = profile.id
            val result = cloudEngine.testConnectivity(profile)
            connectivityResultsFlow.update { it + (profile.id to result) }
            testingProfileIdFlow.value = null
            _messages.emit(result.message)
        }
    }

    fun updateSpendCapUsd(capUsd: Double) {
        credentialStore.updateSpendCapUsd(capUsd)
        viewModelScope.launch {
            _messages.emit("Spend cap set to $${"%.2f".format(capUsd.coerceIn(0.01, 1000.0))}.")
        }
    }

    fun resetTrackedSpend() {
        providerRouter.resetSessionSpend(null)
        viewModelScope.launch {
            _messages.emit("Tracked session spend reset to $0.00.")
        }
    }

    fun updatePolicyRule(rule: PolicyRuleEntity) {
        viewModelScope.launch {
            policyRuleRepository.upsertRule(rule)
            auditLogRepository.appendEntry(
                sessionId = ModelStorageManager.SYSTEM_SESSION_ID,
                toolName = "policy.rule.update",
                argumentsJson = """{"toolName":"${rule.toolName}","actionMode":"${rule.actionMode.name}","maxCallsPerTurn":${rule.maxCallsPerTurn}}""",
                policyDecision = PolicyDecision.ALLOW,
                userApproved = true,
            )
            _messages.emit("Updated policy rule for ${rule.displayName}.")
            verifyAuditChain()
        }
    }

    fun toggleSemanticJudge(enabled: Boolean) {
        forgeGateInterceptor.updateConfig { it.copy(semanticJudgeEnabled = enabled) }
    }

    fun selectJudgeProvider(provider: InferenceProvider) {
        forgeGateInterceptor.updateConfig { it.copy(judgeProvider = provider) }
    }

    fun respondToApproval(requestId: String, approved: Boolean) {
        forgeGateInterceptor.respondToApproval(requestId, approved)
    }

    fun verifyAuditChain() {
        viewModelScope.launch(Dispatchers.IO) {
            isVerifyingChainFlow.value = true
            val report = auditLogRepository.verifyIntegrity()
            chainReportFlow.value = report
            isVerifyingChainFlow.value = false
        }
    }

    fun startVoiceSession() {
        voiceSessionManager.startHandsFree(
            personaProvider = { resolveActivePersona() },
        )
    }

    fun stopVoiceSession() {
        voiceSessionManager.stopSession()
    }

    fun triggerVoiceBargeIn() {
        voiceSessionManager.triggerBargeIn()
    }

    fun toggleServerBindLan(enabled: Boolean) {
        localApiServer.updateConfig { it.copy(bindLan = enabled) }
    }

    fun updateServerPort(port: Int) {
        localApiServer.updateConfig { it.copy(port = port) }
        viewModelScope.launch { _messages.emit("Local API port set to $port.") }
    }

    fun toggleServerAuth(enabled: Boolean) {
        localApiServer.updateConfig { it.copy(authEnabled = enabled) }
    }

    fun regenerateServerToken() {
        localApiServer.regenerateToken()
        viewModelScope.launch { _messages.emit("Generated new encrypted bearer token.") }
    }

    fun toggleServerRouteToolsForgeGate(enabled: Boolean) {
        localApiServer.updateConfig { it.copy(routeToolsThroughForgeGate = enabled) }
    }

    fun notifyMessage(message: String) {
        viewModelScope.launch { _messages.emit(message) }
    }

    // --- Chat & Telemetry ---

    private fun resolveActivePersona(): PersonaEntity {
        val personas = uiState.value.personas
        val selectedId = chatTransientFlow.value.activePersonaId
        return personas.firstOrNull { it.id == selectedId }
            ?: personas.firstOrNull()
            ?: PersonaEntity(
                id = "persona-fallback",
                name = "Forge Core",
                systemPrompt = "You are ForgePal, a concise offline-first assistant.",
                preferredProvider = InferenceProvider.LOCAL,
                modelId = null,
                temperature = 0.6f,
                contextLength = 4096,
                governanceMode = GovernanceMode.STRICT,
            )
    }

    fun selectChatPersona(persona: PersonaEntity) {
        chatTransientFlow.value.activePersonaId?.let { prevId ->
            if (prevId != persona.id) {
                personaToneDebouncer.flushNow(prevId)
            }
        }
        onActivePersonaChanged?.invoke(persona.id)
        chatTransientFlow.update {
            it.copy(
                activePersonaId = persona.id,
                cloudEscalate = if (persona.isAirGapped) false else it.cloudEscalate,
                lastError = null,
            )
        }
    }

    fun selectChatLocalModel(model: ModelEntity) {
        val persona = personaToneDebouncer.effectivePersona(resolveActivePersona())
        lastUsedLocalModelId = model.id
        onLastUsedModelChanged?.invoke(InferenceProvider.LOCAL, model.id, null)
        chatTransientFlow.update {
            it.copy(
                activeLocalModelId = model.id,
                cloudEscalate = false,
                lastError = null,
            )
        }
        viewModelScope.launch {
            if (persona.preferredProvider != InferenceProvider.LOCAL || persona.modelId != null) {
                personaRepository.upsertPersona(
                    persona.copy(
                        preferredProvider = InferenceProvider.LOCAL,
                        modelId = null,
                    ),
                )
            }
            _messages.emit("Switched to local model ${model.name}.")
        }
    }

    fun selectChatCloudProfile(profile: ApiProfile) {
        val persona = personaToneDebouncer.effectivePersona(resolveActivePersona())
        if (persona.isAirGapped) {
            viewModelScope.launch { _messages.emit("Persona '${persona.name}' is Air-Gapped.") }
            return
        }
        credentialStore.setActiveProfile(profile.id)
        onActivePersonaChanged?.invoke(persona.id)
        onLastUsedModelChanged?.invoke(InferenceProvider.CLOUD, null, profile.id)
        viewModelScope.launch {
            personaRepository.upsertPersona(
                persona.copy(preferredProvider = InferenceProvider.CLOUD, modelId = null),
            )
            chatTransientFlow.update { it.copy(activePersonaId = persona.id, lastError = null) }
            _messages.emit("Switched to cloud ${profile.providerName}.")
        }
    }

    fun setActivePersonaGovernance(mode: GovernanceMode) {
        val persona = personaToneDebouncer.effectivePersona(resolveActivePersona())
        viewModelScope.launch {
            personaRepository.upsertPersona(persona.copy(governanceMode = mode))
            _messages.emit("ForgeGate set to ${mode.name} for ${persona.name}.")
        }
    }

    fun toggleChatCloudEscalate(enabled: Boolean) {
        val persona = resolveActivePersona()
        if (enabled && persona.isAirGapped) {
            viewModelScope.launch { _messages.emit("Cloud escalation blocked on Air-Gapped persona.") }
            return
        }
        chatTransientFlow.update { it.copy(cloudEscalate = enabled) }
    }

    fun toggleChatTools(enabled: Boolean) {
        chatTransientFlow.update { it.copy(toolsEnabled = enabled) }
    }

    fun startNewChatSession() {
        abortChatStreaming()
        val newId = "session-${UUID.randomUUID().toString().take(8)}"
        viewModelScope.launch {
            chatRepository.createOrUpdateSession(
                ChatSessionEntity(id = newId, title = "Session ${newId.takeLast(4)}", personaId = resolveActivePersona().id),
            )
            activeSessionIdFlow.value = newId
            chatTransientFlow.update {
                it.copy(
                    streamingBuffer = "",
                    streamingReasoning = "",
                    isThinkingActive = false,
                    isStreaming = false,
                    lastError = null,
                    lastFailedPrompt = null,
                    lastTokensPerSecond = 0f,
                )
            }
        }
    }

    fun sendChatMessage(prompt: String) {
        val clean = prompt.trim()
        if (clean.isEmpty() || chatTransientFlow.value.isStreaming) return
        val sessionId = activeSessionIdFlow.value
        val persona = personaToneDebouncer.effectivePersona(resolveActivePersona())
        personaToneDebouncer.flushNow(persona.id)
        val cloudEscalate = chatTransientFlow.value.cloudEscalate && !persona.isAirGapped
        val targetProvider = if (cloudEscalate) InferenceProvider.CLOUD else persona.preferredProvider
        val effectiveLocalModelId = chatTransientFlow.value.activeLocalModelId ?: lastUsedLocalModelId
        onActivePersonaChanged?.invoke(persona.id)
        if (targetProvider == InferenceProvider.LOCAL) {
            if (!effectiveLocalModelId.isNullOrBlank()) {
                lastUsedLocalModelId = effectiveLocalModelId
            }
            onLastUsedModelChanged?.invoke(InferenceProvider.LOCAL, effectiveLocalModelId, null)
        } else {
            onLastUsedModelChanged?.invoke(InferenceProvider.CLOUD, null, credentialStore.getActiveProfile()?.id)
        }
        val modelLabel = if (targetProvider == InferenceProvider.CLOUD) {
            credentialStore.getActiveProfile()?.defaultModelId ?: "cloud"
        } else {
            effectiveLocalModelId ?: "local-gguf"
        }
        com.example.core.diagnostics.CrashReporter.breadcrumb(
            "chat.send provider=${targetProvider.name} model=$modelLabel ctx=${persona.contextLength} gov=${persona.governanceMode.name} promptChars=${clean.length}",
            syncToDisk = true,
        )
        val toolsEnabled = chatTransientFlow.value.toolsEnabled
        val historyTurns = chatState.value.messages
            .takeLast(MAX_CHAT_HISTORY_MESSAGES)
            .mapNotNull { msg ->
                val role = when (msg.role) {
                    MessageRole.ASSISTANT -> "assistant"
                    MessageRole.SYSTEM -> "system"
                    MessageRole.TOOL -> "user"
                    MessageRole.USER -> "user"
                }
                val rawContent = if (!toolsEnabled && role == "assistant") {
                    stripPoisonedToolContent(msg.content)
                } else {
                    msg.content
                }
                val content = if (role == "assistant") {
                    com.example.ui.chat.ThinkStreamReducer.parseComplete(rawContent).visibleAnswer
                } else {
                    rawContent
                }.trim()
                if (content.isEmpty()) null else ChatTurn(role = role, content = content)
            }
        val toolsSchema = if (toolsEnabled) {
            toolRegistry?.exportOpenAiToolsSchema()?.takeIf { it.isNotBlank() && it != "[]" }
        } else {
            null
        }
        val excludedLocalTools = if (persona.isAirGapped) {
            AIR_GAPPED_EXCLUDED_TOOLS
        } else {
            emptySet()
        }
        val localToolsPrompt = if (toolsEnabled) {
            toolRegistry?.buildLocalToolSystemPrompt(excludedLocalTools).orEmpty()
        } else {
            ""
        }
        val effectiveSystemPrompt = if (targetProvider == InferenceProvider.LOCAL && localToolsPrompt.isNotBlank()) {
            listOf(persona.systemPrompt.trim(), localToolsPrompt).filter { it.isNotEmpty() }.joinToString("\n\n")
        } else {
            persona.systemPrompt
        }

        chatStreamJob?.cancel()
        outsideFetchJob?.cancel()
        chatStreamJob = viewModelScope.launch {
            chatRepository.createOrUpdateSession(
                ChatSessionEntity(id = sessionId, title = clean.take(40), personaId = persona.id),
            )
            chatRepository.appendMessage(
                ChatMessageEntity(
                    sessionId = sessionId,
                    role = MessageRole.USER,
                    content = clean,
                ),
            )
            chatTransientFlow.update {
                it.copy(
                    isStreaming = true,
                    streamingBuffer = "",
                    streamingReasoning = "",
                    isThinkingActive = false,
                    lastError = null,
                    lastFailedPrompt = null,
                    lastCitations = emptyList(),
                    isCheckingOutsideSources = false,
                    pendingToolPreview = null,
                )
            }

            // Retrieve passive local PDF passages + optional Air-Gap-gated outside lookup
            val localRetrieval = personaContextRetriever?.let { retriever ->
                runCatching { retriever.retrieve(personaId = persona.id, userQuery = clean) }.getOrNull()
            }
            val gatheredCitations = mutableListOf<com.example.core.knowledge.CitationSource>()
            localRetrieval?.citations?.let(gatheredCitations::addAll)

            val globalAirGap = isGlobalAirGapActiveProvider()
            val canOutside = outsideInfoFetcher != null &&
                com.example.core.knowledge.OutsideInfoFetcher.canFetchOutside(
                    persona = persona,
                    isGlobalAirGapActive = globalAirGap,
                    localHasStrongMatch = localRetrieval?.hasStrongMatch == true,
                )
            if (canOutside && outsideInfoFetcher != null) {
                chatTransientFlow.update { it.copy(isCheckingOutsideSources = true) }
                val job = launch {
                    val webHits = runCatching {
                        outsideInfoFetcher.fetchIfAllowed(
                            persona = persona,
                            userQuery = clean,
                            isGlobalAirGapActive = globalAirGap,
                            localHasStrongMatch = localRetrieval?.hasStrongMatch == true,
                        )
                    }.getOrDefault(emptyList())
                    gatheredCitations.addAll(webHits)
                }
                outsideFetchJob = job
                runCatching { job.join() }
                outsideFetchJob = null
                chatTransientFlow.update { it.copy(isCheckingOutsideSources = false) }
            }

            if (gatheredCitations.isNotEmpty()) {
                chatTransientFlow.update { it.copy(lastCitations = gatheredCitations.toList()) }
            }

            val customBindings = runCatching {
                personaKnowledgeDao?.getBindingsForPersona(persona.id).orEmpty()
            }.getOrDefault(emptyList())
            val enabledBuiltInTools = com.example.data.repository.PersonaCatalogRepository.parseBoundToolIds(persona.boundToolsJson)
            val bridgeToolHint = com.example.core.tools.ToolBindingRegistry.buildToolsPromptHint(
                enabledToolIds = enabledBuiltInTools,
                customBindings = customBindings,
            )
            val toneDirective = com.example.core.inference.PersonaToneTuning.buildToneDirective(persona)
            val effectiveTemp = com.example.core.inference.PersonaToneTuning.effectiveTemperature(persona)
            val effectiveMaxTokens = com.example.core.inference.PersonaToneTuning.effectiveMaxTokens(persona)
            val passiveContextBlock = com.example.core.knowledge.PersonaContextRetriever.formatPassiveContextBlock(gatheredCitations)
            val enrichedSystemPrompt = listOf(
                effectiveSystemPrompt.trim(),
                toneDirective,
                bridgeToolHint,
                passiveContextBlock,
            ).filter { it.isNotBlank() }.joinToString("\n\n")

            val buffer = StringBuilder()
            var thinkState = com.example.ui.chat.ThinkStreamReducer.initialState()
            val startMs = System.currentTimeMillis()
            var promptTokens = 0
            var genTokens = 0
            var costUsd = 0.0
            var govStatus = GovernanceStatus.BYPASSED
            var errorMessage: String? = null
            val turnId = "chat-${System.currentTimeMillis()}"
            val toolResults = mutableListOf<Pair<String, String>>()

            fun publishStreamState(tps: Float? = null) {
                val visible = com.example.ui.chat.ThinkStreamReducer.stripRawThinkTags(
                    stripStopTokens(thinkState.visibleAnswer),
                )
                val reasoning = com.example.ui.chat.ThinkStreamReducer.stripRawThinkTags(
                    stripStopTokens(thinkState.reasoningText),
                )
                chatTransientFlow.update {
                    it.copy(
                        streamingBuffer = visible,
                        streamingReasoning = reasoning,
                        isThinkingActive = thinkState.phase == com.example.ui.chat.ThinkStreamPhase.THINKING,
                        lastTokensPerSecond = tps ?: it.lastTokensPerSecond,
                    )
                }
            }

            try {
                providerRouter.routeGenerate(
                    sessionId = sessionId,
                    persona = persona,
                    request = InferenceRequest(
                        prompt = clean,
                        systemPrompt = enrichedSystemPrompt,
                        history = historyTurns,
                        toolsJsonSchema = toolsSchema,
                        temperature = effectiveTemp,
                        temperatureOverride = effectiveTemp,
                        maxTokens = effectiveMaxTokens,
                    ),
                    cloudEscalate = cloudEscalate,
                ).collect { event ->
                    when (event) {
                        is AgentEvent.TokenChunk -> {
                            buffer.append(event.text)
                            thinkState = com.example.ui.chat.ThinkStreamReducer.reduce(thinkState, event.text)
                            val elapsedSec = ((System.currentTimeMillis() - startMs).coerceAtLeast(100L)) / 1000f
                            val estTok = (buffer.length / 4f).coerceAtLeast(1f)
                            publishStreamState(tps = estTok / elapsedSec)
                        }

                        is AgentEvent.ToolCallProposal -> {
                            val outcome = forgeGateInterceptor.interceptAndExecute(
                                sessionId = sessionId,
                                turnId = turnId,
                                persona = persona,
                                proposal = event,
                                requestingProvider = targetProvider,
                                requestingModelLabel = modelLabel,
                            )
                            val (note, resultText) = when (outcome) {
                                is InterceptionOutcome.Allowed -> {
                                    govStatus = GovernanceStatus.APPROVED
                                    val detail = when (val exec = outcome.executionResult) {
                                        is ToolExecutionResult.Success -> exec.output
                                        is ToolExecutionResult.Error -> "ERROR: ${exec.message}"
                                    }
                                    "\n\n> **ForgeGate ALLOWED `${event.toolName}`:** $detail\n\n" to detail
                                }
                                is InterceptionOutcome.Blocked -> {
                                    govStatus = GovernanceStatus.DENIED
                                    "\n\n> **ForgeGate BLOCKED `${event.toolName}`:** ${outcome.reason}\n\n" to "BLOCKED: ${outcome.reason}"
                                }
                                is InterceptionOutcome.Denied -> {
                                    govStatus = GovernanceStatus.DENIED
                                    "\n\n> **ForgeGate DENIED `${event.toolName}`:** ${outcome.reason}\n\n" to "DENIED: ${outcome.reason}"
                                }
                            }
                            toolResults += event.toolName to resultText
                            buffer.append(note)
                            thinkState = com.example.ui.chat.ThinkStreamReducer.appendRawVisible(thinkState, note)
                            publishStreamState()
                        }

                        is AgentEvent.UsageMetrics -> {
                            promptTokens = event.promptTokens
                            genTokens = event.generatedTokens
                            costUsd = event.estimatedCostUsd
                            chatTransientFlow.update {
                                it.copy(
                                    lastPromptTokens = promptTokens,
                                    lastGeneratedTokens = genTokens,
                                    lastTokensPerSecond = event.tokensPerSecond,
                                )
                            }
                        }

                        is AgentEvent.GuardPaused -> {
                            errorMessage = event.reason
                        }

                        is AgentEvent.Completed -> {
                            if (!event.errorMessage.isNullOrBlank()) {
                                errorMessage = event.errorMessage
                            }
                        }
                    }
                }

                // Follow-up synthesis turn when one or more governed tool calls executed.
                if (toolResults.isNotEmpty() && errorMessage == null) {
                    val toolSummary = toolResults.joinToString("\n") { (name, result) ->
                        "Tool `$name` returned:\n$result"
                    }
                    val sanitizedVisible = com.example.ui.chat.ThinkStreamReducer
                        .stripRawThinkTags(stripStopTokens(thinkState.visibleAnswer))
                        .trim()
                    val followUpHistory = historyTurns + listOf(
                        ChatTurn(role = "user", content = clean),
                        ChatTurn(role = "assistant", content = sanitizedVisible),
                    )
                    val followUpSystemPrompt = listOf(persona.systemPrompt.trim(), toneDirective)
                        .filter { it.isNotBlank() }
                        .joinToString("\n\n")
                    providerRouter.routeGenerate(
                        sessionId = sessionId,
                        persona = persona,
                        request = InferenceRequest(
                            prompt = "Tool result:\n$toolSummary\n\nAnswer the user concisely using this result (or plainly report the error if it failed).",
                            systemPrompt = followUpSystemPrompt,
                            history = followUpHistory,
                            temperature = effectiveTemp,
                            temperatureOverride = effectiveTemp,
                            maxTokens = effectiveMaxTokens.coerceAtMost(1024),
                        ),
                        cloudEscalate = cloudEscalate,
                    ).collect { followEvent ->
                        when (followEvent) {
                            is AgentEvent.TokenChunk -> {
                                buffer.append(followEvent.text)
                                thinkState = com.example.ui.chat.ThinkStreamReducer.reduce(thinkState, followEvent.text)
                                publishStreamState()
                            }
                            is AgentEvent.UsageMetrics -> {
                                promptTokens += followEvent.promptTokens
                                genTokens += followEvent.generatedTokens
                                costUsd += followEvent.estimatedCostUsd
                                chatTransientFlow.update {
                                    it.copy(
                                        lastPromptTokens = promptTokens,
                                        lastGeneratedTokens = genTokens,
                                        lastTokensPerSecond = followEvent.tokensPerSecond,
                                    )
                                }
                            }
                            is AgentEvent.Completed -> {
                                if (!followEvent.errorMessage.isNullOrBlank()) {
                                    errorMessage = followEvent.errorMessage
                                }
                            }
                            else -> Unit
                        }
                    }
                }
            } catch (_: CancellationException) {
                if (thinkState.visibleAnswer.isEmpty() && thinkState.reasoningText.isEmpty()) {
                    val abortedText = "_Generation aborted._"
                    buffer.append(abortedText)
                    thinkState = com.example.ui.chat.ThinkStreamReducer.appendRawVisible(
                        thinkState.copy(pendingTagBuffer = ""),
                        abortedText,
                    )
                }
            } catch (t: Throwable) {
                errorMessage = "Connection or runtime error (${t.javaClass.simpleName}). Partial output preserved."
            } finally {
                val finalized = com.example.ui.chat.ThinkStreamReducer.finalize(thinkState)
                val finalVisible = com.example.ui.chat.ThinkStreamReducer
                    .stripRawThinkTags(stripStopTokens(finalized.visibleAnswer))
                    .trim()
                val finalReasoning = com.example.ui.chat.ThinkStreamReducer
                    .stripRawThinkTags(stripStopTokens(finalized.reasoningText))
                    .trim()
                // Parse optional small-model tool proposals into a confirmation card (NEVER execute silently)
                val parsedProposal = if (androidAppBridge != null && finalVisible.isNotEmpty()) {
                    com.example.core.tools.ToolCallParser.parse(finalVisible)
                        .firstNotNullOfOrNull { call -> androidAppBridge.buildPreview(call, customBindings) }
                } else {
                    null
                }
                chatTransientFlow.update {
                    it.copy(
                        isStreaming = false,
                        isCheckingOutsideSources = false,
                        streamingBuffer = "",
                        streamingReasoning = "",
                        isThinkingActive = false,
                        lastError = errorMessage,
                        lastFailedPrompt = if (errorMessage != null) clean else null,
                        pendingToolPreview = parsedProposal,
                    )
                }
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    if (finalVisible.isNotEmpty() || finalReasoning.isNotEmpty()) {
                        chatRepository.appendMessage(
                            ChatMessageEntity(
                                sessionId = sessionId,
                                role = MessageRole.ASSISTANT,
                                content = finalVisible,
                                tokenCount = genTokens.takeIf { it > 0 } ?: ((finalVisible.length + finalReasoning.length) / 4),
                                costUsd = costUsd,
                                toolCallJson = com.example.ui.chat.AssistantMessageMetadata.encodeReasoning(
                                    reasoning = finalReasoning,
                                    isUnclosed = finalized.isUnclosedAtEnd,
                                ),
                                governanceStatus = govStatus,
                            ),
                        )
                    }
                }
                refreshTelemetry()
            }
        }
    }

    fun cancelOutsideFetch() {
        outsideFetchJob?.cancel()
        outsideFetchJob = null
        chatTransientFlow.update { it.copy(isCheckingOutsideSources = false) }
    }

    fun confirmPendingToolAction(
        preview: com.example.core.tools.ToolActionPreview,
        editedFields: Map<String, String>,
    ) {
        val bridge = androidAppBridge ?: return
        val persona = resolveActivePersona()
        chatTransientFlow.update { it.copy(pendingToolPreview = null) }
        viewModelScope.launch {
            val binding = preview.bindingId?.let { id ->
                runCatching {
                    personaKnowledgeDao?.getBindingsForPersona(persona.id)?.firstOrNull { it.bindingId == id }
                }.getOrNull()
            }
            val result = bridge.executeConfirmedAction(
                preview = preview,
                editedFields = editedFields,
                persona = persona,
                isGlobalAirGapActive = isGlobalAirGapActiveProvider(),
                customBinding = binding,
            )
            when (result) {
                is com.example.core.tools.ToolBridgeExecutionResult.Success -> _messages.emit(result.message)
                is com.example.core.tools.ToolBridgeExecutionResult.Blocked -> _messages.emit(result.reason)
                is com.example.core.tools.ToolBridgeExecutionResult.Error -> _messages.emit(result.message)
            }
        }
    }

    fun dismissPendingToolAction() {
        chatTransientFlow.update { it.copy(pendingToolPreview = null) }
    }

    fun clonePersona(source: PersonaEntity) {
        viewModelScope.launch {
            val cloned = personaCatalogRepository?.clonePersona(source) ?: return@launch
            _messages.emit("Cloned '${cloned.name}'.")
        }
    }

    fun updatePersonaTone(persona: PersonaEntity, sarcasm: Float, verbosity: Float, chaos: Float) {
        personaToneDebouncer.schedule(persona.id, sarcasm, verbosity, chaos)
    }

    fun schedulePersonaTone(persona: PersonaEntity, sarcasm: Float, verbosity: Float, chaos: Float) {
        personaToneDebouncer.schedule(persona.id, sarcasm, verbosity, chaos)
    }

    fun flushPersonaTone(personaId: String? = null) {
        personaToneDebouncer.flushNow(personaId)
    }

    fun updatePersonaOutsideFetch(personaId: String, allow: Boolean, mode: String) {
        viewModelScope.launch {
            personaCatalogRepository?.updateOutsideFetchConfig(personaId, allow, mode)
        }
    }

    fun togglePersonaBoundTool(persona: PersonaEntity, toolId: String, enabled: Boolean) {
        viewModelScope.launch {
            val current = com.example.data.repository.PersonaCatalogRepository.parseBoundToolIds(persona.boundToolsJson).toMutableSet()
            if (enabled) current.add(toolId) else current.remove(toolId)
            personaCatalogRepository?.updateBoundTools(persona.id, current.toList())
        }
    }

    fun observeDocumentsForPersona(personaId: String) =
        personaKnowledgeDao?.observeDocumentsForPersona(personaId)

    fun deletePersonaDocument(doc: com.example.data.local.entity.PersonaDocumentEntity) {
        val dao = personaKnowledgeDao ?: return
        viewModelScope.launch {
            com.example.core.knowledge.PdfIngestionWorker.deleteDocumentAndFiles(dao, doc.docId)
            _messages.emit("Deleted '${doc.displayName}'.")
        }
    }

    fun addCustomToolBinding(
        binding: com.example.data.local.entity.PersonaToolBindingEntity,
        rawHeaderName: String,
        rawHeaderValue: String,
    ) {
        val dao = personaKnowledgeDao ?: return
        viewModelScope.launch {
            val encrypted = if (rawHeaderName.isNotBlank() && rawHeaderValue.isNotBlank() && toolBindingRegistry != null) {
                toolBindingRegistry.encryptHeadersMap(mapOf(rawHeaderName to rawHeaderValue))
            } else {
                ""
            }
            dao.upsertBinding(binding.copy(encryptedHeadersJson = encrypted))
            _messages.emit("Saved tool binding '${binding.displayName}'.")
        }
    }

    fun deleteCustomToolBinding(binding: com.example.data.local.entity.PersonaToolBindingEntity) {
        val dao = personaKnowledgeDao ?: return
        viewModelScope.launch {
            dao.deleteBindingById(binding.bindingId)
            _messages.emit("Deleted tool binding '${binding.displayName}'.")
        }
    }

    fun abortChatStreaming() {
        chatStreamJob?.cancel()
        providerRouter.abortAll()
        chatTransientFlow.update { it.copy(isStreaming = false) }
    }

    fun retryLastChatMessage() {
        val prompt = chatTransientFlow.value.lastFailedPrompt ?: return
        chatTransientFlow.update { it.copy(lastError = null, lastFailedPrompt = null) }
        sendChatMessage(prompt)
    }

    fun escalateCloudAndRetry() {
        val persona = resolveActivePersona()
        if (persona.isAirGapped) {
            viewModelScope.launch { _messages.emit("Persona '${persona.name}' is Air-Gapped.") }
            return
        }
        chatTransientFlow.update { it.copy(cloudEscalate = true, lastError = null) }
        val prompt = chatTransientFlow.value.lastFailedPrompt
        if (!prompt.isNullOrBlank()) {
            chatTransientFlow.update { it.copy(lastFailedPrompt = null) }
            sendChatMessage(prompt)
        }
    }

    fun onLowMemoryTrim(isCritical: Boolean = false) {
        val streaming = chatTransientFlow.value.isStreaming
        com.example.core.diagnostics.CrashReporter.breadcrumb(
            "app.low_memory_trim critical=$isCritical streaming=$streaming",
            syncToDisk = true,
        )
        chatTransientFlow.update { it.copy(isLowMemoryWarning = true) }
        if (isCritical) {
            if (streaming) {
                abortChatStreaming()
                chatTransientFlow.update {
                    it.copy(lastError = "Paused local generation due to critical low memory.")
                }
            }
            viewModelScope.launch(Dispatchers.IO) {
                providerRouter.unloadLocalModel()
            }
        }
        refreshTelemetry()
    }

    fun buildLiveDiagnosticReport(): String {
        val persona = resolveActivePersona()
        val activeModelId = chatTransientFlow.value.activeLocalModelId ?: lastUsedLocalModelId ?: "auto"
        val personaSummary = "${persona.name} (provider=${persona.preferredProvider.name}, activeModelId=$activeModelId, ctx=${persona.contextLength}, gov=${persona.governanceMode.name}, airGapped=${persona.isAirGapped})"
        val models = uiState.value.allModels.map { m ->
            val file = java.io.File(
                storageManager.modelsDirectory,
                com.example.data.worker.ModelDownloadWorker.sanitizeFileName(m.fileName),
            )
            com.example.core.diagnostics.DiagnosticModelInfo(
                id = m.id,
                name = m.name,
                fileName = m.fileName,
                status = m.status.name,
                filePath = if (file.exists()) file.absolutePath else m.localPath,
            )
        }
        return com.example.core.diagnostics.CrashReporter.buildDiagnosticReport(
            hardwareProfile = uiState.value.hardwareProfile,
            activePersonaSummary = personaSummary,
            models = models,
        )
    }

    // --- Portable JSON Export / Import ---

    fun buildPersonasExportJson(): String {
        return PersonaPortability.exportToJson(
            personas = uiState.value.personas,
            toolRules = uiState.value.policyRules,
        )
    }

    fun showExportPreview() {
        _exportPreviewJson.value = buildPersonasExportJson()
    }

    fun clearExportPreview() {
        _exportPreviewJson.value = null
    }

    fun importPersonasJson(rawJson: String) {
        viewModelScope.launch {
            when (val result = PersonaPortability.importFromJson(rawJson)) {
                is PersonaImportResult.Success -> {
                    result.bundle.personas.forEach { personaRepository.upsertPersona(it) }
                    result.bundle.toolRules.forEach { policyRuleRepository.upsertRule(it) }
                    auditLogRepository.appendEntry(
                        sessionId = ModelStorageManager.SYSTEM_SESSION_ID,
                        toolName = "persona.import_json",
                        argumentsJson = """{"personas":${result.bundle.personas.size},"rules":${result.bundle.toolRules.size}}""",
                        policyDecision = PolicyDecision.ALLOW,
                        userApproved = true,
                    )
                    _messages.emit("Imported ${result.bundle.personas.size} personas and ${result.bundle.toolRules.size} tool rules.")
                    verifyAuditChain()
                }
                is PersonaImportResult.Error -> {
                    _messages.emit("Import failed: ${result.message}")
                }
            }
        }
    }

    fun refreshWorkspaceFileCount() {
        val sources = discoverGitHubSources()
        _gitHubPushSources.value = sources
        _workspaceFileCount.value = sources.firstOrNull()?.fileCount
            ?: gitHubPushClient?.listWorkspaceFiles()?.size
            ?: 0
    }

    private suspend fun persistGitHubConfig(
        ownerRepo: String,
        branch: String,
        subdir: String,
        token: String,
    ): Result<GitHubPushConfig> {
        val store = gitHubCredentialStore
            ?: return Result.failure(IllegalStateException("GitHub credential store unavailable."))
        return withContext(Dispatchers.IO) {
            store.saveConfig(
                ownerRepo = ownerRepo,
                branch = branch,
                remoteSubdir = subdir,
                personalAccessToken = token.ifBlank { null },
            ).onSuccess { cfg ->
                _gitHubConfig.value = cfg
                auditLogRepository.appendEntry(
                    sessionId = ModelStorageManager.SYSTEM_SESSION_ID,
                    toolName = "github.config.save",
                    argumentsJson = org.json.JSONObject()
                        .put("repo", cfg.ownerRepo)
                        .put("branch", cfg.branch)
                        .toString(),
                    policyDecision = PolicyDecision.ALLOW,
                    userApproved = true,
                )
                verifyAuditChain()
            }
        }
    }

    fun saveGitHubConfig(ownerRepo: String, branch: String, subdir: String, token: String) {
        viewModelScope.launch {
            val res = persistGitHubConfig(ownerRepo, branch, subdir, token)
            res.onSuccess { cfg ->
                _gitHubLastResult.value = GitHubPushResult(
                    success = true,
                    message = "Saved GitHub config for ${cfg.ownerRepo}@${cfg.branch}.",
                    repoUrl = "https://github.com/${cfg.ownerRepo}",
                )
                refreshWorkspaceFileCount()
            }.onFailure { err ->
                _gitHubLastResult.value = GitHubPushResult(false, err.message ?: "Invalid GitHub configuration.")
            }
        }
    }

    fun clearGitHubToken() {
        val store = gitHubCredentialStore ?: return
        store.clearToken()
        _gitHubConfig.value = store.config.value
        _gitHubLastResult.value = GitHubPushResult(true, "Cleared encrypted GitHub PAT.")
    }

    fun testGitHubAccess(
        ownerRepo: String? = null,
        branch: String? = null,
        subdir: String? = null,
        token: String? = null,
    ) {
        val store = gitHubCredentialStore ?: return
        val client = gitHubPushClient ?: return
        viewModelScope.launch {
            _gitHubBusy.value = true
            val cfgResult = if (ownerRepo != null) {
                persistGitHubConfig(
                    ownerRepo = ownerRepo,
                    branch = branch.orEmpty().ifBlank { "main" },
                    subdir = subdir.orEmpty(),
                    token = token.orEmpty(),
                )
            } else {
                Result.success(store.config.value)
            }
            val cfg = cfgResult.getOrElse { err ->
                val fail = GitHubPushResult(false, err.message ?: "Invalid GitHub configuration.")
                _gitHubLastResult.value = fail
                _gitHubBusy.value = false
                _messages.emit(fail.message)
                return@launch
            }
            val result = client.testRepositoryAccess(cfg, store.getToken())
            _gitHubLastResult.value = result
            _gitHubBusy.value = false
            _messages.emit(result.message)
        }
    }

    fun pushWorkspaceToGitHub(
        commitMessage: String,
        includePersonaBundle: Boolean,
        ownerRepo: String? = null,
        branch: String? = null,
        subdir: String? = null,
        token: String? = null,
        sourceId: String? = null,
    ) {
        val store = gitHubCredentialStore ?: return
        val client = gitHubPushClient ?: return
        viewModelScope.launch {
            _gitHubBusy.value = true
            val cfgResult = if (ownerRepo != null) {
                persistGitHubConfig(
                    ownerRepo = ownerRepo,
                    branch = branch.orEmpty().ifBlank { "main" },
                    subdir = subdir.orEmpty(),
                    token = token.orEmpty(),
                )
            } else {
                Result.success(store.config.value)
            }
            val cfg = cfgResult.getOrElse { err ->
                val fail = GitHubPushResult(false, err.message ?: "Invalid GitHub configuration.")
                _gitHubLastResult.value = fail
                _gitHubBusy.value = false
                _messages.emit(fail.message)
                return@launch
            }

            refreshWorkspaceFileCount()
            val selectedDir = sourceId?.let { id ->
                _gitHubPushSources.value.firstOrNull { it.id == id }?.directory
            } ?: client.rootDirectory

            val extras = if (includePersonaBundle) {
                listOf(
                    GitHubFilePayload(
                        relativePath = "forgepal-personas.json",
                        contentBytes = buildPersonasExportJson().toByteArray(Charsets.UTF_8),
                    ),
                )
            } else {
                emptyList()
            }
            val result = client.pushProject(
                config = cfg,
                token = store.getToken(),
                commitMessage = commitMessage,
                extraFiles = extras,
                sourceDirectory = selectedDir,
            )
            _gitHubLastResult.value = result
            _gitHubBusy.value = false
            refreshWorkspaceFileCount()
            auditLogRepository.appendEntry(
                sessionId = ModelStorageManager.SYSTEM_SESSION_ID,
                toolName = "github.push",
                argumentsJson = org.json.JSONObject()
                    .put("repo", cfg.ownerRepo)
                    .put("branch", cfg.branch)
                    .put("files", result.pushedFileCount)
                    .put("success", result.success)
                    .toString(),
                policyDecision = if (result.success) PolicyDecision.ALLOW else PolicyDecision.BLOCK,
                userApproved = true,
            )
            verifyAuditChain()
            _messages.emit(result.message)
        }
    }

    override fun onCleared() {
        val pendingSnapshot = personaToneDebouncer.pendingByPersona.value
        if (pendingSnapshot.isNotEmpty() && personaCatalogRepository != null) {
            val repo = personaCatalogRepository
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                pendingSnapshot.forEach { (personaId, values) ->
                    runCatching {
                        repo.updateToneSliders(personaId, values.sarcasm, values.verbosity, values.chaos)
                    }
                }
            }
        }
        chatStreamJob?.cancel()
        providerRouter.abortAll()
        voiceSessionManager.stopSession()
        super.onCleared()
    }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ForgePalViewModel(
                hardwareProfiler = container.hardwareProfiler,
                catalogRepository = container.modelCatalogRepository,
                storageManager = container.modelStorageManager,
                personaRepository = container.personaRepository,
                auditLogRepository = container.auditLogRepository,
                credentialStore = container.credentialStore,
                cloudEngine = container.cloudEngine,
                providerRouter = container.providerRouter,
                policyRuleRepository = container.policyRuleRepository,
                forgeGateInterceptor = container.forgeGateInterceptor,
                voiceSessionManager = container.voiceSessionManager,
                voicePackManager = container.voicePackManager,
                localApiServer = container.localApiServer,
                chatRepository = container.chatRepository,
                hfUrlResolver = container.hfUrlResolver,
                toolRegistry = container.toolRegistry,
                onActivePersonaChanged = {
                    container.selectedPersonaId = it
                    container.lastUsedPersonaId = it
                },
                initialActivePersonaId = container.lastUsedPersonaId,
                initialLastUsedLocalModelId = container.lastUsedLocalModelId,
                onLastUsedModelChanged = { provider, localModelId, cloudProfileId ->
                    container.lastUsedProvider = provider.name
                    if (!localModelId.isNullOrBlank()) {
                        container.lastUsedLocalModelId = localModelId
                    }
                    if (!cloudProfileId.isNullOrBlank()) {
                        container.lastUsedCloudProfileId = cloudProfileId
                    }
                },
                gitHubCredentialStore = container.gitHubCredentialStore,
                gitHubPushClient = container.gitHubPushClient,
                personaCatalogRepository = container.personaCatalogRepository,
                personaKnowledgeDao = container.personaKnowledgeDao,
                personaContextRetriever = container.personaContextRetriever,
                outsideInfoFetcher = container.outsideInfoFetcher,
                toolBindingRegistry = container.toolBindingRegistry,
                androidAppBridge = container.androidAppBridge,
                isGlobalAirGapActiveProvider = { container.isGlobalAirGapActive() },
            ) as T
        }
    }

    companion object {
        private const val MAX_CHAT_HISTORY_MESSAGES = 16
        private val AIR_GAPPED_EXCLUDED_TOOLS = setOf("web_search", "http_webhook", "github_push")
        private val LEAKED_STOP_TOKENS = listOf(
            "<end_of_turn>",
            "<|im_end|>",
            "<|eot_id|>",
            "<|end|>",
            "</s>",
        )

        internal fun stripStopTokens(text: String): String {
            var cleaned = text
            LEAKED_STOP_TOKENS.forEach { token ->
                if (cleaned.contains(token)) {
                    cleaned = cleaned.replace(token, "")
                }
            }
            return cleaned
        }

        internal fun stripPoisonedToolContent(text: String): String {
            val lower = text.lowercase()
            val isLegacyToolLeak = lower.contains("\"tool\":\"local_file_rw\"") ||
                lower.contains("escapes workspace sandbox") ||
                lower.contains("workspace sandbox") ||
                lower.contains("path escape limitations") ||
                lower.contains("forgepal's secure confines")
            if (isLegacyToolLeak) return ""
            return text.lineSequence()
                .filterNot { it.trimStart().startsWith("> **ForgeGate ") }
                .joinToString("\n")
                .trim()
        }
    }
}
