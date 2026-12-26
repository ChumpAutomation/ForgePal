package com.example.core.github

import android.content.Context
import android.util.Base64
import com.example.core.governance.ToolDefinition
import com.example.core.governance.ToolExecutionResult
import com.example.core.security.AndroidKeystoreCipher
import com.example.core.security.SecretCipher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

data class GitHubPushConfig(
    val ownerRepo: String = "",
    val branch: String = "main",
    val remoteSubdir: String = "",
    val hasToken: Boolean = false,
    val maskedToken: String = "Not set",
)

data class GitHubFilePayload(
    val relativePath: String,
    val contentBytes: ByteArray,
)

data class GitHubPushSource(
    val id: String,
    val label: String,
    val directory: File,
    val fileCount: Int,
)

data class GitHubPushResult(
    val success: Boolean,
    val message: String,
    val commitSha: String? = null,
    val pushedFileCount: Int = 0,
    val repoUrl: String? = null,
)

class GitHubCredentialStore(
    context: Context,
    private val cipher: SecretCipher = AndroidKeystoreCipher(keyAlias = KEY_ALIAS),
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(loadConfig())
    val config: StateFlow<GitHubPushConfig> = _config.asStateFlow()

    fun getToken(): String {
        val enc = prefs.getString(KEY_ENCRYPTED_PAT, null) ?: return ""
        return cipher.decrypt(enc).orEmpty().trim()
    }

    fun saveConfig(
        ownerRepo: String,
        branch: String,
        remoteSubdir: String,
        personalAccessToken: String?,
    ): Result<GitHubPushConfig> {
        val cleanRepo = GitHubPushClient.validateOwnerRepo(ownerRepo)
            ?: return Result.failure(IllegalArgumentException("Use owner/repo format (e.g. acme/forgepal-project)."))
        val cleanBranch = GitHubPushClient.validateBranch(branch)
            ?: return Result.failure(IllegalArgumentException("Branch name is invalid."))
        val cleanSubdir = GitHubPushClient.normalizeRelativeSubdir(remoteSubdir)
            ?: return Result.failure(IllegalArgumentException("Remote subfolder must be a relative path without '..'."))

        val incomingToken = personalAccessToken?.trim().orEmpty()
        val effectiveToken = incomingToken.ifEmpty { getToken() }
        if (effectiveToken.isEmpty()) {
            return Result.failure(IllegalArgumentException("GitHub Personal Access Token is required."))
        }

        val editor = prefs.edit()
            .putString(KEY_OWNER_REPO, cleanRepo)
            .putString(KEY_BRANCH, cleanBranch)
            .putString(KEY_REMOTE_SUBDIR, cleanSubdir)
        if (incomingToken.isNotEmpty()) {
            editor.putString(KEY_ENCRYPTED_PAT, cipher.encrypt(incomingToken))
        }
        editor.apply()

        val next = GitHubPushConfig(
            ownerRepo = cleanRepo,
            branch = cleanBranch,
            remoteSubdir = cleanSubdir,
            hasToken = true,
            maskedToken = maskToken(effectiveToken),
        )
        _config.value = next
        return Result.success(next)
    }

    fun clearToken() {
        prefs.edit().remove(KEY_ENCRYPTED_PAT).apply()
        _config.value = _config.value.copy(hasToken = false, maskedToken = "Not set")
    }

    private fun loadConfig(): GitHubPushConfig {
        val token = getToken()
        return GitHubPushConfig(
            ownerRepo = prefs.getString(KEY_OWNER_REPO, "").orEmpty(),
            branch = prefs.getString(KEY_BRANCH, "main").orEmpty().ifBlank { "main" },
            remoteSubdir = prefs.getString(KEY_REMOTE_SUBDIR, "").orEmpty(),
            hasToken = token.isNotEmpty(),
            maskedToken = maskToken(token),
        )
    }

    private fun maskToken(token: String): String {
        val trimmed = token.trim()
        if (trimmed.isEmpty()) return "Not set"
        if (trimmed.length <= 8) return "••••" + trimmed.takeLast(2)
        return "${trimmed.take(4)}••••${trimmed.takeLast(4)}"
    }

    companion object {
        private const val PREFS_NAME = "forgepal_github_prefs"
        private const val KEY_ALIAS = "forgepal_github_pat_aes256_gcm"
        private const val KEY_OWNER_REPO = "owner_repo"
        private const val KEY_BRANCH = "branch"
        private const val KEY_REMOTE_SUBDIR = "remote_subdir"
        private const val KEY_ENCRYPTED_PAT = "pat_aes_gcm"
    }
}

