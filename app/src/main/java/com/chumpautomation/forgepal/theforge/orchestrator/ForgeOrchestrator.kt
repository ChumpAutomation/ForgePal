package com.chumpautomation.forgepal.theforge.orchestrator

import com.chumpautomation.forgepal.theforge.ForgeContract
import com.chumpautomation.forgepal.theforge.ForgeFileSpec
import com.chumpautomation.forgepal.theforge.ForgeJsonCodec
import com.chumpautomation.forgepal.theforge.ForgeWorkspacePaths
import com.chumpautomation.forgepal.theforge.GenerationTier
import com.chumpautomation.forgepal.theforge.WorkspaceMeta
import com.chumpautomation.forgepal.theforge.WorkspaceStatus
import com.chumpautomation.forgepal.theforge.data.ForgeWorkspaceStorage
import com.chumpautomation.forgepal.theforge.stableId
import com.chumpautomation.forgepal.theforge.verify.VerifyTransport
import com.example.data.local.dao.ForgeOrchestratorDao
import com.example.data.local.entity.ForgeCheckpointEntity
import com.example.data.local.entity.ForgePatchEntity
import com.example.data.local.entity.ForgeRunEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class ForgeOrchestrator(
    private val dao: ForgeOrchestratorDao,
    private val storage: ForgeWorkspaceStorage,
    private val router: ForgeRoleBackendRouter,
    private val compileDispatcher: CompileTransportDispatcher,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _state = MutableStateFlow(ForgeExecutionUiState())
    val state: StateFlow<ForgeExecutionUiState> = _state.asStateFlow()

    @Volatile
    private var activeJob: Job? = null
    private val pauseRequested = AtomicBoolean(false)

    fun startRun(config: ForgeRunConfig): String {
        val runId = UUID.randomUUID().toString()
        pauseRequested.set(false)
        activeJob?.cancel()
        activeJob = scope.launch {
            executeNewRun(runId, config)
        }
        return runId
    }

    suspend fun startRunAndJoin(config: ForgeRunConfig): String {
        val runId = UUID.randomUUID().toString()
        pauseRequested.set(false)
        withContext(Dispatchers.IO) {
            executeNewRun(runId, config)
        }
        return runId
    }

    fun resumeRun(runId: String) {
        pauseRequested.set(false)
        activeJob?.cancel()
        activeJob = scope.launch {
            executeResumeRun(runId)
        }
    }

    suspend fun resumeRunAndJoin(runId: String) {
        pauseRequested.set(false)
        withContext(Dispatchers.IO) {
            executeResumeRun(runId)
        }
    }

    fun pauseRun() {
        pauseRequested.set(true)
        appendLog(_state.value.currentStage, "Pause requested; halting after current step.")
    }

    fun cancelRun() {
        pauseRequested.set(false)
        activeJob?.cancel()
        val currentRunId = _state.value.runId ?: return
        scope.launch {
            val run = dao.getRunById(currentRunId) ?: return@launch
            val updated = run.copy(
                currentStage = OrchestratorStage.CANCELLED.name,
                status = "CANCELLED",
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            dao.upsertRun(updated)
            syncRunToState(updated, isRunning = false)
            appendLog(OrchestratorStage.CANCELLED, "Run cancelled by user.")
        }
    }

    suspend fun updateLoopConfig(
        runId: String,
        enableAutoFixLoop: Boolean,
        maxAutoFixRetries: Int,
    ) {
        val bounded = maxAutoFixRetries.coerceIn(0, 5)
        val run = dao.getRunById(runId) ?: return
        val updated = run.copy(
            enableAutoFixLoop = enableAutoFixLoop,
            maxAutoFixRetries = bounded,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        dao.upsertRun(updated)
        if (_state.value.runId == runId) {
            _state.update {
                it.copy(enableAutoFixLoop = enableAutoFixLoop, maxAutoFixRetries = bounded)
            }
        }
    }

    fun updateDraftLoopConfig(enableAutoFixLoop: Boolean, maxAutoFixRetries: Int) {
        val bounded = maxAutoFixRetries.coerceIn(0, 5)
        _state.update {
            it.copy(enableAutoFixLoop = enableAutoFixLoop, maxAutoFixRetries = bounded)
        }
    }

    fun updateRoleBackend(role: AgentRole, config: RoleBackendConfig) {
        _state.update { current ->
            current.copy(roleBackends = current.roleBackends + (role to config))
        }
    }

    fun updateVerifyTransport(transport: VerifyTransport) {
        _state.update { it.copy(verifyTransport = transport) }
    }

    fun updateSigningMode(mode: SigningMode) {
        _state.update { it.copy(signingMode = mode) }
    }

    suspend fun sendSelectedDiagnosticsToPatcher(
        runId: String,
        diagnosticIds: Set<String>,
    ): List<ForgePatchEntity> = withContext(Dispatchers.IO) {
        val run = dao.getRunById(runId) ?: return@withContext emptyList()
        val selected = _state.value.diagnostics.filter { it.stableId() in diagnosticIds }
        if (selected.isEmpty()) return@withContext emptyList()

        val roles = decodeRoleConfigs(run.roleConfigJson)
        val patcherConfig = roles[AgentRole.PATCHER] ?: RoleBackendConfig.LocalGguf()
        val grouped = selected.groupBy { ForgeContract.normalizeRelativePath(it.filePath) }.entries.take(5)
        val createdPatches = mutableListOf<ForgePatchEntity>()
        var currentRun = run

        for ((filePath, diags) in grouped) {
            val fileContent = storage.readProjectFile(run.workspaceId, filePath).orEmpty()
            val prompt = buildPatcherPrompt(filePath, fileContent, diags)
            val completion = router.complete(
                role = AgentRole.PATCHER,
                config = patcherConfig,
                systemPrompt = PATCHER_SYSTEM_PROMPT,
                userPrompt = prompt,
                currentRunCostUsd = currentRun.estimatedCostUsd,
            ).getOrElse { err ->
                appendLog(OrchestratorStage.FIX, "Patcher failed for $filePath: ${err.message}", isError = true)
                continue
            }

            currentRun = accumulateUsage(currentRun, completion)
            val parsedDiffs = UnifiedDiffEngine.parseDiffs(completion.text)
            for (diff in parsedDiffs) {
                val patch = ForgePatchEntity(
                    patchId = UUID.randomUUID().toString(),
                    runId = runId,
                    attemptNumber = currentRun.retryCount + 1,
                    targetFilePath = diff.targetPath,
                    unifiedDiff = diff.rawDiff,
                    rationale = "Targeted fix for ${diags.size} selected diagnostic(s)",
                    diagnosticsJson = json.encodeToString(diags.map { it.stableId() }),
                    status = "PENDING_REVIEW",
                    createdAtEpochMs = System.currentTimeMillis(),
                )
                dao.upsertPatch(patch)
                createdPatches += patch
            }
        }

        dao.upsertRun(currentRun)
        refreshStateCollections(currentRun, isRunning = false)
        createdPatches
    }

    suspend fun acceptPatch(patchId: String): DiffApplyResult = withContext(Dispatchers.IO) {
        val patch = dao.getPatchById(patchId) ?: return@withContext DiffApplyResult.ApplyFailed("Patch not found.")
        val run = dao.getRunById(patch.runId) ?: return@withContext DiffApplyResult.ApplyFailed("Run not found.")
        val parsed = UnifiedDiffEngine.parseDiffs(patch.unifiedDiff).firstOrNull()
            ?: return@withContext DiffApplyResult.ApplyFailed("Malformed unified diff.")

        val result = UnifiedDiffEngine.applyToWorkspace(storage, run.workspaceId, parsed)
        val newStatus = if (result is DiffApplyResult.Applied) "ACCEPTED" else "APPLY_FAILED"
        dao.updatePatchStatus(patchId, newStatus, System.currentTimeMillis())
        refreshStateCollections(run, isRunning = false)
        result
    }

    suspend fun rejectPatch(patchId: String) = withContext(Dispatchers.IO) {
        val patch = dao.getPatchById(patchId) ?: return@withContext
        val run = dao.getRunById(patch.runId) ?: return@withContext
        dao.updatePatchStatus(patchId, "REJECTED", System.currentTimeMillis())
        refreshStateCollections(run, isRunning = false)
    }

    suspend fun runCompileOnly(runId: String): OrchestratorCompileResult? = withContext(Dispatchers.IO) {
        val run = dao.getRunById(runId) ?: return@withContext null
        val contract = storage.loadContract(run.workspaceId) ?: return@withContext null
        val roles = decodeRoleConfigs(run.roleConfigJson)
        executeCompileAndFixLoop(run, contract, roles, allowAutoFixThisPass = false).second
    }

    private suspend fun executeNewRun(runId: String, config: ForgeRunConfig) {
        val now = System.currentTimeMillis()
        val boundedRetries = config.maxAutoFixRetries.coerceIn(0, 5)
        val safeWsId = ForgeWorkspacePaths.sanitizeWorkspaceId(config.workspaceId)
        val existingMeta = storage.loadMeta(safeWsId)
        if (existingMeta == null) {
            storage.createWorkspace(
                safeWsId,
                WorkspaceMeta(
                    workspaceId = safeWsId,
                    projectName = config.projectName.ifBlank { "ForgeProject" },
                    status = WorkspaceStatus.CREATED,
                    createdAtEpochMs = now,
                    updatedAtEpochMs = now,
                ),
            )
        }
        val run = ForgeRunEntity(
            runId = runId,
            workspaceId = safeWsId,
            projectName = config.projectName.ifBlank { "ForgeProject" },
            userPrompt = config.userPrompt,
            currentStage = OrchestratorStage.ARCHITECT.name,
            status = "RUNNING",
            enableAutoFixLoop = config.enableAutoFixLoop,
            maxAutoFixRetries = boundedRetries,
            retryCount = 0,
            roleConfigJson = json.encodeToString(config.roleBackends),
            verifyTransport = config.verifyTransport.name,
            signingMode = config.signingMode.name,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
        )
        dao.upsertRun(run)
        _state.value = ForgeExecutionUiState(
            runId = runId,
            workspaceId = safeWsId,
            projectName = run.projectName,
            currentStage = OrchestratorStage.ARCHITECT,
            status = "RUNNING",
            isRunning = true,
            enableAutoFixLoop = config.enableAutoFixLoop,
            maxAutoFixRetries = boundedRetries,
            roleBackends = config.roleBackends,
            verifyTransport = config.verifyTransport,
            signingMode = config.signingMode,
        )
        drivePipeline(run, config.roleBackends, now)
    }

    private suspend fun executeResumeRun(runId: String) {
        val existing = dao.getRunById(runId) ?: return
        val roles = decodeRoleConfigs(existing.roleConfigJson)
        val resumed = existing.copy(status = "RUNNING", updatedAtEpochMs = System.currentTimeMillis())
        dao.upsertRun(resumed)
        syncRunToState(resumed, isRunning = true)
        drivePipeline(resumed, roles, existing.createdAtEpochMs)
    }

    private suspend fun drivePipeline(
        initialRun: ForgeRunEntity,
        roles: Map<AgentRole, RoleBackendConfig>,
        startedAtMs: Long,
    ) {
        var run = initialRun
        try {
            // Stage 1: Architect
            var contract = storage.loadContract(run.workspaceId)
            val existingCps = dao.getCheckpointsForRun(run.runId)
            val manifestDone = existingCps.any { it.stage == "ARCHITECT" && it.stepKey == "manifest" && it.status == "DONE" }
            if (contract == null || !manifestDone) {
                run = updateStage(run, OrchestratorStage.ARCHITECT, "RUNNING", startedAtMs)
                val (updatedRun, parsedContract) = runArchitectStage(run, roles[AgentRole.ARCHITECT] ?: RoleBackendConfig.LocalGguf())
                run = updatedRun
                contract = parsedContract
            }

            if (pauseRequested.get()) {
                markPaused(run, OrchestratorStage.BUILDER, "PAUSED_BY_USER", startedAtMs)
                return
            }

            // Stage 2: Builder waves
            run = updateStage(run, OrchestratorStage.BUILDER, "RUNNING", startedAtMs)
            run = runBuilderStage(run, contract, roles[AgentRole.BUILDER] ?: RoleBackendConfig.LocalGguf())

            if (pauseRequested.get()) {
                markPaused(run, OrchestratorStage.AUDITOR, "PAUSED_BY_USER", startedAtMs)
                return
            }

            // Stage 3: Static + LLM Auditor
            run = updateStage(run, OrchestratorStage.AUDITOR, "RUNNING", startedAtMs)
            run = runAuditorStage(run, contract, roles[AgentRole.AUDITOR] ?: RoleBackendConfig.LocalGguf())

            if (pauseRequested.get()) {
                markPaused(run, OrchestratorStage.COMPILE, "PAUSED_BY_USER", startedAtMs)
                return
            }

            // Stage 4: Compile & Optional Auto-Fix Loop
            val (finalRun, _) = executeCompileAndFixLoop(
                initialRun = run,
                contract = contract,
                roles = roles,
                allowAutoFixThisPass = run.enableAutoFixLoop,
            )
            run = finalRun
            _state.update { it.copy(elapsedMs = System.currentTimeMillis() - startedAtMs) }
        } catch (ce: CancellationException) {
            val cancelled = run.copy(
                currentStage = OrchestratorStage.CANCELLED.name,
                status = "CANCELLED",
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            runCatching { dao.upsertRun(cancelled) }
            syncRunToState(cancelled, isRunning = false)
            throw ce
        } catch (spend: SpendCapExceededException) {
            markPaused(run, OrchestratorStage.PAUSED, "PAUSED_FOR_REVIEW", startedAtMs, spend.message)
        } catch (t: Throwable) {
            val failed = run.copy(
                currentStage = OrchestratorStage.FAILED.name,
                status = "FAILED",
                lastErrorSummary = t.message ?: t.javaClass.simpleName,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            dao.upsertRun(failed)
            syncRunToState(failed, isRunning = false)
            appendLog(OrchestratorStage.FAILED, failed.lastErrorSummary.orEmpty(), isError = true)
        }
    }

    private suspend fun runArchitectStage(
        initialRun: ForgeRunEntity,
        backend: RoleBackendConfig,
    ): Pair<ForgeRunEntity, ForgeContract> {
        var run = initialRun
        appendLog(OrchestratorStage.ARCHITECT, "Planning file manifest and build configuration...")

        var lastErr: String? = null
        var parsed: ForgeContract? = null
        for (attempt in 1..2) {
            val prompt = if (attempt == 1) {
                "Project: ${run.projectName}\nSpecification:\n${run.userPrompt}"
            } else {
                "Fix the validation error in your previous JSON contract.\nError: $lastErr\nProject: ${run.projectName}\nSpec: ${run.userPrompt}"
            }
            val result = router.complete(
                role = AgentRole.ARCHITECT,
                config = backend,
                systemPrompt = ARCHITECT_SYSTEM_PROMPT,
                userPrompt = prompt,
                forceJsonOutput = true,
                currentRunCostUsd = run.estimatedCostUsd,
            ).getOrThrow()

            run = accumulateUsage(run, result)
            val attemptParse = ForgeJsonCodec.parseContract(result.text)
            if (attemptParse.isSuccess) {
                parsed = enforceAndroidScaffold(attemptParse.getOrThrow())
                upsertCheckpoint(
                    runId = run.runId,
                    stage = "ARCHITECT",
                    stepKey = "manifest",
                    status = "DONE",
                    backendLabel = result.backendLabel,
                    promptTokens = result.promptTokens,
                    completionTokens = result.completionTokens,
                    estimatedCostUsd = result.estimatedCostUsd,
                    payload = ForgeJsonCodec.encodeContract(parsed),
                )
                break
            } else {
                lastErr = attemptParse.exceptionOrNull()?.message ?: "Invalid contract JSON"
                upsertCheckpoint(
                    runId = run.runId,
                    stage = "ARCHITECT",
                    stepKey = "manifest_attempt_$attempt",
                    status = "FAILED",
                    backendLabel = result.backendLabel,
                    promptTokens = result.promptTokens,
                    completionTokens = result.completionTokens,
                    estimatedCostUsd = result.estimatedCostUsd,
                    payload = result.text,
                )
            }
        }

        val finalContract = parsed ?: throw IllegalStateException("Architect failed validation: $lastErr")
        storage.saveContract(run.workspaceId, finalContract)
        run = run.copy(projectName = finalContract.projectName, updatedAtEpochMs = System.currentTimeMillis())
        dao.upsertRun(run)
        refreshStateCollections(run, isRunning = true)
        appendLog(OrchestratorStage.ARCHITECT, "Contract locked with ${finalContract.files.size} files.")
        return run to finalContract
    }

    private suspend fun runBuilderStage(
        initialRun: ForgeRunEntity,
        contract: ForgeContract,
        backend: RoleBackendConfig,
    ): ForgeRunEntity {
        var run = initialRun
        val waves = computeTopologicalWaves(contract)
        val existingCps = dao.getCheckpointsForRun(run.runId)
        val doneKeys = existingCps
            .filter { it.stage == "BUILDER" && it.status == "DONE" }
            .mapTo(mutableSetOf()) { it.stepKey }

        val maxConcurrency = if (backend is RoleBackendConfig.LocalGguf) 1 else 3
        val semaphore = Semaphore(maxConcurrency)

        for ((waveIdx, wave) in waves.withIndex()) {
            if (pauseRequested.get()) break
            appendLog(OrchestratorStage.BUILDER, "Wave ${waveIdx + 1}/${waves.size}: ${wave.size} file(s)")
            val waveResults = coroutineScope {
                wave.map { fileSpec ->
                    async(Dispatchers.IO) {
                        val normPath = ForgeContract.normalizeRelativePath(fileSpec.path)
                        val stepKey = "file:$normPath"
                        val existingContent = storage.readProjectFile(run.workspaceId, normPath)
                        if (stepKey in doneKeys && !existingContent.isNullOrBlank()) {
                            appendLog(OrchestratorStage.BUILDER, "Skipped completed $normPath")
                            return@async null
                        }
                        semaphore.withPermit {
                            val deps = contract.dependencySignatureContextFor(fileSpec).joinToString("\n") {
                                "- ${it.path}: ${it.exports.joinToString(", ").ifBlank { it.purpose }}"
                            }
                            val prompt = buildString {
                                appendLine("FILE_PATH: $normPath")
                                appendLine("PURPOSE: ${fileSpec.purpose}")
                                appendLine("PROJECT: ${contract.projectName} (${contract.packageOrModuleRoot})")
                                if (deps.isNotBlank()) {
                                    appendLine("DEPENDENCIES:")
                                    appendLine(deps)
                                }
                                appendLine("USER_SPEC: ${run.userPrompt}")
                            }
                            val completion = router.complete(
                                role = AgentRole.BUILDER,
                                config = backend,
                                systemPrompt = BUILDER_SYSTEM_PROMPT,
                                userPrompt = prompt,
                                currentRunCostUsd = run.estimatedCostUsd,
                            ).getOrThrow()

                            val cleaned = stripMarkdownFences(completion.text)
                            storage.writeProjectFile(run.workspaceId, normPath, cleaned)
                            upsertCheckpoint(
                                runId = run.runId,
                                stage = "BUILDER",
                                stepKey = stepKey,
                                status = "DONE",
                                backendLabel = completion.backendLabel,
                                promptTokens = completion.promptTokens,
                                completionTokens = completion.completionTokens,
                                estimatedCostUsd = completion.estimatedCostUsd,
                                payload = "bytes=${cleaned.length}",
                            )
                            appendLog(OrchestratorStage.BUILDER, "Generated $normPath")
                            completion
                        }
                    }
                }.awaitAll()
            }

            for (comp in waveResults.filterNotNull()) {
                run = accumulateUsage(run, comp)
            }
            dao.upsertRun(run)
            refreshStateCollections(run, isRunning = true)
        }
        return run
    }

    private suspend fun runAuditorStage(
        initialRun: ForgeRunEntity,
        contract: ForgeContract,
        backend: RoleBackendConfig,
    ): ForgeRunEntity {
        var run = initialRun
        val report = StaticProjectAuditor.audit(storage, run.workspaceId, contract)
        _state.update {
            it.copy(
                diagnostics = report.diagnostics,
                requiresFullGradleEscalation = report.requiresFullGradleEscalation,
                escalationReasons = report.escalationReasons,
            )
        }
        upsertCheckpoint(
            runId = run.runId,
            stage = "AUDITOR",
            stepKey = "static",
            status = "DONE",
            backendLabel = "StaticProjectAuditor",
            promptTokens = 0L,
            completionTokens = 0L,
            estimatedCostUsd = 0.0,
            payload = json.encodeToString(report.diagnostics),
        )
        appendLog(
            OrchestratorStage.AUDITOR,
            "Static audit found ${report.diagnostics.size} item(s)." +
                if (report.requiresFullGradleEscalation) " Escalation recommended." else "",
        )

        val prompt = buildString {
            appendLine("Review static findings and file index. Return {\"status\":\"PASS\"} or unified diffs.")
            appendLine("FILES: ${contract.files.joinToString(", ") { it.path }}")
            if (report.diagnostics.isNotEmpty()) {
                appendLine("FINDINGS:")
                report.diagnostics.forEach { appendLine("[${it.severity}] ${it.filePath}:${it.line ?: 0} ${it.message}") }
            }
        }
        val auditRes = router.complete(
            role = AgentRole.AUDITOR,
            config = backend,
            systemPrompt = AUDITOR_SYSTEM_PROMPT,
            userPrompt = prompt,
            currentRunCostUsd = run.estimatedCostUsd,
        )
        auditRes.onSuccess { completion ->
            run = accumulateUsage(run, completion)
            val diffs = UnifiedDiffEngine.parseDiffs(completion.text)
            for (diff in diffs) {
                val applyStatus = if (run.enableAutoFixLoop) {
                    val res = UnifiedDiffEngine.applyToWorkspace(storage, run.workspaceId, diff)
                    if (res is DiffApplyResult.Applied) "ACCEPTED" else "APPLY_FAILED"
                } else {
                    "PENDING_REVIEW"
                }
                dao.upsertPatch(
                    ForgePatchEntity(
                        patchId = UUID.randomUUID().toString(),
                        runId = run.runId,
                        attemptNumber = 0,
                        targetFilePath = diff.targetPath,
                        unifiedDiff = diff.rawDiff,
                        rationale = "Auditor remediation",
                        diagnosticsJson = "[]",
                        status = applyStatus,
                        createdAtEpochMs = System.currentTimeMillis(),
                        resolvedAtEpochMs = if (applyStatus == "PENDING_REVIEW") null else System.currentTimeMillis(),
                    ),
                )
            }
            upsertCheckpoint(
                runId = run.runId,
                stage = "AUDITOR",
                stepKey = "llm",
                status = "DONE",
                backendLabel = completion.backendLabel,
                promptTokens = completion.promptTokens,
                completionTokens = completion.completionTokens,
                estimatedCostUsd = completion.estimatedCostUsd,
                payload = completion.text,
            )
            dao.upsertRun(run)
            refreshStateCollections(run, isRunning = true)
        }.onFailure { err ->
            appendLog(OrchestratorStage.AUDITOR, "LLM audit skipped: ${err.message}", isError = true)
        }
        return run
    }

    private suspend fun executeCompileAndFixLoop(
        initialRun: ForgeRunEntity,
        contract: ForgeContract,
        roles: Map<AgentRole, RoleBackendConfig>,
        allowAutoFixThisPass: Boolean,
    ): Pair<ForgeRunEntity, OrchestratorCompileResult> {
        var run = initialRun
        val transport = runCatching { VerifyTransport.valueOf(run.verifyTransport) }
            .getOrDefault(VerifyTransport.ON_DEVICE_COMPILER)
        val signingMode = runCatching { SigningMode.valueOf(run.signingMode) }
            .getOrDefault(SigningMode.DEBUG_AUTO)

        var lastCompile = OrchestratorCompileResult(false, -1, "Compile not started", null)

        while (true) {
            run = run.copy(
                currentStage = OrchestratorStage.COMPILE.name,
                status = "RUNNING",
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            dao.upsertRun(run)
            syncRunToState(run, isRunning = true)

            val attempt = run.retryCount + 1
            val treeDir = storage.getTreeDirectory(run.workspaceId)
            lastCompile = compileDispatcher.compile(
                request = OrchestratorCompileRequest(
                    runId = run.runId,
                    workspaceId = run.workspaceId,
                    attemptNumber = attempt,
                    transport = transport,
                    signingMode = signingMode,
                ),
                onProgress = { pct, msg ->
                    _state.update { it.copy(compileProgressPercent = pct, compileProgressMessage = msg) }
                },
                onLogLine = { line, isErr ->
                    appendLog(OrchestratorStage.COMPILE, line, isError = isErr)
                },
            )

            // Persist FULL raw log on disk; cap SQLite checkpoint payload at 64 KB
            storage.saveBuildErrors(run.workspaceId, lastCompile.rawLog)
            val parsedDiags = lastCompile.diagnostics.ifEmpty {
                CompilerDiagnosticParser.parse(lastCompile.rawLog, workspaceTreeRoot = treeDir)
            }
            _state.update { it.copy(diagnostics = parsedDiags) }

            val cpPayload = truncateToMaxUtf8Bytes(lastCompile.rawLog, MAX_CHECKPOINT_PAYLOAD_BYTES)
            upsertCheckpoint(
                runId = run.runId,
                stage = "COMPILE",
                stepKey = "attempt:$attempt",
                status = if (lastCompile.success) "DONE" else "FAILED",
                backendLabel = transport.name,
                promptTokens = 0L,
                completionTokens = 0L,
                estimatedCostUsd = 0.0,
                payload = cpPayload,
            )

            if (lastCompile.success) {
                run = run.copy(
                    currentStage = OrchestratorStage.COMPLETED.name,
                    status = "SUCCEEDED",
                    outputApkPath = lastCompile.outputApkPath,
                    lastErrorSummary = null,
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
                dao.upsertRun(run)
                syncRunToState(run, isRunning = false)
                appendLog(OrchestratorStage.COMPLETED, "BUILD SUCCESSFUL${lastCompile.outputApkPath?.let { " -> $it" }.orEmpty()}")
                return run to lastCompile
            }

            val canRetry = allowAutoFixThisPass &&
                run.enableAutoFixLoop &&
                !pauseRequested.get() &&
                run.retryCount < run.maxAutoFixRetries

            if (!canRetry) {
                val summary = parsedDiags.firstOrNull()?.message
                    ?: lastCompile.rawLog.lineSequence().firstOrNull { it.isNotBlank() }?.take(200)
                    ?: "Compilation failed."
                run = run.copy(
                    currentStage = OrchestratorStage.PAUSED.name,
                    status = "PAUSED_FOR_REVIEW",
                    lastErrorSummary = summary,
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
                dao.upsertRun(run)
                syncRunToState(run, isRunning = false)
                appendLog(OrchestratorStage.PAUSED, "Build failed; paused for review ($summary).", isError = true)
                return run to lastCompile
            }

            // Stage 4b: Auto-Fix Patcher pass
            run = run.copy(
                currentStage = OrchestratorStage.FIX.name,
                retryCount = run.retryCount + 1,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            dao.upsertRun(run)
            syncRunToState(run, isRunning = true)

            val errors = parsedDiags.filter { it.severity.equals("error", ignoreCase = true) }.ifEmpty { parsedDiags }
            val byFile = errors.groupBy { ForgeContract.normalizeRelativePath(it.filePath) }.entries.take(5)
            val patcherBackend = roles[AgentRole.PATCHER] ?: RoleBackendConfig.LocalGguf()
            var anyApplied = false
            var hadApplyFailure = false

            for ((filePath, diags) in byFile) {
                val existing = storage.readProjectFile(run.workspaceId, filePath).orEmpty()
                val completion = router.complete(
                    role = AgentRole.PATCHER,
                    config = patcherBackend,
                    systemPrompt = PATCHER_SYSTEM_PROMPT,
                    userPrompt = buildPatcherPrompt(filePath, existing, diags),
                    currentRunCostUsd = run.estimatedCostUsd,
                ).getOrThrow()

                run = accumulateUsage(run, completion)
                val diffs = UnifiedDiffEngine.parseDiffs(completion.text)
                if (diffs.isEmpty()) {
                    hadApplyFailure = true
                    dao.upsertPatch(
                        ForgePatchEntity(
                            patchId = UUID.randomUUID().toString(),
                            runId = run.runId,
                            attemptNumber = run.retryCount,
                            targetFilePath = filePath,
                            unifiedDiff = completion.text.take(4096),
                            rationale = "Malformed patch output (no unified diff hunks)",
                            diagnosticsJson = json.encodeToString(diags.map { it.stableId() }),
                            status = "APPLY_FAILED",
                            createdAtEpochMs = System.currentTimeMillis(),
                            resolvedAtEpochMs = System.currentTimeMillis(),
                        ),
                    )
                    continue
                }
                for (diff in diffs) {
                    val res = UnifiedDiffEngine.applyToWorkspace(storage, run.workspaceId, diff)
                    val ok = res is DiffApplyResult.Applied
                    if (ok) anyApplied = true else hadApplyFailure = true
                    dao.upsertPatch(
                        ForgePatchEntity(
                            patchId = UUID.randomUUID().toString(),
                            runId = run.runId,
                            attemptNumber = run.retryCount,
                            targetFilePath = diff.targetPath,
                            unifiedDiff = diff.rawDiff,
                            rationale = if (ok) "Auto-fix retry #${run.retryCount}" else "Patch failed: $res",
                            diagnosticsJson = json.encodeToString(diags.map { it.stableId() }),
                            status = if (ok) "ACCEPTED" else "APPLY_FAILED",
                            createdAtEpochMs = System.currentTimeMillis(),
                            resolvedAtEpochMs = System.currentTimeMillis(),
                        ),
                    )
                }
            }

            dao.upsertRun(run)
            refreshStateCollections(run, isRunning = true)

            if (hadApplyFailure || !anyApplied) {
                run = run.copy(
                    currentStage = OrchestratorStage.PAUSED.name,
                    status = "PAUSED_FOR_REVIEW",
                    lastErrorSummary = "Patcher could not apply a clean unified diff; paused for review.",
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
                dao.upsertRun(run)
                syncRunToState(run, isRunning = false)
                appendLog(OrchestratorStage.PAUSED, run.lastErrorSummary.orEmpty(), isError = true)
                return run to lastCompile
            }
        }
    }

    private fun enforceAndroidScaffold(contract: ForgeContract): ForgeContract {
        val existing = contract.files.map { ForgeContract.normalizeRelativePath(it.path) }.toSet()
        val additions = mutableListOf<ForgeFileSpec>()
        val mandatory = listOf(
            ForgeFileSpec("settings.gradle.kts", "Gradle settings scaffold", generationTier = GenerationTier.ARCHITECT_CRITICAL),
            ForgeFileSpec("build.gradle.kts", "Root Gradle build script", generationTier = GenerationTier.ARCHITECT_CRITICAL),
            ForgeFileSpec("app/build.gradle.kts", "App module Gradle script", generationTier = GenerationTier.ARCHITECT_CRITICAL),
            ForgeFileSpec("app/src/main/AndroidManifest.xml", "Android manifest", generationTier = GenerationTier.ARCHITECT_CRITICAL),
            ForgeFileSpec("app/src/main/res/values/strings.xml", "String resources", generationTier = GenerationTier.ARCHITECT_CRITICAL),
            ForgeFileSpec("app/src/main/res/values/themes.xml", "App theme resources", generationTier = GenerationTier.ARCHITECT_CRITICAL),
        )
        for (req in mandatory) {
            if (req.path !in existing) {
                additions += req
            }
        }
        return if (additions.isEmpty()) contract else contract.copy(files = additions + contract.files)
    }

    private fun computeTopologicalWaves(contract: ForgeContract): List<List<ForgeFileSpec>> {
        val byPath = contract.files.associateBy { ForgeContract.normalizeRelativePath(it.path) }
        val inDegree = mutableMapOf<String, Int>()
        val dependents = mutableMapOf<String, MutableList<String>>()
        for (path in byPath.keys) {
            inDegree[path] = 0
            dependents[path] = mutableListOf()
        }
        for (spec in contract.files) {
            val target = ForgeContract.normalizeRelativePath(spec.path)
            for (rawDep in spec.dependsOn) {
                val dep = ForgeContract.normalizeRelativePath(rawDep)
                if (dep in byPath && dep != target) {
                    inDegree[target] = (inDegree[target] ?: 0) + 1
                    dependents[dep]!!.add(target)
                }
            }
        }

        val waves = mutableListOf<List<ForgeFileSpec>>()
        val remaining = byPath.keys.toMutableSet()
        while (remaining.isNotEmpty()) {
            val ready = remaining
                .filter { (inDegree[it] ?: 0) == 0 }
                .sortedWith(
                    compareBy<String>(
                        { if (byPath[it]!!.generationTier == GenerationTier.ARCHITECT_CRITICAL) 0 else 1 },
                        { it },
                    ),
                )
            if (ready.isEmpty()) {
                throw IllegalStateException("Dependency cycle detected among files: ${remaining.sorted().joinToString(" -> ")}")
            }
            waves += ready.map { byPath[it]!! }
            for (node in ready) {
                remaining.remove(node)
                for (next in dependents[node].orEmpty()) {
                    inDegree[next] = (inDegree[next] ?: 1) - 1
                }
            }
        }
        return waves
    }

    private suspend fun upsertCheckpoint(
        runId: String,
        stage: String,
        stepKey: String,
        status: String,
        backendLabel: String,
        promptTokens: Long,
        completionTokens: Long,
        estimatedCostUsd: Double,
        payload: String,
    ) {
        val capped = truncateToMaxUtf8Bytes(payload, MAX_CHECKPOINT_PAYLOAD_BYTES)
        val id = "${runId}_${stage}_${stepKey}".hashCode().toUInt().toString(16) + "_$stage"
        dao.upsertCheckpoint(
            ForgeCheckpointEntity(
                checkpointId = id,
                runId = runId,
                stage = stage,
                stepKey = stepKey,
                status = status,
                backendLabel = backendLabel,
                promptTokens = promptTokens,
                completionTokens = completionTokens,
                estimatedCostUsd = estimatedCostUsd,
                payloadJson = capped,
                updatedAtEpochMs = System.currentTimeMillis(),
            ),
        )
    }

    private fun accumulateUsage(run: ForgeRunEntity, result: RoleCompletionResult): ForgeRunEntity =
        run.copy(
            totalPromptTokens = run.totalPromptTokens + result.promptTokens,
            totalCompletionTokens = run.totalCompletionTokens + result.completionTokens,
            estimatedCostUsd = run.estimatedCostUsd + result.estimatedCostUsd,
            updatedAtEpochMs = System.currentTimeMillis(),
        )

    private suspend fun updateStage(
        run: ForgeRunEntity,
        stage: OrchestratorStage,
        status: String,
        startedAtMs: Long,
    ): ForgeRunEntity {
        val updated = run.copy(
            currentStage = stage.name,
            status = status,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        dao.upsertRun(updated)
        syncRunToState(updated, isRunning = status == "RUNNING", startedAtMs = startedAtMs)
        return updated
    }

    private suspend fun markPaused(
        run: ForgeRunEntity,
        stage: OrchestratorStage,
        status: String,
        startedAtMs: Long,
        errorSummary: String? = null,
    ) {
        val updated = run.copy(
            currentStage = stage.name,
            status = status,
            lastErrorSummary = errorSummary ?: run.lastErrorSummary,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        dao.upsertRun(updated)
        syncRunToState(updated, isRunning = false, startedAtMs = startedAtMs)
    }

    private suspend fun syncRunToState(
        run: ForgeRunEntity,
        isRunning: Boolean,
        startedAtMs: Long? = null,
    ) {
        val cps = dao.getCheckpointsForRun(run.runId)
        val patches = dao.observePatchesForRun(run.runId).first()
        _state.update {
            it.copy(
                runId = run.runId,
                workspaceId = run.workspaceId,
                projectName = run.projectName,
                currentStage = runCatching { OrchestratorStage.valueOf(run.currentStage) }
                    .getOrDefault(OrchestratorStage.ARCHITECT),
                status = run.status,
                isRunning = isRunning,
                enableAutoFixLoop = run.enableAutoFixLoop,
                maxAutoFixRetries = run.maxAutoFixRetries,
                retryCount = run.retryCount,
                elapsedMs = startedAtMs?.let { s -> System.currentTimeMillis() - s } ?: it.elapsedMs,
                totalPromptTokens = run.totalPromptTokens,
                totalCompletionTokens = run.totalCompletionTokens,
                estimatedCostUsd = run.estimatedCostUsd,
                roleBackends = decodeRoleConfigs(run.roleConfigJson),
                verifyTransport = runCatching { VerifyTransport.valueOf(run.verifyTransport) }
                    .getOrDefault(VerifyTransport.ON_DEVICE_COMPILER),
                signingMode = runCatching { SigningMode.valueOf(run.signingMode) }
                    .getOrDefault(SigningMode.DEBUG_AUTO),
                checkpoints = cps,
                patches = patches,
                outputApkPath = run.outputApkPath,
                lastErrorSummary = run.lastErrorSummary,
            )
        }
    }

    private suspend fun refreshStateCollections(run: ForgeRunEntity, isRunning: Boolean) {
        syncRunToState(run, isRunning = isRunning)
    }

    private fun decodeRoleConfigs(raw: String): Map<AgentRole, RoleBackendConfig> =
        runCatching { json.decodeFromString<Map<AgentRole, RoleBackendConfig>>(raw) }
            .getOrDefault(defaultRoleBackends())

    private fun appendLog(stage: OrchestratorStage, message: String, isError: Boolean = false) {
        _state.update { current ->
            val updated = (current.logs + AgentLogEntry(System.currentTimeMillis(), stage, message, isError))
                .takeLast(500)
            current.copy(logs = updated)
        }
    }

    private fun buildPatcherPrompt(
        filePath: String,
        content: String,
        diagnostics: List<com.chumpautomation.forgepal.theforge.CompilerDiagnostic>,
    ): String = buildString {
        appendLine("Return ONLY a strict unified diff (--- a/$filePath, +++ b/$filePath, @@ ... @@).")
        appendLine("DIAGNOSTICS:")
        diagnostics.forEach { d ->
            appendLine("- [${d.severity}] ${d.filePath}:${d.line ?: 0}:${d.column ?: 0} ${d.message}")
        }
        appendLine("CURRENT_FILE ($filePath):")
        appendLine(content)
    }

    private fun stripMarkdownFences(rawText: String): String {
        val lines = rawText.trim().lines()
        if (lines.size >= 2 && lines.first().trimStart().startsWith("```")) {
            val endIdx = if (lines.last().trim() == "```") lines.lastIndex else lines.size
            if (endIdx > 1) return lines.subList(1, endIdx).joinToString("\n")
        }
        return rawText
    }

    companion object {
        const val MAX_CHECKPOINT_PAYLOAD_BYTES = 64 * 1024

        private const val ARCHITECT_SYSTEM_PROMPT =
            "You are the ForgePal Architect agent. Output ONLY valid JSON matching ForgeContract v1 (schemaVersion=1)."
        private const val BUILDER_SYSTEM_PROMPT =
            "You are the ForgePal Builder agent. Output ONLY the raw contents of the requested source file."
        private const val AUDITOR_SYSTEM_PROMPT =
            "You are the ForgePal Static & Dependency Auditor. Output {\"status\":\"PASS\"} or strict unified diffs."
        private const val PATCHER_SYSTEM_PROMPT =
            "You are the ForgePal Patcher agent. Output ONLY strict unified diffs fixing the listed diagnostics."

        internal fun truncateToMaxUtf8Bytes(text: String, maxBytes: Int): String {
            val bytes = text.toByteArray(Charsets.UTF_8)
            if (bytes.size <= maxBytes) return text
            val suffix = "\n...[truncated to 64KB in SQLite; full log in build_errors.log]".toByteArray(Charsets.UTF_8)
            val keep = (maxBytes - suffix.size).coerceAtLeast(0)
            var end = keep
            while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) {
                end--
            }
            return String(bytes, 0, end, Charsets.UTF_8) + String(suffix, Charsets.UTF_8)
        }
    }
}
