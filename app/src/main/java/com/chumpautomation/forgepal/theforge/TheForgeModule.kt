package com.chumpautomation.forgepal.theforge

import android.content.Context
import com.chumpautomation.forgepal.theforge.data.ForgeIsolatedStore
import com.chumpautomation.forgepal.theforge.data.ForgeWorkspaceStorage
import com.chumpautomation.forgepal.theforge.engine.ForgeEngine
import com.chumpautomation.forgepal.theforge.network.ForgeCloudClient
import com.chumpautomation.forgepal.theforge.verify.ForgeVerifyRunner
import com.example.core.github.GitHubCredentialStore
import com.example.core.github.GitHubPushClient
import com.example.core.inference.AgentEvent
import com.example.core.inference.InferenceRequest
import com.example.core.inference.LocalLlamaEngine
import com.example.data.local.entity.ModelEntity
import com.example.data.local.entity.ModelStatus
import com.example.data.repository.ModelCatalogRepository
import com.example.data.repository.ModelStorageManager
import com.example.data.worker.ModelDownloadWorker
import kotlinx.coroutines.flow.first
import java.io.File

class TheForgeModule(
    context: Context,
    private val localLlamaEngine: LocalLlamaEngine,
    private val modelCatalogRepository: ModelCatalogRepository,
    private val modelStorageManager: ModelStorageManager,
    private val gitHubCredentialStore: GitHubCredentialStore,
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

    val verifyRunner: ForgeVerifyRunner = ForgeVerifyRunner(
        context = appContext,
        storage = storage,
        store = store,
        onGitHubPushAndDispatch = { workspaceTree, buildCommand ->
            pushWorkspaceForActions(workspaceTree = workspaceTree, buildCommand = buildCommand)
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

    fun teardownOnShutdown() {
        cloudClient.teardown()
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
