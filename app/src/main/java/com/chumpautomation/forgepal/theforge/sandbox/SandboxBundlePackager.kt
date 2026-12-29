package com.chumpautomation.forgepal.theforge.sandbox

import com.chumpautomation.forgepal.theforge.compiler.CompilerToolchainManager
import com.chumpautomation.forgepal.theforge.compiler.ToolchainManifest
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Deterministically packages the compiler/signer manifest and verified local toolchain
 * artifacts into a temporary bootstrap zip while strictly excluding any signing key material.
 */
object SandboxBundlePackager {
    const val DEFAULT_SIGNER_VERSION = "apksig-8.7.3-ephemeral"
    const val MANIFEST_ENTRY_NAME = "bootstrap_manifest.json"

    private val FORBIDDEN_SIGNING_EXTENSIONS = setOf(
        "jks", "keystore", "p12", "pfx", "pk8", "pem", "key", "bks", "der", "p8", "crt", "cer", "gpg", "asc",
    )

    private val FORBIDDEN_SIGNING_NAME_TOKENS = listOf(
        "keystore",
        "upload-key",
        "upload_key",
        "release_sign",
        "release-sign",
        "release_key",
        "signing_key",
        "debug.p12",
        "my-upload-key",
    )

    private val FORBIDDEN_WORKSPACE_SEGMENTS = setOf(
        ".git", ".gradle", ".idea", "build", "compiler_keys",
    )

    private val FORBIDDEN_SECRET_FILES = setOf(
        "local.properties", ".env", "credentials.json", "google-services.json",
    )

    fun isForbiddenSigningPath(relPath: String): Boolean {
        val norm = relPath.replace('\\', '/').lowercase()
        val segments = norm.split('/').filter { it.isNotEmpty() }
        if (segments.any { seg ->
                FORBIDDEN_SIGNING_NAME_TOKENS.any { token -> seg.contains(token) }
            }
        ) {
            return true
        }
        val fileName = segments.lastOrNull().orEmpty()
        val ext = fileName.substringAfterLast('.', "")
        return ext in FORBIDDEN_SIGNING_EXTENSIONS
    }

    fun isExcludedWorkspacePath(relPath: String): Boolean {
        if (isForbiddenSigningPath(relPath)) return true
        val norm = relPath.replace('\\', '/').lowercase()
        val segments = norm.split('/').filter { it.isNotEmpty() }
        if (segments.any { it in FORBIDDEN_WORKSPACE_SEGMENTS }) return true
        val fileName = segments.lastOrNull().orEmpty()
        return fileName in FORBIDDEN_SECRET_FILES || fileName.startsWith(".env.")
    }

