package com.chumpautomation.forgepal.theforge.compiler

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.StatFs
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.android.tools.r8.D8
import com.android.tools.r8.D8Command
import com.android.tools.r8.OutputMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

@Serializable
data class ToolchainArtifactSpec(
    val id: String,
    val relativePath: String,
    val url: String,
    val mirrorUrl: String? = null,
    val sha256: String,
    val sizeBytes: Long,
    val requiresDexBootstrap: Boolean = false,
    val extractEntryPath: String? = null,
    val license: String,
)

@Serializable
data class ToolchainManifest(
    val version: String,
    val minFreeDiskBytes: Long,
    val recommendedRamMb: Long,
    val artifacts: List<ToolchainArtifactSpec>,
)

data class ToolchainStatus(
    val nativeAbiSupported: Boolean,
    val nativeBinariesPresent: Boolean,
    val allArtifactsReady: Boolean,
    val allDexReadOnly: Boolean,
    val freeDiskBytes: Long,
    val totalRamMb: Long,
    val missingArtifacts: List<String>,
)

class CompilerToolchainManager(
    context: Context,
    private val nativeLibDirOverride: File? = null,
    private val toolchainRootOverride: File? = null,
    private val supportedAbisOverride: Array<String>? = null,
) {
    private val appContext = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true }

    fun toolchainRootDir(): File =
        (toolchainRootOverride ?: File(appContext.filesDir, TOOLCHAIN_DIR_NAME)).apply {
            if (!exists()) mkdirs()
        }

    fun nativeLibDir(): File =
        nativeLibDirOverride ?: File(appContext.applicationInfo.nativeLibraryDir.orEmpty())

    fun loadManifest(): ToolchainManifest {
        val raw = appContext.assets.open(MANIFEST_ASSET_PATH).bufferedReader(Charsets.UTF_8).use { it.readText() }
        return json.decodeFromString(ToolchainManifest.serializer(), raw)
    }

    fun isNativeCompilerAvailable(): Boolean {
        val abis = supportedAbisOverride ?: Build.SUPPORTED_ABIS ?: emptyArray()
        if (abis.none { it.equals("arm64-v8a", ignoreCase = true) }) return false
        val dir = nativeLibDir()
        if (!dir.exists() || !dir.isDirectory) return false
        val aapt2 = File(dir, LIB_AAPT2)
        val zipalign = File(dir, LIB_ZIPALIGN)
        return aapt2.isFile && zipalign.isFile
    }

    fun inspectStatus(manifest: ToolchainManifest = runCatching { loadManifest() }.getOrElse {
        ToolchainManifest(version = "0", minFreeDiskBytes = 524_288_000L, recommendedRamMb = 4096L, artifacts = emptyList())
    }): ToolchainStatus {
        val abis = supportedAbisOverride ?: Build.SUPPORTED_ABIS ?: emptyArray()
        val abiSupported = abis.any { it.equals("arm64-v8a", ignoreCase = true) }
        val dir = nativeLibDir()
        val binariesPresent = dir.exists() && dir.isDirectory &&
            File(dir, LIB_AAPT2).isFile && File(dir, LIB_ZIPALIGN).isFile

        val root = toolchainRootDir()
        val missing = mutableListOf<String>()
        var allReadOnly = true

        for (artifact in manifest.artifacts) {
            val file = safeResolve(root, artifact.relativePath)
            if (file == null || !file.isFile || file.length() == 0L) {
                missing += artifact.id
                continue
            }
            if (file.canWrite()) {
                allReadOnly = false
            }
            if (artifact.requiresDexBootstrap) {
                val dexFile = dexFileFor(root, artifact.relativePath)
                if (!dexFile.isFile || dexFile.length() == 0L) {
                    missing += "${artifact.id}:dex"
                } else if (dexFile.canWrite()) {
                    allReadOnly = false
                }
            }
        }

        val freeDisk = runCatching { StatFs(root.absolutePath).availableBytes }.getOrDefault(root.usableSpace)
        val totalRam = runCatching {
            val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) {
                val info = ActivityManager.MemoryInfo()
                am.getMemoryInfo(info)
                info.totalMem / (1024L * 1024L)
            } else {
                0L
            }
        }.getOrDefault(0L)

        return ToolchainStatus(
            nativeAbiSupported = abiSupported,
            nativeBinariesPresent = binariesPresent,
            allArtifactsReady = manifest.artifacts.isNotEmpty() && missing.isEmpty(),
            allDexReadOnly = allReadOnly,
            freeDiskBytes = freeDisk,
            totalRamMb = totalRam,
            missingArtifacts = missing,
        )
    }

    fun importOfflineBundleZip(
        zipInput: InputStream,
        manifest: ToolchainManifest = loadManifest(),
    ): Result<ToolchainStatus> = runCatching {
        val root = toolchainRootDir()
        val canonicalRoot = root.canonicalFile
        val artifactsByRel = manifest.artifacts.associateBy { it.relativePath.replace('\\', '/') }
        val dexTargets = manifest.artifacts
            .filter { it.requiresDexBootstrap }
            .associateBy { dexRelativePath(it.relativePath) }

        val extractedFiles = mutableListOf<File>()

        ZipInputStream(zipInput).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val rawName = entry.name.replace('\\', '/')
                if (rawName.startsWith("/") || rawName.contains("..") || rawName.contains('\u0000')) {
                    throw SecurityException("Rejected unsafe zip entry path: $rawName")
                }
                val resolved = File(root, rawName).canonicalFile
                if (!resolved.path.startsWith(canonicalRoot.path + File.separator)) {
                    throw SecurityException("Rejected zip-slip entry path: $rawName")
                }
                if (entry.isDirectory) {
                    resolved.mkdirs()
                    zis.closeEntry()
                    continue
                }
                if (rawName == "toolchain_manifest.json") {
                    zis.closeEntry()
                    continue
                }

                val spec = artifactsByRel[rawName]
                val isPreDex = dexTargets.containsKey(rawName)
                if (spec == null && !isPreDex) {
                    zis.closeEntry()
                    continue
                }

                resolved.parentFile?.mkdirs()
                val tmp = File(resolved.parentFile, "${resolved.name}.tmp")
                if (tmp.exists()) tmp.delete()
                FileOutputStream(tmp).use { out ->
                    zis.copyTo(out)
                }
                zis.closeEntry()

                if (spec != null && isPinnedSha(spec.sha256) && !verifySha256(tmp, spec.sha256)) {
                    tmp.delete()
                    throw IllegalStateException("SHA-256 verification failed for offline artifact '${spec.id}'.")
                }

                if (resolved.exists()) {
                    // Make writable only if replacing an existing read-only file isn't blocked by OS delete semantics
                    resolved.delete()
                }
                if (!tmp.renameTo(resolved)) {
                    tmp.copyTo(resolved, overwrite = true)
                    tmp.delete()
                }
                // Android 14-16+ DCL compliance: mark every loaded jar/dex strictly read-only (0444)
                resolved.setReadOnly()
                extractedFiles += resolved
            }
        }

        if (extractedFiles.isEmpty()) {
            throw IllegalArgumentException("Offline bundle archive did not contain any matching toolchain artifacts.")
        }

        inspectStatus(manifest)
    }

    fun bootstrapDexArtifact(
        inputJar: File,
        outputDexJar: File,
        minSdk: Int = 26,
    ): Result<File> = runCatching {
        require(inputJar.isFile) { "Input JAR not found: ${inputJar.absolutePath}" }
        outputDexJar.parentFile?.mkdirs()
        val tmpOut = File(outputDexJar.parentFile, "${outputDexJar.name}.tmp.jar")
        if (tmpOut.exists()) tmpOut.delete()
        val cmd = D8Command.builder()
            .addProgramFiles(inputJar.toPath())
            .setOutput(tmpOut.toPath(), OutputMode.DexIndexed)
            .setMinApiLevel(minSdk)
            .build()
        D8.run(cmd)
        if (outputDexJar.exists()) outputDexJar.delete()
        if (!tmpOut.renameTo(outputDexJar)) {
            tmpOut.copyTo(outputDexJar, overwrite = true)
            tmpOut.delete()
        }
        outputDexJar.setReadOnly()
        outputDexJar
    }

    fun enqueueDownload(context: Context = appContext) {
        val request = OneTimeWorkRequestBuilder<ToolchainDownloadWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .setRequiresStorageNotLow(true)
                    .build(),
            )
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            TOOLCHAIN_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    private fun safeResolve(root: File, relativePath: String): File? {
        val normalized = relativePath.replace('\\', '/')
        if (normalized.startsWith("/") || normalized.contains("..")) return null
        val rootCanonical = root.canonicalFile
        val candidate = File(root, normalized).canonicalFile
        return if (candidate.path.startsWith(rootCanonical.path + File.separator)) candidate else null
    }

    companion object {
        const val TOOLCHAIN_DIR_NAME = "toolchain"
        const val MANIFEST_ASSET_PATH = "toolchain_manifest.json"
        const val LIB_AAPT2 = "libaapt2.so"
        const val LIB_ZIPALIGN = "libzipalign.so"
        const val TOOLCHAIN_WORK_NAME = "forgepal_toolchain_download"

        fun dexRelativePath(jarRelativePath: String): String =
            if (jarRelativePath.endsWith(".jar", ignoreCase = true)) {
                jarRelativePath.dropLast(4) + ".dex.jar"
            } else {
                "$jarRelativePath.dex.jar"
            }

        fun dexFileFor(root: File, jarRelativePath: String): File =
            File(root, dexRelativePath(jarRelativePath))

        fun sha256Hex(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    md.update(buf, 0, read)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        fun verifySha256(file: File, expectedHex: String): Boolean {
            if (!file.isFile) return false
            val expected = expectedHex.trim().lowercase()
            if (expected.isEmpty()) return false
            return sha256Hex(file).equals(expected, ignoreCase = true)
        }

        fun isPinnedSha(sha256: String): Boolean {
            val s = sha256.trim()
            return s.length == 64 && s.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        }
    }
}
