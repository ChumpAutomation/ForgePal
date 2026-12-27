package com.chumpautomation.forgepal.theforge

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
enum class ForgeProjectType {
    @SerialName("ANDROID")
    ANDROID,

    @SerialName("WEB")
    WEB,

    @SerialName("BACKEND")
    BACKEND,
}

@Serializable
enum class ForgeBuildSystem {
    @SerialName("GRADLE_KTS")
    GRADLE_KTS,

    @SerialName("NPM")
    NPM,

    @SerialName("CARGO")
    CARGO,

    @SerialName("NONE")
    NONE,
}

@Serializable
enum class GenerationTier {
    @SerialName("ARCHITECT_CRITICAL")
    ARCHITECT_CRITICAL,

    @SerialName("FREE_BULK")
    FREE_BULK,
}

@Serializable
data class ForgeDependencySpec(
    val name: String,
    val version: String,
    val scope: String,
)

@Serializable
data class ForgeFileSpec(
    val path: String,
    val purpose: String,
    val dependsOn: List<String> = emptyList(),
    val exports: List<String> = emptyList(),
    val generationTier: GenerationTier = GenerationTier.FREE_BULK,
)

@Serializable
data class ForgeContract(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val projectName: String,
    val projectType: ForgeProjectType,
    val packageOrModuleRoot: String,
    val buildSystem: ForgeBuildSystem,
    val buildCommand: String,
    val entryPointFile: String,
    val dependencies: List<ForgeDependencySpec> = emptyList(),
    val files: List<ForgeFileSpec> = emptyList(),
    val minSdk: Int = 26,
    val targetSdk: Int = 36,
    val applicationId: String? = null,
    val composeEnabled: Boolean = true,
) {
    fun fileForPath(relativePath: String): ForgeFileSpec? {
        val normalized = normalizeRelativePath(relativePath)
        return files.firstOrNull { normalizeRelativePath(it.path) == normalized }
    }

    fun dependencySignatureContextFor(targetFile: ForgeFileSpec): List<ForgeFileSpec> {
        val directDeps = targetFile.dependsOn.mapTo(linkedSetOf()) { normalizeRelativePath(it) }
        return files.filter { candidate ->
            val candidatePath = normalizeRelativePath(candidate.path)
            candidatePath != normalizeRelativePath(targetFile.path) &&
                (candidatePath in directDeps || candidate.generationTier == GenerationTier.ARCHITECT_CRITICAL)
        }
    }

    fun validate(): List<String> {
        val errors = mutableListOf<String>()
        if (schemaVersion != CURRENT_SCHEMA_VERSION) {
            errors += "Unsupported schemaVersion=$schemaVersion (expected $CURRENT_SCHEMA_VERSION)."
        }
        if (projectName.isBlank()) {
            errors += "projectName must not be blank."
        }
        if (packageOrModuleRoot.isBlank()) {
            errors += "packageOrModuleRoot must not be blank."
        }
        if (buildSystem != ForgeBuildSystem.NONE && buildCommand.isBlank()) {
            errors += "buildCommand is required when buildSystem is $buildSystem."
        }
        if (entryPointFile.isBlank()) {
            errors += "entryPointFile must not be blank."
        }
        if (files.isEmpty()) {
            errors += "files list must contain at least one file specification."
        }

        val seenPaths = linkedSetOf<String>()
        for (file in files) {
            val normalized = normalizeRelativePath(file.path)
            if (!isSafeRelativePath(file.path)) {
                errors += "Unsafe or invalid relative path: '${file.path}'."
            } else if (!seenPaths.add(normalized)) {
                errors += "Duplicate file path in contract: '$normalized'."
            }
            if (file.purpose.isBlank()) {
                errors += "File '$normalized' must specify a non-blank purpose."
            }
        }

        val normalizedEntry = normalizeRelativePath(entryPointFile)
        if (entryPointFile.isNotBlank() && normalizedEntry !in seenPaths) {
            errors += "entryPointFile '$normalizedEntry' is missing from contract files."
        }

        for (file in files) {
            for (dep in file.dependsOn) {
                val normalizedDep = normalizeRelativePath(dep)
                if (normalizedDep !in seenPaths) {
                    errors += "File '${file.path}' dependsOn unknown contract file '$dep'."
                }
            }
        }

        for (dep in dependencies) {
            if (dep.name.isBlank() || dep.scope.isBlank()) {
                errors += "Dependency entries must have non-blank name and scope."
            }
        }
        return errors
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1

        fun normalizeRelativePath(rawPath: String): String {
            return rawPath
                .trim()
                .replace('\\', '/')
                .removePrefix("./")
                .trimStart('/')
        }

        fun isSafeRelativePath(rawPath: String): Boolean {
            val normalized = normalizeRelativePath(rawPath)
            if (normalized.isEmpty()) return false
            if (rawPath.trim().startsWith("/")) return false
            if (normalized.contains('\u0000')) return false
            val segments = normalized.split('/')
            return segments.none { seg -> seg.isEmpty() || seg == "." || seg == ".." }
        }
    }
}

