package com.example

import android.app.Application
import android.content.Context
import android.os.Build
import java.io.File
import com.example.core.hardware.DeviceHardwareProfiler
import com.example.data.local.ForgePalDatabase
import com.example.data.repository.AuditLogRepository
import com.example.data.repository.ChatRepository
import com.example.data.repository.ModelCatalogRepository
import com.example.data.repository.ModelStorageManager
import com.example.data.repository.PersonaRepository
import com.example.data.repository.PolicyRuleRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val database: ForgePalDatabase = ForgePalDatabase.getInstance(appContext)
    val modelCatalogRepository = ModelCatalogRepository(database.modelDao())
    val hfUrlResolver = com.example.data.remote.HuggingFaceUrlResolver()
    val personaRepository = PersonaRepository(database.personaDao())
    val chatRepository = ChatRepository(database.chatDao())
    val auditLogRepository = AuditLogRepository(database.auditLogDao())
    val modelStorageManager = ModelStorageManager(
        context = appContext,
        catalogRepository = modelCatalogRepository,
        auditLogRepository = auditLogRepository,
    )
    val hardwareProfiler = DeviceHardwareProfiler(
        context = appContext,
        modelsDirectoryProvider = { modelStorageManager.modelsDirectory },
    )
    val localLlamaEngine = com.example.core.inference.LocalLlamaEngine(
        hardwareProfiler = { hardwareProfiler.captureProfile() },
    )
    val credentialStore = com.example.core.security.ApiCredentialStore(context = appContext)
    val cloudEngine = com.example.core.inference.OpenRouterCloudEngine(
        profileProvider = { credentialStore.getActiveProfile() },
    )
    private val selectionPrefs = appContext.getSharedPreferences(PREFS_SELECTION, Context.MODE_PRIVATE)

    var lastUsedPersonaId: String?
        get() = selectionPrefs.getString(KEY_LAST_PERSONA_ID, null)?.takeIf { it.isNotBlank() }
        set(value) { selectionPrefs.edit().putString(KEY_LAST_PERSONA_ID, value).apply() }

    var lastUsedLocalModelId: String?
        get() = selectionPrefs.getString(KEY_LAST_LOCAL_MODEL_ID, null)?.takeIf { it.isNotBlank() }
        set(value) { selectionPrefs.edit().putString(KEY_LAST_LOCAL_MODEL_ID, value).apply() }

    var lastUsedCloudProfileId: String?
        get() = selectionPrefs.getString(KEY_LAST_CLOUD_PROFILE_ID, null)?.takeIf { it.isNotBlank() }
        set(value) { selectionPrefs.edit().putString(KEY_LAST_CLOUD_PROFILE_ID, value).apply() }

    var lastUsedProvider: String?
        get() = selectionPrefs.getString(KEY_LAST_PROVIDER, null)?.takeIf { it.isNotBlank() }
        set(value) { selectionPrefs.edit().putString(KEY_LAST_PROVIDER, value).apply() }

    var experienceMode: String
        get() = selectionPrefs.getString(KEY_EXPERIENCE_MODE, "EVERYDAY") ?: "EVERYDAY"
        set(value) { selectionPrefs.edit().putString(KEY_EXPERIENCE_MODE, value).apply() }

    var starterOnboardingDismissed: Boolean
        get() = selectionPrefs.getBoolean(KEY_STARTER_ONBOARDING_DISMISSED, false)
        set(value) { selectionPrefs.edit().putBoolean(KEY_STARTER_ONBOARDING_DISMISSED, value).apply() }

    val personaKnowledgeDao = database.personaKnowledgeDao()
    val personaCatalogRepository = com.example.data.repository.PersonaCatalogRepository(
        context = appContext,
        personaDao = database.personaDao(),
    )
    val personaContextRetriever = com.example.core.knowledge.PersonaContextRetriever(
        knowledgeDao = personaKnowledgeDao,
    )
    val outsideInfoFetcher = com.example.core.knowledge.OutsideInfoFetcher()
    val toolBindingRegistry = com.example.core.tools.ToolBindingRegistry()
    val androidAppBridge = com.example.core.tools.AndroidAppBridge(
        context = appContext,
        knowledgeDao = personaKnowledgeDao,
        registry = toolBindingRegistry,
    )

    /**
     * Reads ForgeIsolatedStore's Air-Gap / Hybrid state without eagerly initializing
     * EncryptedSharedPreferences or TheForgeModule on startup.
     */
    fun isGlobalAirGapActive(): Boolean {
        val gatePrefs = appContext.getSharedPreferences(
            com.chumpautomation.forgepal.theforge.data.ForgeIsolatedStore.GATE_PREFS_NAME,
            Context.MODE_PRIVATE,
        )
        val enabled = gatePrefs.getBoolean("is_enabled", false)
        val version = gatePrefs.getInt("disclaimer_accepted_version", 0)
        val provider = gatePrefs.getString("active_provider", "LOCAL_ONLY") ?: "LOCAL_ONLY"
        return !(enabled && version >= 1 && provider != "LOCAL_ONLY")
    }

    val providerRouter = com.example.core.inference.ModelProviderRouter(
        localEngine = localLlamaEngine,
        cloudEngine = cloudEngine,
        credentialStore = credentialStore,
        auditLogRepository = auditLogRepository,
        localModelResolver = { persona ->
            val models = modelCatalogRepository.models.first()
            val dir = modelStorageManager.modelsDirectory
            fun fileFor(model: com.example.data.local.entity.ModelEntity): java.io.File? =
                java.io.File(dir, com.example.data.worker.ModelDownloadWorker.sanitizeFileName(model.fileName))
                    .takeIf { it.exists() && it.isFile && it.length() > 0L }

            val preferredId = persona.modelId ?: lastUsedLocalModelId
            if (!preferredId.isNullOrBlank()) {
                models.firstOrNull { it.id == preferredId }?.let(::fileFor)
            } else {
                lastUsedLocalModelId?.let { id -> models.firstOrNull { it.id == id }?.let(::fileFor) }
                    ?: models.firstOrNull { it.status == com.example.data.local.entity.ModelStatus.READY }
                        ?.let(::fileFor)
                    ?: models.firstNotNullOfOrNull(::fileFor)
            }
        },
    )
    @Volatile
    var selectedPersonaId: String? = lastUsedPersonaId

    val workspaceDirectory: java.io.File = java.io.File(appContext.filesDir, "forgepal_workspace").apply {
        if (!exists()) mkdirs()
    }
    val gitHubCredentialStore = com.example.core.github.GitHubCredentialStore(context = appContext)
    val gitHubPushClient = com.example.core.github.GitHubPushClient(workspaceRoot = workspaceDirectory)
    val policyRuleRepository = PolicyRuleRepository(database.policyRuleDao())
    val toolRegistry = com.example.core.governance.ToolRegistry(
        listOf(
            com.example.core.governance.CalculatorTool(),
            com.example.core.governance.WebSearchTool(),
            com.example.core.governance.LocalFileReadWriteTool(appContext),
            com.example.core.governance.HttpWebhookTool(),
            com.example.core.governance.DeviceClipboardTool(appContext),
            com.example.core.github.GitHubPushTool(gitHubCredentialStore, gitHubPushClient),
        ),
    )
    val forgeGateInterceptor = com.example.core.governance.ForgeGateInterceptor(
        toolRegistry = toolRegistry,
        policyRuleRepository = policyRuleRepository,
        auditLogRepository = auditLogRepository,
        localEngine = localLlamaEngine,
        cloudEngine = cloudEngine,
    )
    val voiceSessionManager = com.example.core.voice.VoiceSessionManager(
        context = appContext,
        providerRouter = providerRouter,
        forgeGateInterceptor = forgeGateInterceptor,
        enablePlatformSttFallback = true,
    )
    val voicePackManager = com.example.core.voice.VoicePackManager(
        context = appContext,
        onDownloadError = { msg -> modelStorageManager.emitDownloadError(msg) },
    )
    val localApiServer = com.example.core.server.LocalApiServer(
        context = appContext,
        modelsProvider = { modelCatalogRepository.models.first() },
        activePersonaProvider = {
            val all = personaRepository.personas.first()
            val sel = selectedPersonaId
            all.firstOrNull { it.id == sel } ?: all.firstOrNull()
        },
        providerRouter = providerRouter,
        forgeGateInterceptor = forgeGateInterceptor,
        toolRegistry = toolRegistry,
    )

    private val theForgeLazy = lazy {
        com.chumpautomation.forgepal.theforge.TheForgeModule(
            context = appContext,
            localLlamaEngine = localLlamaEngine,
            modelCatalogRepository = modelCatalogRepository,
            modelStorageManager = modelStorageManager,
            gitHubCredentialStore = gitHubCredentialStore,
            orchestratorDao = database.forgeOrchestratorDao(),
            apiCredentialStore = credentialStore,
        )
    }

    val theForge: com.chumpautomation.forgepal.theforge.TheForgeModule
        get() = theForgeLazy.value

    fun teardownTheForgeIfInitialized() {
        if (theForgeLazy.isInitialized()) {
            theForgeLazy.value.teardownOnShutdown()
        }
    }

    companion object {
        private const val PREFS_SELECTION = "forgepal_selection"
        private const val KEY_LAST_PERSONA_ID = "last_used_persona_id"
        private const val KEY_LAST_LOCAL_MODEL_ID = "last_used_local_model_id"
        private const val KEY_LAST_CLOUD_PROFILE_ID = "last_used_cloud_profile_id"
        private const val KEY_LAST_PROVIDER = "last_used_provider"
        private const val KEY_EXPERIENCE_MODE = "experience_mode"
        private const val KEY_STARTER_ONBOARDING_DISMISSED = "starter_onboarding_dismissed"
    }
}

