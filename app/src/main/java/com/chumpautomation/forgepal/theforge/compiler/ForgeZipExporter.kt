package com.chumpautomation.forgepal.theforge.compiler

import com.chumpautomation.forgepal.theforge.data.ForgeWorkspaceStorage
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object ForgeZipExporter {
    private val EXCLUDED_PREFIXES = listOf(
        ".git/",
        ".gradle/",
        ".idea/",
        "build/",
        "app/build/",
        "local.properties",
    )

    fun exportWorkspaceZip(
        storage: ForgeWorkspaceStorage,
        workspaceId: String,
        projectName: String,
        exportCacheDir: File,
    ): Result<File> = runCatching {
        val treeDir = storage.getTreeDirectory(workspaceId)
        require(treeDir.exists() && treeDir.isDirectory) {
            "Workspace tree not found for '$workspaceId'."
        }
        if (!exportCacheDir.exists()) exportCacheDir.mkdirs()

        val safeName = projectName
            .replace(Regex("[^A-Za-z0-9._-]+"), "-")
            .trim('-', '.')
            .ifBlank { "forgepal-project" }
        val zipFile = File(exportCacheDir, "${safeName}.zip")
        val tmpZip = File(exportCacheDir, "${safeName}.zip.tmp")
        if (tmpZip.exists()) tmpZip.delete()

        val canonicalTree = treeDir.canonicalFile
        var entryCount = 0

        ZipOutputStream(FileOutputStream(tmpZip)).use { zos ->
            treeDir.walkTopDown()
                .filter { it.isFile }
                .sortedBy { it.relativeTo(treeDir).invariantSeparatorsPath }
                .forEach { file ->
                    val canonicalFile = file.canonicalFile
                    if (!canonicalFile.path.startsWith(canonicalTree.path + File.separator)) return@forEach
                    val rel = file.relativeTo(treeDir).invariantSeparatorsPath
                    if (rel.isBlank() || rel.startsWith("/") || rel.contains("..") || shouldExclude(rel)) {
                        return@forEach
                    }
                    zos.putNextEntry(ZipEntry(rel))
                    file.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                    entryCount++
                }
        }

        if (entryCount == 0) {
            tmpZip.delete()
            throw IllegalStateException("Workspace '$projectName' has no exportable files.")
        }

        if (zipFile.exists()) zipFile.delete()
        if (!tmpZip.renameTo(zipFile)) {
            tmpZip.copyTo(zipFile, overwrite = true)
            tmpZip.delete()
        }
        zipFile
    }

    private fun shouldExclude(relPath: String): Boolean {
        val norm = relPath.replace('\\', '/')
        return EXCLUDED_PREFIXES.any { prefix ->
            if (prefix.endsWith("/")) {
                norm.startsWith(prefix) || norm.contains("/$prefix")
            } else {
                norm == prefix || norm.endsWith("/$prefix")
            }
        }
    }
}
