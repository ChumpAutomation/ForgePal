package com.chumpautomation.forgepal.theforge

import android.content.Context
import com.chumpautomation.forgepal.theforge.compiler.ApkCompilerClient
import com.chumpautomation.forgepal.theforge.compiler.CompilerBuildRequest
import com.chumpautomation.forgepal.theforge.compiler.CompilerToolchainManager
import com.chumpautomation.forgepal.theforge.compiler.ForgeZipExporter
import com.chumpautomation.forgepal.theforge.compiler.ReleaseKeystoreStore
import com.chumpautomation.forgepal.theforge.data.ForgeIsolatedStore
import com.chumpautomation.forgepal.theforge.data.ForgeWorkspaceStorage
import com.chumpautomation.forgepal.theforge.engine.ForgeEngine
import com.chumpautomation.forgepal.theforge.network.ForgeCloudClient
import com.chumpautomation.forgepal.theforge.orchestrator.CompileTransportDispatcher
import com.chumpautomation.forgepal.theforge.orchestrator.CompilerDiagnosticParser
import com.chumpautomation.forgepal.theforge.orchestrator.ForgeOrchestrator
import com.chumpautomation.forgepal.theforge.orchestrator.ForgeRoleBackendRouter
import com.chumpautomation.forgepal.theforge.orchestrator.OrchestratorCompileResult
import com.chumpautomation.forgepal.theforge.orchestrator.SigningMode
import com.chumpautomation.forgepal.theforge.sandbox.ByoSandboxClient
import com.chumpautomation.forgepal.theforge.sandbox.ByoSandboxStore
import com.chumpautomation.forgepal.theforge.verify.ForgeVerifyRunner
import com.chumpautomation.forgepal.theforge.verify.VerifyOutcome
import com.chumpautomation.forgepal.theforge.verify.VerifyTransport
import com.example.core.github.GitHubCredentialStore
import com.example.core.github.GitHubPushClient
import com.example.core.inference.AgentEvent
import com.example.core.inference.InferenceRequest
import com.example.core.inference.LocalLlamaEngine
import com.example.core.security.ApiCredentialStore
import com.example.data.local.dao.ForgeOrchestratorDao
import com.example.data.local.entity.ModelEntity
import com.example.data.local.entity.ModelStatus
import com.example.data.repository.ModelCatalogRepository
import com.example.data.repository.ModelStorageManager
import com.example.data.worker.ModelDownloadWorker
import kotlinx.coroutines.flow.first
import java.io.File
import java.util.UUID