/**
 * Direct GitHub REST API client pushing workspace projects or persona bundles over HTTPS.
 * Uses atomic Git Data API commits when the target branch exists, falling back cleanly
 * to the Contents API for empty repositories.
 */
class GitHubPushClient(
    private val workspaceRoot: File,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val apiBaseUrl: String = GITHUB_API_BASE_URL,
) {
    val rootDirectory: File
        get() = workspaceRoot

    fun listWorkspaceFiles(directory: File = workspaceRoot): List<File> {
        if (!directory.exists() || !directory.isDirectory) return emptyList()
        val rootCanonical = runCatching { directory.canonicalPath }.getOrNull() ?: return emptyList()
        return directory.walkTopDown()
            .filter { file ->
                file.isFile &&
                    file.length() <= MAX_SINGLE_FILE_BYTES &&
                    runCatching { file.canonicalPath.startsWith(rootCanonical + File.separator) }.getOrDefault(false)
            }
            .sortedBy { it.path }
            .toList()
    }

    fun collectWorkspacePayloads(
        includeExtras: List<GitHubFilePayload> = emptyList(),
        sourceDirectory: File = workspaceRoot,
    ): List<GitHubFilePayload> {
        val fromDisk = listWorkspaceFiles(sourceDirectory).mapNotNull { file ->
            val rel = runCatching { file.relativeTo(sourceDirectory).invariantSeparatorsPath }.getOrNull()
                ?: return@mapNotNull null
            if (!isSafeRelativePath(rel)) return@mapNotNull null
            GitHubFilePayload(relativePath = rel, contentBytes = file.readBytes())
        }
        val safeExtras = includeExtras.filter { isSafeRelativePath(it.relativePath) }
        return (fromDisk + safeExtras).take(MAX_FILES_PER_PUSH)
    }

    suspend fun testRepositoryAccess(config: GitHubPushConfig, token: String): GitHubPushResult =
        withContext(dispatcher) {
            val repo = validateOwnerRepo(config.ownerRepo)
                ?: return@withContext GitHubPushResult(false, "Invalid owner/repo format.")
            if (token.isBlank()) {
                return@withContext GitHubPushResult(false, "GitHub Personal Access Token is missing.")
            }
            val req = newRequest("$apiBaseUrl/repos/$repo", token).get().build()
            runCatching {
                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        val obj = runCatching { JSONObject(body) }.getOrNull()
                        val defaultBranch = obj?.optString("default_branch").orEmpty().ifBlank { config.branch }
                        val htmlUrl = obj?.optString("html_url").orEmpty()
                        val canPush = obj?.optJSONObject("permissions")?.optBoolean("push", true) ?: true
                        GitHubPushResult(
                            success = canPush,
                            message = if (canPush) {
                                "Connected to $repo (default branch: $defaultBranch)."
                            } else {
                                "Token can read $repo but lacks push permission."
                            },
                            repoUrl = htmlUrl.ifBlank { "https://github.com/$repo" },
                        )
                    } else {
                        val hint = when (resp.code) {
                            401 -> " (check PAT validity)"
                            403 -> " (check PAT repo permissions)"
                            404 -> " (check owner/repo or PAT access)"
                            else -> ""
                        }
                        GitHubPushResult(
                            success = false,
                            message = "GitHub HTTP ${resp.code}: ${extractGitHubError(body, token)}$hint",
                        )
                    }
                }
            }.getOrElse { err ->
                GitHubPushResult(false, "GitHub check failed (${err.javaClass.simpleName}).")
            }
        }

    suspend fun pushProject(
        config: GitHubPushConfig,
        token: String,
        commitMessage: String,
        extraFiles: List<GitHubFilePayload> = emptyList(),
        sourceDirectory: File = workspaceRoot,
    ): GitHubPushResult = withContext(dispatcher) {
        val repo = validateOwnerRepo(config.ownerRepo)
            ?: return@withContext GitHubPushResult(false, "Invalid owner/repo format.")
        val branch = validateBranch(config.branch)
            ?: return@withContext GitHubPushResult(false, "Invalid branch name.")
        val subdir = normalizeRelativeSubdir(config.remoteSubdir)
            ?: return@withContext GitHubPushResult(false, "Invalid remote subfolder path.")
        if (token.isBlank()) {
            return@withContext GitHubPushResult(false, "GitHub Personal Access Token is missing.")
        }

        val payloads = collectWorkspacePayloads(extraFiles, sourceDirectory)
        if (payloads.isEmpty()) {
            return@withContext GitHubPushResult(
                false,
                "Selected workspace has no files — pick a generated project or keep personas bundle checked.",
            )
        }

        val cleanMessage = commitMessage.trim().ifEmpty { "Push ForgePal workspace (${payloads.size} files)" }
        val prefixedPayloads = payloads.map { item ->
            val targetPath = if (subdir.isEmpty()) item.relativePath else "$subdir/${item.relativePath}"
            item.copy(relativePath = targetPath)
        }

        val atomicResult = tryAtomicGitDataPush(repo, branch, token, cleanMessage, prefixedPayloads)
        if (atomicResult != null) return@withContext atomicResult

        // Fallback for brand-new/empty repositories where git/ref/heads/{branch} does not exist yet.
        pushViaContentsApi(repo, branch, token, cleanMessage, prefixedPayloads)
    }

    private fun tryAtomicGitDataPush(
        repo: String,
        branch: String,
        token: String,
        message: String,
        files: List<GitHubFilePayload>,
    ): GitHubPushResult? {
        val refResp = runCatching {
            httpClient.newCall(newRequest("$apiBaseUrl/repos/$repo/git/ref/heads/$branch", token).get().build()).execute()
        }.getOrElse { err ->
            return GitHubPushResult(false, "Network error reading branch ref (${err.javaClass.simpleName}).")
        }

        val headCommitSha = refResp.use { resp ->
            val body = resp.body?.string().orEmpty()
            if (resp.code == 404 || resp.code == 409) return null
            if (!resp.isSuccessful) {
                return GitHubPushResult(false, "GitHub HTTP ${resp.code}: ${extractGitHubError(body, token)}")
            }
            JSONObject(body).optJSONObject("object")?.optString("sha").orEmpty()
        }
        if (headCommitSha.isBlank()) return null

        val baseTreeSha = runCatching {
            httpClient.newCall(newRequest("$apiBaseUrl/repos/$repo/git/commits/$headCommitSha", token).get().build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return GitHubPushResult(false, "GitHub HTTP ${resp.code}: ${extractGitHubError(body, token)}")
                }
                JSONObject(body).optJSONObject("tree")?.optString("sha").orEmpty()
            }
        }.getOrElse { err ->
            return GitHubPushResult(false, "Failed to read HEAD commit (${err.javaClass.simpleName}).")
        }
        if (baseTreeSha.isBlank()) return null

        val treeItems = JSONArray()
        for (file in files) {
            val blobBody = JSONObject()
                .put("content", Base64.encodeToString(file.contentBytes, Base64.NO_WRAP))
                .put("encoding", "base64")
                .toString()
            val blobSha = runCatching {
                httpClient.newCall(
                    newRequest("$apiBaseUrl/repos/$repo/git/blobs", token)
                        .post(blobBody.toRequestBody(JSON_MEDIA_TYPE))
                        .build(),
                ).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        return GitHubPushResult(false, "Blob upload HTTP ${resp.code}: ${extractGitHubError(body, token)}")
                    }
                    JSONObject(body).optString("sha")
                }
            }.getOrElse { err ->
                return GitHubPushResult(false, "Blob upload failed (${err.javaClass.simpleName}).")
            }
            treeItems.put(
                JSONObject()
                    .put("path", file.relativePath)
                    .put("mode", "100644")
                    .put("type", "blob")
                    .put("sha", blobSha),
            )
        }

        val newTreeBody = JSONObject()
            .put("base_tree", baseTreeSha)
            .put("tree", treeItems)
            .toString()
        val newTreeSha = runCatching {
            httpClient.newCall(
                newRequest("$apiBaseUrl/repos/$repo/git/trees", token)
                    .post(newTreeBody.toRequestBody(JSON_MEDIA_TYPE))
                    .build(),
            ).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return GitHubPushResult(false, "Tree create HTTP ${resp.code}: ${extractGitHubError(body, token)}")
                }
                JSONObject(body).optString("sha")
            }
        }.getOrElse { err ->
            return GitHubPushResult(false, "Tree create failed (${err.javaClass.simpleName}).")
        }

        val commitBody = JSONObject()
            .put("message", message)
            .put("tree", newTreeSha)
            .put("parents", JSONArray().put(headCommitSha))
            .toString()
        val newCommitSha = runCatching {
            httpClient.newCall(
                newRequest("$apiBaseUrl/repos/$repo/git/commits", token)
                    .post(commitBody.toRequestBody(JSON_MEDIA_TYPE))
                    .build(),
            ).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return GitHubPushResult(false, "Commit HTTP ${resp.code}: ${extractGitHubError(body, token)}")
                }
                JSONObject(body).optString("sha")
            }
        }.getOrElse { err ->
            return GitHubPushResult(false, "Commit failed (${err.javaClass.simpleName}).")
        }

        val patchBody = JSONObject()
            .put("sha", newCommitSha)
            .put("force", false)
            .toString()
        return runCatching {
            httpClient.newCall(
                newRequest("$apiBaseUrl/repos/$repo/git/refs/heads/$branch", token)
                    .patch(patchBody.toRequestBody(JSON_MEDIA_TYPE))
                    .build(),
            ).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    GitHubPushResult(false, "Ref update HTTP ${resp.code}: ${extractGitHubError(body, token)}")
                } else {
                    GitHubPushResult(
                        success = true,
                        message = "Pushed ${files.size} file(s) to $repo@$branch (${newCommitSha.take(7)}).",
                        commitSha = newCommitSha,
                        pushedFileCount = files.size,
                        repoUrl = "https://github.com/$repo/commit/$newCommitSha",
                    )
                }
            }
        }.getOrElse { err ->
            GitHubPushResult(false, "Ref update failed (${err.javaClass.simpleName}).")
        }
    }

    private fun pushViaContentsApi(
        repo: String,
        branch: String,
        token: String,
        message: String,
        files: List<GitHubFilePayload>,
    ): GitHubPushResult {
        var lastCommitSha: String? = null
        for (file in files) {
            val encodedPath = file.relativePath.split("/").joinToString("/") { seg ->
                java.net.URLEncoder.encode(seg, Charsets.UTF_8.name()).replace("+", "%20")
            }
            val existingSha = runCatching {
                httpClient.newCall(
                    newRequest("$apiBaseUrl/repos/$repo/contents/$encodedPath?ref=$branch", token).get().build(),
                ).execute().use { resp ->
                    if (resp.isSuccessful) {
                        JSONObject(resp.body?.string().orEmpty()).optString("sha").takeIf { it.isNotBlank() }
                    } else {
                        null
                    }
                }
            }.getOrNull()

            val payload = JSONObject()
                .put("message", message)
                .put("content", Base64.encodeToString(file.contentBytes, Base64.NO_WRAP))
                .put("branch", branch)
                .apply {
                    if (existingSha != null) put("sha", existingSha)
                }
                .toString()

            val result = runCatching {
                httpClient.newCall(
                    newRequest("$apiBaseUrl/repos/$repo/contents/$encodedPath", token)
                        .put(payload.toRequestBody(JSON_MEDIA_TYPE))
                        .build(),
                ).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        return GitHubPushResult(false, "Push HTTP ${resp.code} on ${file.relativePath}: ${extractGitHubError(body, token)}")
                    }
                    JSONObject(body).optJSONObject("commit")?.optString("sha")
                }
            }.getOrElse { err ->
                return GitHubPushResult(false, "Push failed on ${file.relativePath} (${err.javaClass.simpleName}).")
            }
            if (!result.isNullOrBlank()) lastCommitSha = result
        }
        return GitHubPushResult(
            success = true,
            message = "Pushed ${files.size} file(s) to $repo@$branch${lastCommitSha?.let { " (${it.take(7)})" }.orEmpty()}.",
            commitSha = lastCommitSha,
            pushedFileCount = files.size,
            repoUrl = "https://github.com/$repo/tree/$branch",
        )
    }

    private fun newRequest(url: String, token: String): Request.Builder = Request.Builder()
        .url(url)
        .header("Accept", "application/vnd.github+json")
        .header("Authorization", "Bearer $token")
        .header("X-GitHub-Api-Version", "2022-11-28")
        .header("User-Agent", "ForgePal-Android/8.0")

    companion object {
        const val GITHUB_API_BASE_URL = "https://api.github.com"
        private const val MAX_SINGLE_FILE_BYTES = 1024 * 1024L
        private const val MAX_FILES_PER_PUSH = 50
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val OWNER_REPO_REGEX = Regex("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$")
        private val BRANCH_REGEX = Regex("^[A-Za-z0-9._/-]{1,100}$")

        fun validateOwnerRepo(raw: String): String? {
            var cleaned = raw.trim()
                .removePrefix("https://github.com/")
                .removePrefix("http://github.com/")
                .removePrefix("github.com/")
                .removePrefix("git@github.com:")
                .removeSuffix(".git")
                .trim('/')
            val pathParts = cleaned.split('/').filter { it.isNotEmpty() }
            if (pathParts.size > 2) {
                cleaned = "${pathParts[0]}/${pathParts[1]}"
            }
            if (!OWNER_REPO_REGEX.matches(cleaned)) return null
            val parts = cleaned.split('/')
            if (parts.size != 2) return null
            if (parts.any { it == "." || it == ".." || it.contains("..") }) return null
            return cleaned
        }

        fun discoverPushSources(filesDir: File?, defaultWorkspace: File): List<GitHubPushSource> {
            val helperClient = GitHubPushClient(defaultWorkspace)
            val sources = mutableListOf(
                GitHubPushSource(
                    id = DEFAULT_SOURCE_ID,
                    label = "ForgePal Workspace",
                    directory = defaultWorkspace,
                    fileCount = helperClient.listWorkspaceFiles(defaultWorkspace).size,
                ),
            )
            val forgeRoot = filesDir?.let { File(it, "theforge_workspaces") }
            if (forgeRoot != null && forgeRoot.exists() && forgeRoot.isDirectory) {
                forgeRoot.listFiles()
                    ?.filter { it.isDirectory }
                    ?.sortedByDescending { it.lastModified() }
                    ?.forEach { wsDir ->
                        val treeDir = File(wsDir, "tree")
                        val count = helperClient.listWorkspaceFiles(treeDir).size
                        if (count > 0) {
                            val metaFile = File(wsDir, "workspace_meta.json")
                            val projectName = runCatching {
                                if (metaFile.exists()) {
                                    JSONObject(metaFile.readText()).optString("projectName").takeIf { it.isNotBlank() }
                                } else {
                                    null
                                }
                            }.getOrNull() ?: wsDir.name
                            sources += GitHubPushSource(
                                id = "forge:${wsDir.name}",
                                label = "Forge: $projectName",
                                directory = treeDir,
                                fileCount = count,
                            )
                        }
                    }
            }
            return sources
        }

        const val DEFAULT_SOURCE_ID = "default"

        fun validateBranch(raw: String): String? {
            val cleaned = raw.trim()
            if (cleaned.isEmpty() || cleaned.contains("..") || cleaned.startsWith("/") || cleaned.endsWith("/")) {
                return null
            }
            return if (BRANCH_REGEX.matches(cleaned)) cleaned else null
        }

        fun normalizeRelativeSubdir(raw: String): String? {
            val cleaned = raw.trim().replace('\\', '/').trim('/')
            if (cleaned.isEmpty()) return ""
            return if (isSafeRelativePath(cleaned)) cleaned else null
        }

        fun isSafeRelativePath(path: String): Boolean {
            if (path.isBlank() || path.startsWith("/") || path.contains('\u0000')) return false
            val segments = path.split('/')
            return segments.none { it.isEmpty() || it == "." || it == ".." }
        }

        internal fun extractGitHubError(rawBody: String, secretToken: String): String {
            if (rawBody.isBlank()) return "request rejected"
            val msg = runCatching {
                JSONObject(rawBody).optString("message").ifBlank { rawBody }
            }.getOrDefault(rawBody)
            val scrubbed = if (secretToken.isNotBlank()) msg.replace(secretToken, "***") else msg
            return scrubbed.replace(Regex("\\s+"), " ").trim().take(160)
        }

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()
    }
}

/**
 * ForgeGate-governed tool allowing agents to push app-private forgepal_workspace projects to GitHub.
 */
class GitHubPushTool(
    private val credentialStore: GitHubCredentialStore,
    private val pushClient: GitHubPushClient,
) : ToolDefinition {
    override val name: String = "github_push"
    override val description: String = "Commits and pushes forgepal_workspace project files to the configured GitHub repository."
    override val parametersSchemaJson: String =
        """{"type":"object","properties":{"commit_message":{"type":"string"}},"required":["commit_message"]}"""
    override val isSideEffecting: Boolean = true

    override suspend fun execute(argumentsJson: String): ToolExecutionResult {
        val message = runCatching { JSONObject(argumentsJson).optString("commit_message") }
            .getOrDefault("")
            .trim()
            .ifEmpty { "Update from ForgePal agent" }
        val token = credentialStore.getToken()
        val cfg = credentialStore.config.value
        val result = pushClient.pushProject(config = cfg, token = token, commitMessage = message)
        return if (result.success) {
            ToolExecutionResult.Success(result.message)
        } else {
            ToolExecutionResult.Error(result.message)
        }
    }
}