    fun stageBundle(
        stagingDir: File,
        toolchainManager: CompilerToolchainManager?,
        signerVersion: String = DEFAULT_SIGNER_VERSION,
        maxIncludedArtifactBytes: Long = 160L * 1024L * 1024L,
    ): StagedBootstrapBundle {
        if (!stagingDir.exists()) stagingDir.mkdirs()
        // Sweep orphaned temp bundles from prior killed/OOM processes
        val staleCutoffMs = System.currentTimeMillis() - (5L * 60L * 1000L)
        stagingDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.startsWith("bootstrap-") && f.name.endsWith(".zip.tmp") && f.lastModified() < staleCutoffMs) {
                f.delete()
            }
        }

        val manifest = runCatching { toolchainManager?.loadManifest() }.getOrNull()
            ?: fallbackManifest()
        val compilerVersion = manifest.version.trim().ifBlank { "2026.12.1" }
        val cleanSignerVersion = signerVersion.trim().ifBlank { DEFAULT_SIGNER_VERSION }
        val bundleVersion = "$compilerVersion+$cleanSignerVersion"

        val toolchainRoot = runCatching { toolchainManager?.toolchainRootDir() }.getOrNull()
        val localFilesToInclude = sortedMapOf<String, File>()
        var totalIncludedBytes = 0L

        if (toolchainRoot != null && toolchainRoot.isDirectory) {
            val canonicalRoot = toolchainRoot.canonicalFile
            for (spec in manifest.artifacts.sortedBy { it.relativePath }) {
                val rel = spec.relativePath.replace('\\', '/').trimStart('/')
                if (rel.isEmpty() || rel.contains("..") || isForbiddenSigningPath(rel)) continue
                val candidate = runCatching { File(toolchainRoot, rel).canonicalFile }.getOrNull() ?: continue
                if (!candidate.path.startsWith(canonicalRoot.path + File.separator)) continue
                if (!candidate.isFile || candidate.length() == 0L) continue
                if (totalIncludedBytes + candidate.length() > maxIncludedArtifactBytes) continue
                if (CompilerToolchainManager.isPinnedSha(spec.sha256) &&
                    !CompilerToolchainManager.verifySha256(candidate, spec.sha256)
                ) {
                    throw IllegalStateException("Local toolchain artifact '${spec.id}' failed SHA-256 verification before bootstrap.")
                }
                localFilesToInclude["artifacts/$rel"] = candidate
                totalIncludedBytes += candidate.length()

                if (spec.requiresDexBootstrap) {
                    val dexRel = CompilerToolchainManager.dexRelativePath(rel)
                    if (!isForbiddenSigningPath(dexRel)) {
                        val dexCandidate = runCatching { File(toolchainRoot, dexRel).canonicalFile }.getOrNull()
                        if (dexCandidate != null &&
                            dexCandidate.path.startsWith(canonicalRoot.path + File.separator) &&
                            dexCandidate.isFile &&
                            dexCandidate.length() > 0L &&
                            totalIncludedBytes + dexCandidate.length() <= maxIncludedArtifactBytes
                        ) {
                            localFilesToInclude["artifacts/$dexRel"] = dexCandidate
                            totalIncludedBytes += dexCandidate.length()
                        }
                    }
                }
            }
        }

        val manifestJson = buildJsonObject {
            put("compilerVersion", compilerVersion)
            put("signerVersion", cleanSignerVersion)
            put("bundleVersion", bundleVersion)
            put("signingPolicy", RemoteSigningPolicy.EPHEMERAL_DEBUG_ONLY.wireValue)
            put("allowPersistentReleaseKeys", false)
            putJsonArray("artifacts") {
                manifest.artifacts.sortedBy { it.id }.forEach { spec ->
                    addJsonObject {
                        put("id", spec.id)
                        put("relativePath", spec.relativePath.replace('\\', '/'))
                        put("sha256", spec.sha256)
                        put("sizeBytes", spec.sizeBytes)
                        put("url", spec.url)
                        put("requiresDexBootstrap", spec.requiresDexBootstrap)
                        put("includedInBundle", localFilesToInclude.containsKey("artifacts/${spec.relativePath.replace('\\', '/').trimStart('/')}"))
                        put("license", spec.license)
                    }
                }
            }
        }.toString()

        val bundleFile = File(stagingDir, "bootstrap-${UUID.randomUUID().toString().take(8)}.zip.tmp")
        if (bundleFile.exists()) bundleFile.delete()

        return try {
            val buffer = ByteArray(32 * 1024)
            ZipOutputStream(BufferedOutputStream(FileOutputStream(bundleFile))).use { zos ->
                val manifestEntry = ZipEntry(MANIFEST_ENTRY_NAME).apply { time = 0L }
                zos.putNextEntry(manifestEntry)
                zos.write(manifestJson.toByteArray(Charsets.UTF_8))
                zos.closeEntry()

                for ((entryPath, file) in localFilesToInclude) {
                    check(!isForbiddenSigningPath(entryPath)) {
                        "Refusing to package signing material: $entryPath"
                    }
                    val entry = ZipEntry(entryPath).apply { time = 0L }
                    zos.putNextEntry(entry)
                    FileInputStream(file).use { input ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            zos.write(buffer, 0, read)
                        }
                    }
                    zos.closeEntry()
                }
            }

            val sha256 = sha256FileHex(bundleFile)
            StagedBootstrapBundle(
                bundleFile = bundleFile,
                compilerVersion = compilerVersion,
                signerVersion = cleanSignerVersion,
                bundleVersion = bundleVersion,
                bundleSha256 = sha256,
                sizeBytes = bundleFile.length(),
                signingPolicy = RemoteSigningPolicy.EPHEMERAL_DEBUG_ONLY,
                includedArtifactCount = localFilesToInclude.size,
            )
        } catch (t: Throwable) {
            if (bundleFile.exists()) bundleFile.delete()
            throw t
        }
    }

    fun sha256FileHex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun fallbackManifest(): ToolchainManifest = ToolchainManifest(
        version = "2026.12.1",
        minFreeDiskBytes = 524_288_000L,
        recommendedRamMb = 4096L,
        artifacts = emptyList(),
    )
}