@Serializable
enum class ForgePipelinePhase {
    @SerialName("ARCHITECT")
    ARCHITECT,

    @SerialName("BULK_GENERATION")
    BULK_GENERATION,

    @SerialName("LOCAL_UTILITY")
    LOCAL_UTILITY,

    @SerialName("VERIFY_AND_PATCH")
    VERIFY_AND_PATCH,
}

@Serializable
enum class WorkspaceStatus {
    @SerialName("CREATED")
    CREATED,

    @SerialName("ARCHITECTING")
    ARCHITECTING,

    @SerialName("CONTRACT_LOCKED")
    CONTRACT_LOCKED,

    @SerialName("GENERATING")
    GENERATING,

    @SerialName("VERIFYING")
    VERIFYING,

    @SerialName("PATCHING")
    PATCHING,

    @SerialName("COMPLETED")
    COMPLETED,

    @SerialName("FAILED")
    FAILED,

    @SerialName("ABORTED")
    ABORTED,
}

@Serializable
enum class ForgeCloudProvider {
    @SerialName("AI_STUDIO")
    AI_STUDIO,

    @SerialName("OPENROUTER")
    OPENROUTER,

    @SerialName("LOCAL_GGUF")
    LOCAL_GGUF,
}

@Serializable
enum class VerificationTransport {
    @SerialName("ON_DEVICE_COMPILER")
    ON_DEVICE_COMPILER,

    @SerialName("BYO_REMOTE_SANDBOX")
    BYO_REMOTE_SANDBOX,

    @SerialName("TERMUX_RUN_COMMAND")
    TERMUX_RUN_COMMAND,

    @SerialName("GITHUB_ACTIONS")
    GITHUB_ACTIONS,

    @SerialName("MANUAL_LOG")
    MANUAL_LOG,
}

@Serializable
data class WorkspaceMeta(
    val workspaceId: String,
    val projectName: String,
    val status: WorkspaceStatus = WorkspaceStatus.CREATED,
    val currentPhase: ForgePipelinePhase = ForgePipelinePhase.ARCHITECT,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val activeProvider: ForgeCloudProvider = ForgeCloudProvider.AI_STUDIO,
    val activeModelId: String = ForgeModelDefaults.ARCHITECT_PRIMARY,
    val verificationTransport: VerificationTransport = VerificationTransport.MANUAL_LOG,
    val promptTokens: Long = 0L,
    val completionTokens: Long = 0L,
    val compileAttempts: Int = 0,
    val patchAttempts: Int = 0,
    val generatedFiles: List<String> = emptyList(),
    val failedFiles: List<String> = emptyList(),
    val lastErrorSummary: String? = null,
)

@Serializable
data class CompilerErrorDiagnostic(
    val filePath: String,
    val line: Int? = null,
    val column: Int? = null,
    val severity: String = "error",
    val message: String,
    val rawLine: String,
)

typealias CompilerDiagnostic = CompilerErrorDiagnostic

fun CompilerErrorDiagnostic.stableId(): String {
    val key = "${ForgeContract.normalizeRelativePath(filePath)}|${line ?: -1}|${column ?: -1}|${severity.lowercase()}|${message.trim()}"
    val digest = java.security.MessageDigest.getInstance("SHA-256")
        .digest(key.toByteArray(Charsets.UTF_8))
    return digest.take(8).joinToString("") { "%02x".format(it) }
}

@Serializable
data class ModelRouteTarget(
    val provider: ForgeCloudProvider,
    val modelId: String,
    val isFreeTier: Boolean,
)

object ForgeModelDefaults {
    const val ARCHITECT_PRIMARY = "gemini-4-carbon"
    const val ARCHITECT_FALLBACK = "gemini-4-neon"

    const val BULK_AI_STUDIO_PRIMARY = "gemini-helium"
    const val BULK_OPENROUTER_GLM_FREE = "z-ai/glm-5.3:free"
    const val BULK_OPENROUTER_FLINT_FREE = "recursive/flint-v1.1:free"
    const val BULK_OPENROUTER_AUTO_FREE = "openrouter/free"
    const val LOCAL_GGUF_MODEL_ID = "local-gguf-runner"

