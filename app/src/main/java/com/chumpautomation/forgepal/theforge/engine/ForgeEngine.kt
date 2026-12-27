package com.chumpautomation.forgepal.theforge.engine

import com.chumpautomation.forgepal.theforge.ForgeBuildSystem
import com.chumpautomation.forgepal.theforge.ForgeCloudProvider
import com.chumpautomation.forgepal.theforge.ForgeContract
import com.chumpautomation.forgepal.theforge.ForgeDependencySpec
import com.chumpautomation.forgepal.theforge.ForgeFileSpec
import com.chumpautomation.forgepal.theforge.ForgeModelDefaults
import com.chumpautomation.forgepal.theforge.ForgePipelinePhase
import com.chumpautomation.forgepal.theforge.ForgeProjectType
import com.chumpautomation.forgepal.theforge.ForgeWorkspacePaths
import com.chumpautomation.forgepal.theforge.GenerationTier
import com.chumpautomation.forgepal.theforge.VerificationTransport
import com.chumpautomation.forgepal.theforge.WorkspaceMeta
import com.chumpautomation.forgepal.theforge.WorkspaceStatus
import com.chumpautomation.forgepal.theforge.data.ForgeIsolatedStore
import com.chumpautomation.forgepal.theforge.data.ForgeProvider
import com.chumpautomation.forgepal.theforge.data.ForgeWorkspaceStorage
import com.chumpautomation.forgepal.theforge.network.ForgeCloudClient
import com.chumpautomation.forgepal.theforge.network.ForgeCloudResult
import com.chumpautomation.forgepal.theforge.network.ForgeTier
import com.chumpautomation.forgepal.theforge.verify.ForgeVerifyRunner
import com.chumpautomation.forgepal.theforge.verify.VerifyOutcome
import com.chumpautomation.forgepal.theforge.verify.VerifyTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlin.coroutines.coroutineContext

typealias ProjectType = ForgeProjectType

data class ForgeRunProgress(
    val workspaceId: String,
    val phase: String,
    val currentFile: String?,
    val completedFiles: Int,
    val totalFiles: Int,
    val lastError: String?,
    val isRunning: Boolean,
)

