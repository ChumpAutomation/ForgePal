package com.chumpautomation.forgepal.theforge.data

import com.chumpautomation.forgepal.theforge.ForgeContract
import com.chumpautomation.forgepal.theforge.ForgeWorkspacePaths
import com.chumpautomation.forgepal.theforge.WorkspaceMeta
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class ForgeWorkspaceStorage(
    private val filesDir: File,
) {
    private val lock = Any()

    private val json: Json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val rootDir: File = File(filesDir, ForgeWorkspacePaths.WORKSPACES_ROOT_DIR)

    fun createWorkspace(workspaceId: String, initialMeta: WorkspaceMeta): File = synchronized(lock) {
        val workspaceDir = resolveWorkspaceDir(workspaceId)
        val treeDir = ForgeWorkspacePaths.treeRoot(workspaceDir)
        if (!treeDir.exists() && !treeDir.mkdirs()) {
            throw IllegalStateException("Failed to create workspace tree directory: ${treeDir.absolutePath}")
        }
        val normalizedMeta = initialMeta.copy(
            workspaceId = ForgeWorkspacePaths.sanitizeWorkspaceId(workspaceId),
        )
        writeAtomicUtf8(
            target = ForgeWorkspacePaths.metaFile(workspaceDir),
            content = json.encodeToString(normalizedMeta),
        )
        workspaceDir
    }

    fun listWorkspaces(): List<WorkspaceMeta> = synchronized(lock) {
        if (!rootDir.exists() || !rootDir.isDirectory) return emptyList()
        val children = rootDir.listFiles() ?: return emptyList()
        children
            .asSequence()
            .filter { it.isDirectory }
            .mapNotNull { dir ->
                val metaFile = ForgeWorkspacePaths.metaFile(dir)
                if (!metaFile.exists() || !metaFile.isFile) return@mapNotNull null
                runCatching {
                    json.decodeFromString<WorkspaceMeta>(metaFile.readText(Charsets.UTF_8))
                }.getOrNull()
            }
            .sortedWith(
                compareByDescending<WorkspaceMeta> { it.updatedAtEpochMs }
                    .thenByDescending { it.createdAtEpochMs },
            )
            .toList()
    }

    fun saveMeta(workspaceId: String, meta: WorkspaceMeta) {
        synchronized(lock) {
            val workspaceDir = ensureWorkspaceDir(workspaceId)
            writeAtomicUtf8(
                target = ForgeWorkspacePaths.metaFile(workspaceDir),
                content = json.encodeToString(meta),
            )
        }
    }

    fun loadMeta(workspaceId: String): WorkspaceMeta? = synchronized(lock) {
        val workspaceDir = resolveWorkspaceDir(workspaceId)
        val metaFile = ForgeWorkspacePaths.metaFile(workspaceDir)
        if (!metaFile.exists() || !metaFile.isFile) return@synchronized null
        runCatching {
            json.decodeFromString<WorkspaceMeta>(metaFile.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    fun saveContract(workspaceId: String, contract: ForgeContract) {
        synchronized(lock) {
            val workspaceDir = ensureWorkspaceDir(workspaceId)
            writeAtomicUtf8(
                target = ForgeWorkspacePaths.contractsFile(workspaceDir),
                content = json.encodeToString(contract),
            )
        }
    }

    fun loadContract(workspaceId: String): ForgeContract? = synchronized(lock) {
        val workspaceDir = resolveWorkspaceDir(workspaceId)
        val contractFile = ForgeWorkspacePaths.contractsFile(workspaceDir)
        if (!contractFile.exists() || !contractFile.isFile) return@synchronized null
        runCatching {
            json.decodeFromString<ForgeContract>(contractFile.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    fun writeProjectFile(workspaceId: String, relativePath: String, content: String): File = synchronized(lock) {
        val workspaceDir = ensureWorkspaceDir(workspaceId)
        val treeDir = ForgeWorkspacePaths.treeRoot(workspaceDir)
        if (!treeDir.exists()) {
            treeDir.mkdirs()
        }
        val targetFile = ForgeWorkspacePaths.resolveTreeFile(workspaceDir, relativePath)
            ?: throw IllegalArgumentException("Invalid or unsafe relative path: '$relativePath'")
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw IllegalStateException("Failed to create parent directory: ${parent.absolutePath}")
        }
        writeAtomicUtf8(target = targetFile, content = content)
        targetFile
    }

    fun readProjectFile(workspaceId: String, relativePath: String): String? = synchronized(lock) {
        val workspaceDir = resolveWorkspaceDir(workspaceId)
        val targetFile = ForgeWorkspacePaths.resolveTreeFile(workspaceDir, relativePath)
            ?: return@synchronized null
        if (!targetFile.exists() || !targetFile.isFile) return@synchronized null
        runCatching { targetFile.readText(Charsets.UTF_8) }.getOrNull()
    }

    fun saveBuildErrors(workspaceId: String, errorLog: String) {
        synchronized(lock) {
            val workspaceDir = ensureWorkspaceDir(workspaceId)
            writeAtomicUtf8(
                target = ForgeWorkspacePaths.buildErrorsLogFile(workspaceDir),
                content = errorLog,
            )
        }
    }

    fun loadBuildErrors(workspaceId: String): String? = synchronized(lock) {
        val workspaceDir = resolveWorkspaceDir(workspaceId)
        val logFile = ForgeWorkspacePaths.buildErrorsLogFile(workspaceDir)
        if (!logFile.exists() || !logFile.isFile) return@synchronized null
        runCatching { logFile.readText(Charsets.UTF_8) }.getOrNull()
    }

    fun getTreeDirectory(workspaceId: String): File = synchronized(lock) {
        val workspaceDir = resolveWorkspaceDir(workspaceId)
        ForgeWorkspacePaths.treeRoot(workspaceDir).apply {
            if (!exists()) {
                mkdirs()
            }
        }
    }

    fun deleteWorkspace(workspaceId: String): Boolean = synchronized(lock) {
        val workspaceDir = resolveWorkspaceDir(workspaceId)
        if (!workspaceDir.exists()) return@synchronized false
        workspaceDir.deleteRecursively()
    }

    private fun resolveWorkspaceDir(workspaceId: String): File {
        val sanitized = ForgeWorkspacePaths.sanitizeWorkspaceId(workspaceId)
        val rootCanonical = rootDir.canonicalFile
        val candidate = File(rootCanonical, sanitized).canonicalFile
        val prefix = rootCanonical.path.trimEnd(File.separatorChar) + File.separatorChar
        require(candidate.path.startsWith(prefix)) {
            "Workspace path escapes root directory: '$workspaceId'"
        }
        return candidate
    }

    private fun ensureWorkspaceDir(workspaceId: String): File {
        return resolveWorkspaceDir(workspaceId).apply {
            if (!exists() && !mkdirs()) {
                throw IllegalStateException("Failed to create workspace directory: $absolutePath")
            }
        }
    }

    private fun writeAtomicUtf8(target: File, content: String) {
        val parent = target.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tempFile = File(parent, "${target.name}.tmp")
        tempFile.writeText(content, Charsets.UTF_8)
        if (!tempFile.renameTo(target)) {
            target.writeText(content, Charsets.UTF_8)
            tempFile.delete()
        }
    }
}