class ForgePalApp : Application() {
    private var _container: AppContainer? = null
    val container: AppContainer
        get() = checkNotNull(_container) {
            "AppContainer is unavailable in the isolated :compiler process."
        }

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        com.example.core.diagnostics.CrashReporter.install(this)
        if (isCompilerProcess(this)) {
            return
        }
        com.example.data.worker.ModelDownloadWorker.createNotificationChannel(this)
        com.example.core.voice.VoiceSessionService.createNotificationChannel(this)
        val initialized = AppContainer(this)
        _container = initialized
        appScope.launch {
            initialized.modelCatalogRepository.ensureDefaultCatalogSeeded()
            initialized.personaRepository.ensureDefaultPersonasSeeded()
            initialized.personaCatalogRepository.ensureCatalogSeeded()
            initialized.policyRuleRepository.ensureDefaultRulesSeeded()
        }
    }

    companion object {
        const val COMPILER_PROCESS_SUFFIX = ":compiler"

        fun currentProcessName(context: Context): String {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { Application.getProcessName() }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { return it }
            }
            val cmdline = runCatching {
                File("/proc/self/cmdline").readText(Charsets.UTF_8).trimEnd('\u0000').trim()
            }.getOrNull()
            return cmdline?.takeIf { it.isNotBlank() } ?: context.packageName
        }

        fun isCompilerProcessName(processName: String?): Boolean =
            processName?.endsWith(COMPILER_PROCESS_SUFFIX) == true

        fun isCompilerProcess(context: Context): Boolean =
            isCompilerProcessName(currentProcessName(context))
    }
}