class ForgeEngine(
    private val store: ForgeIsolatedStore,
    private val storage: ForgeWorkspaceStorage,
    private val cloudClient: ForgeCloudClient,
    private val verifyRunner: ForgeVerifyRunner,
    private val localGgufGenerate: suspend (systemPrompt: String, userPrompt: String, maxTokens: Int) -> Result<String>,
) {
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _progress = MutableStateFlow<ForgeRunProgress?>(null)
    val progress: StateFlow<ForgeRunProgress?> = _progress.asStateFlow()

    suspend fun runFullBuild(
        workspaceId: String,
        userPrompt: String,
        projectType: ProjectType,
        transport: VerifyTransport,
        pastedLog: String? = null,
        maxPatchRounds: Int = 2,
    ): Result<WorkspaceMeta> = withContext(Dispatchers.IO) {
        val safeWorkspaceId = ForgeWorkspacePaths.sanitizeWorkspaceId(workspaceId)
        val initialTime = System.currentTimeMillis()
        var meta = storage.loadMeta(safeWorkspaceId) ?: WorkspaceMeta(
            workspaceId = safeWorkspaceId,
            projectName = deriveProjectName(userPrompt, projectType),
            status = WorkspaceStatus.CREATED,
            currentPhase = ForgePipelinePhase.ARCHITECT,
            createdAtEpochMs = initialTime,
            updatedAtEpochMs = initialTime,
            verificationTransport = mapVerificationTransport(transport),
        ).also { created ->
            storage.createWorkspace(safeWorkspaceId, created)
        }

        try {
            meta = meta.copy(
                verificationTransport = mapVerificationTransport(transport),
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            storage.saveMeta(safeWorkspaceId, meta)

            // Phase 1: Architect
            var contract = storage.loadContract(safeWorkspaceId)
            if (contract == null) {
                meta = meta.copy(
                    status = WorkspaceStatus.ARCHITECTING,
                    currentPhase = ForgePipelinePhase.ARCHITECT,
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
                storage.saveMeta(safeWorkspaceId, meta)
                emitProgress(
                    workspaceId = safeWorkspaceId,
                    phase = "Architect",
                    currentFile = ForgeWorkspacePaths.CONTRACTS_FILE,
                    completedFiles = 0,
                    totalFiles = 0,
                    lastError = null,
                )

                val archSystem = buildArchitectSystemPrompt()
                val archUser = buildArchitectUserPrompt(userPrompt = userPrompt, projectType = projectType)
                val archGen = executeWithLocalFallback(
                    tier = ForgeTier.ARCHITECT,
                    systemPrompt = archSystem,
                    userPrompt = archUser,
                    maxOutputTokens = 4096,
                    forceJsonOutput = true,
                    localFallbackTokens = 2048,
                ).getOrElse { err ->
                    val failedMeta = meta.copy(
                        status = WorkspaceStatus.FAILED,
                        lastErrorSummary = err.message ?: "Architect phase failed.",
                        updatedAtEpochMs = System.currentTimeMillis(),
                    )
                    storage.saveMeta(safeWorkspaceId, failedMeta)
                    return@withContext Result.failure(err)
                }

                contract = parseOrSynthesizeContract(
                    rawText = archGen.text,
                    userPrompt = userPrompt,
                    projectType = projectType,
                )
                storage.saveContract(safeWorkspaceId, contract)
                meta = meta.copy(
                    projectName = contract.projectName,
                    status = WorkspaceStatus.CONTRACT_LOCKED,
                    currentPhase = ForgePipelinePhase.ARCHITECT,
                    activeProvider = archGen.provider,
                    activeModelId = archGen.modelId,
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
                storage.saveMeta(safeWorkspaceId, meta)
            }

            // Phase 2: Sequential Bulk Generation
            val totalFiles = contract.files.size
            val generatedPaths = meta.generatedFiles.toMutableSet()
            val failedPaths = mutableListOf<String>()
            var lastGenerationError: String? = null

            meta = meta.copy(
                status = WorkspaceStatus.GENERATING,
                currentPhase = ForgePipelinePhase.BULK_GENERATION,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            storage.saveMeta(safeWorkspaceId, meta)

            val contractSummary = buildContractSummary(contract)
            for (fileSpec in contract.files) {
                coroutineContext.ensureActive()
                val normalizedPath = ForgeContract.normalizeRelativePath(fileSpec.path)
                val existingContent = storage.readProjectFile(safeWorkspaceId, normalizedPath)
                if (existingContent != null) {
                    generatedPaths += normalizedPath
                    emitProgress(
                        workspaceId = safeWorkspaceId,
                        phase = "Generating",
                        currentFile = normalizedPath,
                        completedFiles = generatedPaths.size,
                        totalFiles = totalFiles,
                        lastError = lastGenerationError,
                    )
                    continue
                }

                emitProgress(
                    workspaceId = safeWorkspaceId,
                    phase = "Generating",
                    currentFile = normalizedPath,
                    completedFiles = generatedPaths.size,
                    totalFiles = totalFiles,
                    lastError = lastGenerationError,
                )

                val dependencyContext = buildDependencyContext(
                    workspaceId = safeWorkspaceId,
                    contract = contract,
                    targetFile = fileSpec,
                )
                val fileTier = when (fileSpec.generationTier) {
                    GenerationTier.ARCHITECT_CRITICAL -> ForgeTier.ARCHITECT
                    GenerationTier.FREE_BULK -> ForgeTier.BULK_FREE
                }
                val genSystem = buildFileGenerationSystemPrompt(contract)
                val genUser = buildFileGenerationUserPrompt(
                    userPrompt = userPrompt,
                    contractSummary = contractSummary,
                    targetFile = fileSpec,
                    dependencyContext = dependencyContext,
                )

                val fileOutcome = executeWithLocalFallback(
                    tier = fileTier,
                    systemPrompt = genSystem,
                    userPrompt = genUser,
                    maxOutputTokens = 4096,
                    forceJsonOutput = false,
                    localFallbackTokens = 2048,
                )

                fileOutcome.fold(
                    onSuccess = { generation ->
                        val cleanCode = stripMarkdownCodeFences(generation.text)
                        storage.writeProjectFile(safeWorkspaceId, normalizedPath, cleanCode)
                        generatedPaths += normalizedPath
                        meta = meta.copy(
                            activeProvider = generation.provider,
                            activeModelId = generation.modelId,
                            generatedFiles = generatedPaths.toList(),
                            updatedAtEpochMs = System.currentTimeMillis(),
                        )
                        storage.saveMeta(safeWorkspaceId, meta)
                    },
                    onFailure = { err ->
                        failedPaths += normalizedPath
                        lastGenerationError = err.message ?: "Failed to generate $normalizedPath"
                        meta = meta.copy(
                            failedFiles = failedPaths.toList(),
                            lastErrorSummary = lastGenerationError,
                            updatedAtEpochMs = System.currentTimeMillis(),
                        )
                        storage.saveMeta(safeWorkspaceId, meta)
                    },
                )
            }

            if (failedPaths.isNotEmpty()) {
                val failedMeta = meta.copy(
                    status = WorkspaceStatus.FAILED,
                    failedFiles = failedPaths.toList(),
                    lastErrorSummary = lastGenerationError ?: "Failed to generate ${failedPaths.size} file(s).",
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
                storage.saveMeta(safeWorkspaceId, failedMeta)
                return@withContext Result.success(failedMeta)
            }

            // Phase 3 & 4: Verify & Patch Loop
            meta = meta.copy(
                status = WorkspaceStatus.VERIFYING,
                currentPhase = ForgePipelinePhase.VERIFY_AND_PATCH,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            storage.saveMeta(safeWorkspaceId, meta)
            emitProgress(
                workspaceId = safeWorkspaceId,
                phase = "Verifying",
                currentFile = null,
                completedFiles = generatedPaths.size,
                totalFiles = totalFiles,
                lastError = null,
            )

            var verifyOutcome: VerifyOutcome = verifyRunner.verifyWorkspace(
                workspaceId = safeWorkspaceId,
                contract = contract,
                transport = transport,
                pastedLog = pastedLog,
            )
            meta = meta.copy(
                compileAttempts = meta.compileAttempts + 1,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            storage.saveMeta(safeWorkspaceId, meta)

            val boundedPatchRounds = maxPatchRounds.coerceAtLeast(0)
            var round = 1
            while (!verifyOutcome.success && round <= boundedPatchRounds) {
                coroutineContext.ensureActive()

                emitProgress(
                    workspaceId = safeWorkspaceId,
                    phase = "Compressing Errors (Round $round)",
                    currentFile = ForgeWorkspacePaths.BUILD_ERRORS_LOG_FILE,
                    completedFiles = generatedPaths.size,
                    totalFiles = totalFiles,
                    lastError = verifyOutcome.rawLog.lineSequence().firstOrNull()?.take(160),
                )

                val compressedErrors = compressCompilerErrors(
                    rawLog = verifyOutcome.rawLog,
                    contract = contract,
                )
                val errorsByFile = mapErrorsToContractFiles(
                    compressedLines = compressedErrors,
                    contract = contract,
                )
                if (errorsByFile.isEmpty()) {
                    break
                }

                meta = meta.copy(
                    status = WorkspaceStatus.PATCHING,
                    currentPhase = ForgePipelinePhase.VERIFY_AND_PATCH,
                    patchAttempts = meta.patchAttempts + 1,
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
                storage.saveMeta(safeWorkspaceId, meta)

                val patchTier = if (round >= 2) ForgeTier.ARCHITECT else ForgeTier.AUDITOR
                val auditorSystem = buildAuditorSystemPrompt(contract)

                for ((targetFile, errorLines) in errorsByFile) {
                    coroutineContext.ensureActive()
                    val normalizedPath = ForgeContract.normalizeRelativePath(targetFile.path)
                    emitProgress(
                        workspaceId = safeWorkspaceId,
                        phase = "Patching (Round $round)",
                        currentFile = normalizedPath,
                        completedFiles = generatedPaths.size,
                        totalFiles = totalFiles,
                        lastError = errorLines.firstOrNull(),
                    )

                    val currentCode = storage.readProjectFile(safeWorkspaceId, normalizedPath).orEmpty()
                    val depContext = buildDependencyContext(
                        workspaceId = safeWorkspaceId,
                        contract = contract,
                        targetFile = targetFile,
                    )
                    val patchPrompt = buildAuditorUserPrompt(
                        targetFile = targetFile,
                        currentContent = currentCode,
                        errorLines = errorLines,
                        dependencyContext = depContext,
                    )

                    val patchOutcome = executeWithLocalFallback(
                        tier = patchTier,
                        systemPrompt = auditorSystem,
                        userPrompt = patchPrompt,
                        maxOutputTokens = 4096,
                        forceJsonOutput = false,
                        localFallbackTokens = 2048,
                    )

                    patchOutcome.onSuccess { generation ->
                        val cleanPatched = stripMarkdownCodeFences(generation.text)
                        if (cleanPatched.isNotBlank()) {
                            storage.writeProjectFile(safeWorkspaceId, normalizedPath, cleanPatched)
                            meta = meta.copy(
                                activeProvider = generation.provider,
                                activeModelId = generation.modelId,
                                updatedAtEpochMs = System.currentTimeMillis(),
                            )
                            storage.saveMeta(safeWorkspaceId, meta)
                        }
                    }.onFailure { err ->
                        lastGenerationError = err.message
                    }
                }

                if (transport == VerifyTransport.PASTED_LOG) {
                    break
                }

                emitProgress(
                    workspaceId = safeWorkspaceId,
                    phase = "Re-verifying (Round $round)",
                    currentFile = null,
                    completedFiles = generatedPaths.size,
                    totalFiles = totalFiles,
                    lastError = null,
                )

                meta = meta.copy(
                    status = WorkspaceStatus.VERIFYING,
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
                storage.saveMeta(safeWorkspaceId, meta)

                verifyOutcome = verifyRunner.verifyWorkspace(
                    workspaceId = safeWorkspaceId,
                    contract = contract,
                    transport = transport,
                    pastedLog = null,
                )
                meta = meta.copy(
                    compileAttempts = meta.compileAttempts + 1,
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
                storage.saveMeta(safeWorkspaceId, meta)
                round++
            }

            val finalStatus = if (verifyOutcome.success) {
                WorkspaceStatus.COMPLETED
            } else {
                WorkspaceStatus.FAILED
            }
            val finalMeta = meta.copy(
                status = finalStatus,
                currentPhase = ForgePipelinePhase.VERIFY_AND_PATCH,
                generatedFiles = generatedPaths.toList(),
                failedFiles = failedPaths.toList(),
                lastErrorSummary = if (finalStatus == WorkspaceStatus.COMPLETED) {
                    null
                } else {
                    verifyOutcome.rawLog.take(800).ifBlank { lastGenerationError }
                },
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            storage.saveMeta(safeWorkspaceId, finalMeta)
            Result.success(finalMeta)
        } catch (ce: CancellationException) {
            val abortedMeta = meta.copy(
                status = WorkspaceStatus.ABORTED,
                lastErrorSummary = "Build cancelled.",
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            runCatching { storage.saveMeta(safeWorkspaceId, abortedMeta) }
            throw ce
        } catch (t: Throwable) {
            val failedMeta = meta.copy(
                status = WorkspaceStatus.FAILED,
                lastErrorSummary = t.message ?: t.javaClass.simpleName,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            runCatching { storage.saveMeta(safeWorkspaceId, failedMeta) }
            Result.failure(t)
        } finally {
            _progress.value = null
        }
    }

    private suspend fun executeWithLocalFallback(
        tier: ForgeTier,
        systemPrompt: String,
        userPrompt: String,
        maxOutputTokens: Int,
        forceJsonOutput: Boolean,
        localFallbackTokens: Int,
    ): Result<GenerationResult> {
        val gate = store.gateState.value
        val cloudAllowed = gate.isEnabled &&
            gate.disclaimerAcceptedVersion >= 1 &&
            gate.activeProvider != ForgeProvider.LOCAL_ONLY

        var cloudFailure: Throwable? = null
        if (cloudAllowed) {
            val cloudResult: Result<ForgeCloudResult> = cloudClient.generate(
                tier = tier,
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                maxOutputTokens = maxOutputTokens,
                forceJsonOutput = forceJsonOutput,
            )
            if (cloudResult.isSuccess) {
                val value = cloudResult.getOrThrow()
                return Result.success(
                    GenerationResult(
                        text = value.text,
                        provider = mapCloudProvider(value.providerUsed),
                        modelId = value.modelUsed,
                    ),
                )
            }
            cloudFailure = cloudResult.exceptionOrNull()
        }

        val localResult = localGgufGenerate(systemPrompt, userPrompt, localFallbackTokens)
        return localResult.fold(
            onSuccess = { text ->
                if (text.isBlank()) {
                    Result.failure(
                        cloudFailure ?: IllegalStateException("Local GGUF returned empty output."),
                    )
                } else {
                    Result.success(
                        GenerationResult(
                            text = text,
                            provider = ForgeCloudProvider.LOCAL_GGUF,
                            modelId = ForgeModelDefaults.LOCAL_GGUF_MODEL_ID,
                        ),
                    )
                }
            },
            onFailure = { localErr ->
                val message = buildString {
                    cloudFailure?.message?.let { append("Cloud: $it; ") }
                    append("Local GGUF: ${localErr.message ?: localErr.javaClass.simpleName}")
                }
                Result.failure(IllegalStateException(message))
            },
        )
    }

    private fun parseOrSynthesizeContract(
        rawText: String,
        userPrompt: String,
        projectType: ForgeProjectType,
    ): ForgeContract {
        val candidateJson = extractJsonObject(stripMarkdownCodeFences(rawText))
        if (candidateJson != null) {
            val parsed = runCatching { json.decodeFromString<ForgeContract>(candidateJson) }.getOrNull()
            if (parsed != null && parsed.validate().isEmpty()) {
                return parsed
            }
        }
        return buildFlatFileFallbackContract(
            rawText = rawText,
            userPrompt = userPrompt,
            projectType = projectType,
        )
    }

    private fun buildFlatFileFallbackContract(
        rawText: String,
        userPrompt: String,
        projectType: ForgeProjectType,
    ): ForgeContract {
        val projectName = deriveProjectName(userPrompt, projectType)
        val discoveredPaths = discoverFlatFilePaths(rawText)

        return when (projectType) {
            ForgeProjectType.ANDROID -> {
                val files = if (discoveredPaths.isNotEmpty()) {
                    discoveredPaths.mapIndexed { idx, path ->
                        ForgeFileSpec(
                            path = path,
                            purpose = "Generated file from flat-file fallback",
                            dependsOn = emptyList(),
                            exports = emptyList(),
                            generationTier = if (idx == 0) GenerationTier.ARCHITECT_CRITICAL else GenerationTier.FREE_BULK,
                        )
                    }
                } else {
                    listOf(
                        ForgeFileSpec(
                            path = "build.gradle.kts",
                            purpose = "Gradle Kotlin DSL build configuration",
                            generationTier = GenerationTier.ARCHITECT_CRITICAL,
                        ),
                        ForgeFileSpec(
                            path = "src/main/kotlin/com/forge/app/Main.kt",
                            purpose = "Primary application entry point for: ${userPrompt.take(120)}",
                            dependsOn = listOf("build.gradle.kts"),
                            exports = listOf("fun main()"),
                            generationTier = GenerationTier.ARCHITECT_CRITICAL,
                        ),
                    )
                }
                ForgeContract(
                    schemaVersion = ForgeContract.CURRENT_SCHEMA_VERSION,
                    projectName = projectName,
                    projectType = ForgeProjectType.ANDROID,
                    packageOrModuleRoot = "com.forge.app",
                    buildSystem = ForgeBuildSystem.GRADLE_KTS,
                    buildCommand = "./gradlew assembleDebug",
                    entryPointFile = files.first().path,
                    dependencies = listOf(
                        ForgeDependencySpec("org.jetbrains.kotlin.jvm", "2.1.0", "plugin"),
                    ),
                    files = files,
                )
            }

            ForgeProjectType.WEB -> {
                val files = if (discoveredPaths.isNotEmpty()) {
                    discoveredPaths.mapIndexed { idx, path ->
                        ForgeFileSpec(
                            path = path,
                            purpose = "Generated web file from flat-file fallback",
                            generationTier = if (idx == 0) GenerationTier.ARCHITECT_CRITICAL else GenerationTier.FREE_BULK,
                        )
                    }
                } else {
                    listOf(
                        ForgeFileSpec(
                            path = "package.json",
                            purpose = "NPM package manifest and build scripts",
                            generationTier = GenerationTier.ARCHITECT_CRITICAL,
                        ),
                        ForgeFileSpec(
                            path = "index.html",
                            purpose = "Root HTML entry point for: ${userPrompt.take(120)}",
                            dependsOn = listOf("package.json"),
                            generationTier = GenerationTier.FREE_BULK,
                        ),
                        ForgeFileSpec(
                            path = "src/main.js",
                            purpose = "Main client-side script",
                            dependsOn = listOf("index.html"),
                            exports = listOf("export function initApp()"),
                            generationTier = GenerationTier.FREE_BULK,
                        ),
                    )
                }
                ForgeContract(
                    schemaVersion = ForgeContract.CURRENT_SCHEMA_VERSION,
                    projectName = projectName,
                    projectType = ForgeProjectType.WEB,
                    packageOrModuleRoot = projectName.lowercase().replace(Regex("[^a-z0-9-]"), "-"),
                    buildSystem = ForgeBuildSystem.NPM,
                    buildCommand = "npm run build",
                    entryPointFile = files.first().path,
                    dependencies = emptyList(),
                    files = files,
                )
            }

            ForgeProjectType.BACKEND -> {
                val files = if (discoveredPaths.isNotEmpty()) {
                    discoveredPaths.mapIndexed { idx, path ->
                        ForgeFileSpec(
                            path = path,
                            purpose = "Generated backend file from flat-file fallback",
                            generationTier = if (idx == 0) GenerationTier.ARCHITECT_CRITICAL else GenerationTier.FREE_BULK,
                        )
                    }
                } else {
                    listOf(
                        ForgeFileSpec(
                            path = "package.json",
                            purpose = "Backend service package manifest",
                            generationTier = GenerationTier.ARCHITECT_CRITICAL,
                        ),
                        ForgeFileSpec(
                            path = "src/server.js",
                            purpose = "HTTP server entry point for: ${userPrompt.take(120)}",
                            dependsOn = listOf("package.json"),
                            exports = listOf("startServer()"),
                            generationTier = GenerationTier.ARCHITECT_CRITICAL,
                        ),
                    )
                }
                ForgeContract(
                    schemaVersion = ForgeContract.CURRENT_SCHEMA_VERSION,
                    projectName = projectName,
                    projectType = ForgeProjectType.BACKEND,
                    packageOrModuleRoot = projectName.lowercase().replace(Regex("[^a-z0-9-]"), "-"),
                    buildSystem = ForgeBuildSystem.NPM,
                    buildCommand = "node --check src/server.js",
                    entryPointFile = files.first().path,
                    dependencies = emptyList(),
                    files = files,
                )
            }
        }
    }

    private fun discoverFlatFilePaths(rawText: String): List<String> {
        val pattern = Regex("""(?im)^(?:(?://|#)\s*FILE:\s*|#{2,4}\s+)([^\s`"'*]+\.[A-Za-z0-9]+)\s*$""")
        return pattern.findAll(rawText)
            .map { ForgeContract.normalizeRelativePath(it.groupValues[1]) }
            .filter { ForgeContract.isSafeRelativePath(it) }
            .distinct()
            .take(24)
            .toList()
    }

    private suspend fun compressCompilerErrors(
        rawLog: String,
        contract: ForgeContract,
    ): List<String> {
        val truncatedInput = rawLog.takeLast(8_000)
        val compressSystem = """
            You are a build log compressor. Extract at most 5 distinct compiler or build errors.
            Output ONLY lines in the exact format:
            FILE_PATH | LINE | ERROR_MESSAGE
            Use relative file paths matching the project tree. Strip stack traces and noise.
        """.trimIndent()
        val fileList = contract.files.joinToString("\n") { "- ${it.path}" }
        val compressUser = """
            Project files:
            $fileList

            Raw build log:
            $truncatedInput
        """.trimIndent()

        val localCompressed = localGgufGenerate(compressSystem, compressUser, 256).getOrNull()
        val parsedLocal = localCompressed
            ?.lines()
            ?.map { it.trim() }
            ?.filter { it.count { ch -> ch == '|' } >= 2 }
            ?.take(5)
            .orEmpty()

        return if (parsedLocal.isNotEmpty()) {
            parsedLocal
        } else {
            extractCompilerErrorsDeterministic(rawLog, contract)
        }
    }

    private fun extractCompilerErrorsDeterministic(
        rawLog: String,
        contract: ForgeContract,
    ): List<String> {
        val results = mutableListOf<String>()
        val kotlinOrJavaRegex = Regex("""([^\s:()]+\.(?:kt|kts|java|ts|tsx|js|jsx|rs|py|go|html|css)):(\d+)(?::\d+)?:\s*(?:error:\s*)?(.+)""", RegexOption.IGNORE_CASE)
        val knownNames = contract.files.map { ForgeContract.normalizeRelativePath(it.path) }

        for (rawLine in rawLog.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val match = kotlinOrJavaRegex.find(line)
            if (match != null) {
                val matchedPath = ForgeContract.normalizeRelativePath(match.groupValues[1])
                val resolvedPath = knownNames.firstOrNull {
                    matchedPath == it || matchedPath.endsWith("/$it") || it.endsWith("/$matchedPath")
                } ?: matchedPath
                val lineNo = match.groupValues[2]
                val msg = match.groupValues[3].trim().take(220)
                results += "$resolvedPath | $lineNo | $msg"
                if (results.size >= 5) break
            }
        }

        if (results.isEmpty() && rawLog.isNotBlank()) {
            val fallbackLines = rawLog.lineSequence()
                .map { it.trim() }
                .filter {
                    it.contains("error", ignoreCase = true) ||
                        it.contains("exception", ignoreCase = true) ||
                        it.contains("failed", ignoreCase = true)
                }
                .take(5)
                .toList()
            val entryPath = ForgeContract.normalizeRelativePath(contract.entryPointFile)
            for (errLine in fallbackLines) {
                results += "$entryPath | 1 | ${errLine.take(220)}"
            }
        }
        return results.take(5)
    }

    private fun mapErrorsToContractFiles(
        compressedLines: List<String>,
        contract: ForgeContract,
    ): LinkedHashMap<ForgeFileSpec, MutableList<String>> {
        val map = linkedMapOf<ForgeFileSpec, MutableList<String>>()
        for (line in compressedLines) {
            val parts = line.split('|', limit = 3)
            if (parts.size < 3) continue
            val rawPath = ForgeContract.normalizeRelativePath(parts[0])
            val targetSpec = contract.files.firstOrNull { spec ->
                val normSpec = ForgeContract.normalizeRelativePath(spec.path)
                normSpec.equals(rawPath, ignoreCase = true) ||
                    rawPath.endsWith("/$normSpec", ignoreCase = true) ||
                    normSpec.endsWith("/$rawPath", ignoreCase = true) ||
                    normSpec.substringAfterLast('/').equals(rawPath.substringAfterLast('/'), ignoreCase = true)
            }
            if (targetSpec != null) {
                map.getOrPut(targetSpec) { mutableListOf() }.add(line)
            }
        }
        return map
    }

    private fun buildContractSummary(contract: ForgeContract): String {
        val deps = if (contract.dependencies.isEmpty()) {
            "None"
        } else {
            contract.dependencies.joinToString("\n") { "- ${it.scope}: ${it.name}@${it.version}" }
        }
        val files = contract.files.joinToString("\n") { file ->
            val exportsText = if (file.exports.isEmpty()) "" else " | exports: ${file.exports.joinToString(", ")}"
            "- ${file.path} (${file.purpose})$exportsText"
        }
        return """
            Project: ${contract.projectName} (${contract.projectType})
            Root/Package: ${contract.packageOrModuleRoot}
            Build: ${contract.buildSystem} -> ${contract.buildCommand}
            Entry: ${contract.entryPointFile}
            Dependencies:
            $deps
            Files:
            $files
        """.trimIndent()
    }

    private fun buildDependencyContext(
        workspaceId: String,
        contract: ForgeContract,
        targetFile: ForgeFileSpec,
    ): String {
        val relatedSpecs = contract.dependencySignatureContextFor(targetFile)
        if (relatedSpecs.isEmpty()) return "No direct dependencies."
        return buildString {
            for (depSpec in relatedSpecs) {
                val depPath = ForgeContract.normalizeRelativePath(depSpec.path)
                append("### ").append(depPath).append('\n')
                if (depSpec.exports.isNotEmpty()) {
                    append("Signatures: ").append(depSpec.exports.joinToString("; ")).append('\n')
                }
                val isDirectDep = targetFile.dependsOn.any {
                    ForgeContract.normalizeRelativePath(it) == depPath
                }
                if (isDirectDep) {
                    val content = storage.readProjectFile(workspaceId, depPath)
                    if (!content.isNullOrBlank()) {
                        append(content.take(4000)).append('\n')
                    }
                }
                append('\n')
            }
        }.trim()
    }

    private fun buildArchitectSystemPrompt(): String = """
        You are a principal software architect generating a strict JSON blueprint (`contracts.json`).
        Return ONLY valid JSON matching this exact schema (no markdown fences, no commentary):
        {
          "schemaVersion": 1,
          "projectName": "string",
          "projectType": "ANDROID" | "WEB" | "BACKEND",
          "packageOrModuleRoot": "string",
          "buildSystem": "GRADLE_KTS" | "NPM" | "CARGO" | "NONE",
          "buildCommand": "string",
          "entryPointFile": "relative/path/to/entry",
          "dependencies": [{"name": "string", "version": "string", "scope": "string"}],
          "files": [
            {
              "path": "relative/path/without/leading/slash",
              "purpose": "string",
              "dependsOn": ["relative/path"],
              "exports": ["public class/function signature"],
              "generationTier": "ARCHITECT_CRITICAL" | "FREE_BULK"
            }
          ]
        }
        Ensure entryPointFile exists in files, all dependsOn paths exist in files, and no paths use '..' or leading '/'.
    """.trimIndent()

    private fun buildArchitectUserPrompt(userPrompt: String, projectType: ForgeProjectType): String = """
        Target projectType: $projectType
        User request:
        $userPrompt
    """.trimIndent()

    private fun buildFileGenerationSystemPrompt(contract: ForgeContract): String = """
        You are a senior software engineer implementing a single file in project "${contract.projectName}" (${contract.projectType}).
        Output ONLY the complete raw file contents with zero markdown fences, zero explanations, and zero TODO/placeholder comments.
        Strictly honor all package names, dependencies, and exported signatures defined in the contract.
    """.trimIndent()

    private fun buildFileGenerationUserPrompt(
        userPrompt: String,
        contractSummary: String,
        targetFile: ForgeFileSpec,
        dependencyContext: String,
    ): String = """
        Overall Project Goal:
        $userPrompt

        Locked Contract Summary:
        $contractSummary

        Target File to Generate:
        - Path: ${targetFile.path}
        - Purpose: ${targetFile.purpose}
        - Required Exports: ${targetFile.exports.joinToString(", ").ifBlank { "None" }}

        Dependency Signatures & Context:
        $dependencyContext
    """.trimIndent()

    private fun buildAuditorSystemPrompt(contract: ForgeContract): String = """
        You are a senior build auditor repairing compiler errors in "${contract.projectName}" (${contract.projectType}).
        Output ONLY the complete, fixed raw file contents with zero markdown fences, zero explanations, and zero TODOs.
    """.trimIndent()

    private fun buildAuditorUserPrompt(
        targetFile: ForgeFileSpec,
        currentContent: String,
        errorLines: List<String>,
        dependencyContext: String,
    ): String = """
        Target File: ${targetFile.path}
        Purpose: ${targetFile.purpose}
        Required Exports: ${targetFile.exports.joinToString(", ").ifBlank { "None" }}

        Compiler Errors to Fix:
        ${errorLines.joinToString("\n")}

        Dependency Signatures & Context:
        $dependencyContext

        Current File Content:
        $currentContent
    """.trimIndent()

    private fun emitProgress(
        workspaceId: String,
        phase: String,
        currentFile: String?,
        completedFiles: Int,
        totalFiles: Int,
        lastError: String?,
    ) {
        _progress.value = ForgeRunProgress(
            workspaceId = workspaceId,
            phase = phase,
            currentFile = currentFile,
            completedFiles = completedFiles,
            totalFiles = totalFiles,
            lastError = lastError,
            isRunning = true,
        )
    }

    private fun stripMarkdownCodeFences(rawText: String): String {
        val trimmed = rawText.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val lines = trimmed.lines()
        if (lines.size < 2) return trimmed
        val startIdx = if (lines.first().trimStart().startsWith("```")) 1 else 0
        val endIdx = if (lines.last().trim() == "```") lines.lastIndex else lines.size
        return if (startIdx < endIdx) {
            lines.subList(startIdx, endIdx).joinToString("\n").trim()
        } else {
            trimmed
        }
    }

    private fun extractJsonObject(text: String): String? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return text.substring(start, end + 1)
    }

    private fun deriveProjectName(userPrompt: String, projectType: ForgeProjectType): String {
        val words = userPrompt
            .trim()
            .split(Regex("\\s+"))
            .filter { it.any(Char::isLetterOrDigit) }
            .take(3)
            .joinToString(" ") { word ->
                word.replace(Regex("[^A-Za-z0-9_-]"), "")
            }
            .trim()
        return words.ifEmpty { "Forge${projectType.name.lowercase().replaceFirstChar(Char::uppercase)}" }
    }

    private fun mapVerificationTransport(transport: VerifyTransport): VerificationTransport = when (transport) {
        VerifyTransport.ON_DEVICE_COMPILER -> VerificationTransport.ON_DEVICE_COMPILER
        VerifyTransport.BYO_REMOTE_SANDBOX -> VerificationTransport.BYO_REMOTE_SANDBOX
        VerifyTransport.TERMUX_LOCAL -> VerificationTransport.TERMUX_RUN_COMMAND
        VerifyTransport.GITHUB_ACTIONS -> VerificationTransport.GITHUB_ACTIONS
        VerifyTransport.PASTED_LOG -> VerificationTransport.MANUAL_LOG
    }

    private fun mapCloudProvider(provider: ForgeProvider): ForgeCloudProvider = when (provider) {
        ForgeProvider.AI_STUDIO -> ForgeCloudProvider.AI_STUDIO
        ForgeProvider.OPENROUTER -> ForgeCloudProvider.OPENROUTER
        ForgeProvider.LOCAL_ONLY -> ForgeCloudProvider.LOCAL_GGUF
    }

    private data class GenerationResult(
        val text: String,
        val provider: ForgeCloudProvider,
        val modelId: String,
    )
}