class TheForgeModule(
    context: Context,
    private val localLlamaEngine: LocalLlamaEngine,
    private val modelCatalogRepository: ModelCatalogRepository,
    private val modelStorageManager: ModelStorageManager,
    private val gitHubCredentialStore: GitHubCredentialStore,
    private val orchestratorDao: ForgeOrchestratorDao? = null,
    private val apiCredentialStore: ApiCredentialStore? = null,
) {
    private val appContext = context.applicationContext

    @Volatile
    private var cloudClientRef: ForgeCloudClient? = null

    val store: ForgeIsolatedStore = ForgeIsolatedStore(
        context = appContext,
        onDisableTeardown = {
            cloudClientRef?.teardown()
        },
    )

    val cloudClient: ForgeCloudClient = ForgeCloudClient(store).also {
        cloudClientRef = it
    }

    val storage: ForgeWorkspaceStorage = ForgeWorkspaceStorage(appContext.filesDir)

    val toolchainManager: CompilerToolchainManager = CompilerToolchainManager(appContext)

    val byoSandboxStore: ByoSandboxStore = ByoSandboxStore(appContext)

    val byoSandboxClient: ByoSandboxClient = ByoSandboxClient(
        gateStore = store,
        sandboxStore = byoSandboxStore,
        storage = storage,
        toolchainManager = toolchainManager,
        stagingRootDir = File(appContext.cacheDir, "sandbox_bootstrap"),
    )

    val releaseKeystoreStore: ReleaseKeystoreStore = ReleaseKeystoreStore(appContext)

    val compilerClient: ApkCompilerClient = ApkCompilerClient(appContext)

    val zipExporter: ForgeZipExporter = ForgeZipExporter

    val verifyRunner: ForgeVerifyRunner = ForgeVerifyRunner(
        context = appContext,
        storage = storage,
        store = store,
        onGitHubPushAndDispatch = { workspaceTree, buildCommand ->
            pushWorkspaceForActions(workspaceTree = workspaceTree, buildCommand = buildCommand)
        },
        onOnDeviceCompile = { workspaceId, contract ->
            val outDir = File(appContext.cacheDir, "apks").apply { mkdirs() }
            val buildId = UUID.randomUUID().toString()
            val outApk = File(outDir, "${workspaceId}-${buildId.take(8)}.apk")
            val res = compilerClient.compile(
                request = CompilerBuildRequest(
                    buildId = buildId,
                    workspaceDir = storage.getTreeDirectory(workspaceId).absolutePath,
                    outputApkPath = outApk.absolutePath,
                    applicationId = contract.applicationId ?: "com.example.${workspaceId.filter { it.isLetterOrDigit() }.lowercase().ifBlank { "app" }}",
                    minSdk = contract.minSdk,
                    targetSdk = contract.targetSdk,
                    composeEnabled = contract.composeEnabled,
                    signingMode = SigningMode.DEBUG_AUTO,
                ),
                onProgress = { _, _, _, _ -> },
                onLogLine = { _, _ -> },
            )
            storage.saveBuildErrors(workspaceId, res.rawLog.ifBlank { res.errorSummary.orEmpty() })
            VerifyOutcome(res.success, res.exitCode, res.rawLog.ifBlank { res.errorSummary.orEmpty() }, VerifyTransport.ON_DEVICE_COMPILER)
        },
        onByoSandboxCompile = { workspaceId, _ ->
            val outDir = File(appContext.cacheDir, "apks").apply { mkdirs() }
            val res = byoSandboxClient.runRemoteBuild(
                workspaceId = workspaceId,
                signingMode = SigningMode.DEBUG_AUTO,
                outputDir = outDir,
                onProgress = { _, _ -> },
                onLogLine = { _, _ -> },
            )
            storage.saveBuildErrors(workspaceId, res.rawLog)
            VerifyOutcome(res.success, res.exitCode, res.rawLog, VerifyTransport.BYO_REMOTE_SANDBOX)
        },
    )

    val engine: ForgeEngine = ForgeEngine(
        store = store,
        storage = storage,
        cloudClient = cloudClient,
        verifyRunner = verifyRunner,
        localGgufGenerate = { systemPrompt, userPrompt, maxTokens ->
            runLocalGgufInference(
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                maxTokens = maxTokens,
            )
        },
    )

    val roleBackendRouter: ForgeRoleBackendRouter = ForgeRoleBackendRouter(
        store = store,
        cloudClient = cloudClient,
        apiCredentialStore = apiCredentialStore,
        localGgufGenerate = { _, systemPrompt, userPrompt, maxTokens ->
            runLocalGgufInference(
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                maxTokens = maxTokens,
            )
        },
    )

    private val compileDispatcher: CompileTransportDispatcher = CompileTransportDispatcher { req, onProgress, onLogLine ->
        val treeDir = storage.getTreeDirectory(req.workspaceId)
        val outDir = File(appContext.cacheDir, "apks").apply { mkdirs() }
        val contract = storage.loadContract(req.workspaceId)
        when (req.transport) {
            VerifyTransport.ON_DEVICE_COMPILER -> {
                val outApk = File(outDir, "${req.workspaceId}-a${req.attemptNumber}.apk")
                val res = compilerClient.compile(
                    request = CompilerBuildRequest(
                        buildId = "${req.runId.take(8)}-${req.attemptNumber}",
                        workspaceDir = treeDir.absolutePath,
                        outputApkPath = outApk.absolutePath,
                        applicationId = contract?.applicationId ?: "com.example.${req.workspaceId.filter { it.isLetterOrDigit() }.lowercase().ifBlank { "app" }}",
                        minSdk = contract?.minSdk ?: 26,
                        targetSdk = contract?.targetSdk ?: 36,
                        composeEnabled = contract?.composeEnabled ?: true,
                        signingMode = req.signingMode,
                    ),
                    onProgress = { stageIdx, totalStages, stageName, msg ->
                        val pct = ((stageIdx - 1).coerceAtLeast(0) * 100) / totalStages.coerceAtLeast(1)
                        onProgress(pct, "[$stageName] $msg")
                    },
                    onLogLine = onLogLine,
                )
                OrchestratorCompileResult(
                    success = res.success,
                    exitCode = res.exitCode,
                    rawLog = res.rawLog.ifBlank { res.errorSummary.orEmpty() },
                    outputApkPath = res.apkPath,
                    diagnostics = res.diagnostics.ifEmpty {
                        CompilerDiagnosticParser.parse(res.rawLog.ifBlank { res.errorSummary.orEmpty() }, treeDir)
                    },
                )
            }
            VerifyTransport.BYO_REMOTE_SANDBOX -> {
                byoSandboxClient.runRemoteBuild(
                    workspaceId = req.workspaceId,
                    signingMode = req.signingMode,
                    outputDir = outDir,
                    onProgress = onProgress,
                    onLogLine = onLogLine,
                )
            }
            else -> {
                val fallbackContract = contract ?: return@CompileTransportDispatcher OrchestratorCompileResult(
                    success = false,
                    exitCode = -1,
                    rawLog = "Missing contract.json for workspace ${req.workspaceId}.",
                )
                val outcome = verifyRunner.verifyWorkspace(req.workspaceId, fallbackContract, req.transport)
                onLogLine(outcome.rawLog, !outcome.success)
                OrchestratorCompileResult(
                    success = outcome.success,
                    exitCode = outcome.exitCode,
                    rawLog = outcome.rawLog,
                    diagnostics = if (outcome.success) emptyList() else CompilerDiagnosticParser.parse(outcome.rawLog, treeDir),
                )
            }
        }
    }

    val orchestrator: ForgeOrchestrator? = orchestratorDao?.let { dao ->
        ForgeOrchestrator(
            dao = dao,
            storage = storage,
            router = roleBackendRouter,
            compileDispatcher = compileDispatcher,
        )
    }

    fun teardownOnShutdown() {
        cloudClient.teardown()
        compilerClient.unbindNow()
    }

    fun isGitHubConfigured(): Boolean {
        val config = gitHubCredentialStore.config.value
        return config.ownerRepo.isNotBlank() && config.hasToken && gitHubCredentialStore.getToken().isNotBlank()
    }

    suspend fun pushWorkspaceToGitHub(
        workspaceId: String,
        commitMessage: String? = null,
    ): Result<String> {
        val treeDir = storage.getTreeDirectory(workspaceId)
        val meta = storage.loadMeta(workspaceId)
        val msg = commitMessage?.trim().takeIf { !it.isNullOrBlank() }
            ?: "The Forge: ${meta?.projectName ?: workspaceId}"
        return pushWorkspaceTree(
            workspaceTree = treeDir,
            commitMessage = msg,
            extraNote = null,
        )
    }

    private suspend fun pushWorkspaceForActions(
        workspaceTree: File,
        buildCommand: String,
    ): Result<String> = pushWorkspaceTree(
        workspaceTree = workspaceTree,
        commitMessage = "The Forge verification push ($buildCommand)",
        extraNote = "Requested check: $buildCommand",
    )

    private suspend fun pushWorkspaceTree(
        workspaceTree: File,
        commitMessage: String,
        extraNote: String?,
    ): Result<String> {
        val gate = store.gateState.value
        if (!gate.isEnabled ||
            gate.disclaimerAcceptedVersion < 1 ||
            gate.activeProvider == com.chumpautomation.forgepal.theforge.data.ForgeProvider.LOCAL_ONLY
        ) {
            return Result.failure(IllegalStateException("AIR_GAP_BLOCKED"))
        }
        val config = gitHubCredentialStore.config.value
        val token = gitHubCredentialStore.getToken()
        if (config.ownerRepo.isBlank() || token.isBlank()) {
            return Result.failure(
                IllegalStateException(
                    "GitHub repository or PAT is not configured. Open Settings -> Cloud Providers & BYOK.",
                ),
            )
        }
        val pushClient = GitHubPushClient(workspaceRoot = workspaceTree)
        val pushResult = pushClient.pushProject(
            config = config,
            token = token,
            commitMessage = commitMessage,
        )
        return if (pushResult.success) {
            val details = buildString {
                append(pushResult.message)
                pushResult.repoUrl?.takeIf { it.isNotBlank() }?.let {
                    append("\nRepository: ")
                    append(it)
                }
                if (!extraNote.isNullOrBlank()) {
                    append("\n")
                    append(extraNote)
                }
            }
            Result.success(details)
        } else {
            Result.failure(IllegalStateException(pushResult.message))
        }
    }

    private suspend fun runLocalGgufInference(
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int,
    ): Result<String> {
        if (!localLlamaEngine.isNativeAvailable) {
            return Result.failure(IllegalStateException("Local llama.cpp native runtime is unavailable."))
        }

        if (localLlamaEngine.loadedModelPath.value.isNullOrBlank()) {
            val readyFile = resolveFirstReadyModelFile()
                ?: return Result.failure(IllegalStateException("No ready local GGUF model is downloaded."))
            val loadResult = localLlamaEngine.loadModel(readyFile)
            if (!loadResult.success) {
                return Result.failure(IllegalStateException(loadResult.message))
            }
        }

        var completedEvent: AgentEvent.Completed? = null
        val textBuffer = StringBuilder()
        localLlamaEngine.generate(
            InferenceRequest(
                prompt = userPrompt,
                systemPrompt = systemPrompt,
                maxTokens = maxTokens.coerceIn(64, 4096),
                temperature = 0.25f,
            ),
        ).collect { event ->
            when (event) {
                is AgentEvent.TokenChunk -> textBuffer.append(event.text)
                is AgentEvent.Completed -> completedEvent = event
                else -> Unit
            }
        }

        val completed = completedEvent
        return when {
            completed == null -> Result.failure(IllegalStateException("Local GGUF inference ended without completion."))
            completed.aborted -> Result.failure(IllegalStateException("Local GGUF inference aborted."))
            completed.errorMessage != null -> Result.failure(IllegalStateException(completed.errorMessage))
            else -> {
                val output = completed.fullText.ifBlank { textBuffer.toString() }
                if (output.isBlank()) {
                    Result.failure(IllegalStateException("Local GGUF produced empty output."))
                } else {
                    Result.success(output)
                }
            }
        }
    }

    private suspend fun resolveFirstReadyModelFile(): File? {
        val models = modelCatalogRepository.models.first()
        val dir = modelStorageManager.modelsDirectory
        fun fileFor(model: ModelEntity): File? =
            File(dir, ModelDownloadWorker.sanitizeFileName(model.fileName))
                .takeIf { it.exists() && it.isFile && it.length() > 0L }

        return models.firstOrNull { it.status == ModelStatus.READY }?.let(::fileFor)
            ?: models.firstNotNullOfOrNull(::fileFor)
    }
}