    const val AUDITOR_PRIMARY = "gemini-4-neon"
    const val AUDITOR_ESCALATION = "gemini-4-carbon"

    val architectChain: List<ModelRouteTarget> = listOf(
        ModelRouteTarget(ForgeCloudProvider.AI_STUDIO, ARCHITECT_PRIMARY, isFreeTier = false),
        ModelRouteTarget(ForgeCloudProvider.AI_STUDIO, ARCHITECT_FALLBACK, isFreeTier = false),
    )

    val bulkGenerationChain: List<ModelRouteTarget> = listOf(
        ModelRouteTarget(ForgeCloudProvider.AI_STUDIO, BULK_AI_STUDIO_PRIMARY, isFreeTier = true),
        ModelRouteTarget(ForgeCloudProvider.OPENROUTER, BULK_OPENROUTER_GLM_FREE, isFreeTier = true),
        ModelRouteTarget(ForgeCloudProvider.OPENROUTER, BULK_OPENROUTER_FLINT_FREE, isFreeTier = true),
        ModelRouteTarget(ForgeCloudProvider.OPENROUTER, BULK_OPENROUTER_AUTO_FREE, isFreeTier = true),
        ModelRouteTarget(ForgeCloudProvider.LOCAL_GGUF, LOCAL_GGUF_MODEL_ID, isFreeTier = true),
    )

    fun auditorModelForAttempt(compileFailureCount: Int): ModelRouteTarget {
        val modelId = if (compileFailureCount >= 2) AUDITOR_ESCALATION else AUDITOR_PRIMARY
        return ModelRouteTarget(ForgeCloudProvider.AI_STUDIO, modelId, isFreeTier = false)
    }
}

object ForgeWorkspacePaths {
    const val WORKSPACES_ROOT_DIR = "theforge_workspaces"
    const val WORKSPACE_META_FILE = "workspace_meta.json"
    const val CONTRACTS_FILE = "contracts.json"
    const val BUILD_ERRORS_LOG_FILE = "build_errors.log"
    const val TREE_DIR = "tree"

    fun workspaceRoot(filesDir: File, workspaceId: String): File {
        val sanitizedId = sanitizeWorkspaceId(workspaceId)
        return File(File(filesDir, WORKSPACES_ROOT_DIR), sanitizedId)
    }

    fun metaFile(workspaceDir: File): File = File(workspaceDir, WORKSPACE_META_FILE)

    fun contractsFile(workspaceDir: File): File = File(workspaceDir, CONTRACTS_FILE)

    fun buildErrorsLogFile(workspaceDir: File): File = File(workspaceDir, BUILD_ERRORS_LOG_FILE)

    fun treeRoot(workspaceDir: File): File = File(workspaceDir, TREE_DIR)

    fun resolveTreeFile(workspaceDir: File, relativePath: String): File? {
        if (!ForgeContract.isSafeRelativePath(relativePath)) return null
        val treeDir = treeRoot(workspaceDir).canonicalFile
        val normalized = ForgeContract.normalizeRelativePath(relativePath)
        val candidate = File(treeDir, normalized).canonicalFile
        val treePrefix = treeDir.path.trimEnd(File.separatorChar) + File.separatorChar
        return if (candidate.path.startsWith(treePrefix)) candidate else null
    }

    fun sanitizeWorkspaceId(rawId: String): String {
        val cleaned = rawId.trim().replace(Regex("[^A-Za-z0-9_-]"), "_")
        require(cleaned.isNotEmpty()) { "workspaceId must not be empty." }
        return cleaned.take(64)
    }
}

object ForgeJsonCodec {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
        isLenient = false
    }

    fun encodeContract(contract: ForgeContract): String = json.encodeToString(contract)

    fun parseContract(rawText: String): Result<ForgeContract> = runCatching {
        val cleaned = stripMarkdownCodeFences(rawText)
        val parsed = json.decodeFromString<ForgeContract>(cleaned)
        val errors = parsed.validate()
        require(errors.isEmpty()) {
            "Contract validation failed: ${errors.joinToString(" | ")}"
        }
        parsed
    }

    fun encodeWorkspaceMeta(meta: WorkspaceMeta): String = json.encodeToString(meta)

    fun parseWorkspaceMeta(rawText: String): Result<WorkspaceMeta> = runCatching {
        json.decodeFromString<WorkspaceMeta>(rawText)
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
}
