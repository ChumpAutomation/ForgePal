package com.chumpautomation.forgepal.theforge.orchestrator

import com.chumpautomation.forgepal.theforge.CompilerDiagnostic
import com.chumpautomation.forgepal.theforge.CompilerErrorDiagnostic
import com.chumpautomation.forgepal.theforge.ForgeContract
import com.chumpautomation.forgepal.theforge.data.ForgeWorkspaceStorage
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

data class StaticAuditReport(
    val diagnostics: List<CompilerDiagnostic>,
    val requiresFullGradleEscalation: Boolean,
    val escalationReasons: List<String>,
)

object StaticProjectAuditor {
    private val GRADLE_ONLY_MARKERS = listOf(
        "ksp(" to "Uses KSP annotation processing (not supported in on-device :compiler).",
        "kapt(" to "Uses kapt annotation processing (requires full Gradle).",
        "androidx.room" to "Uses Room database compiler (requires KSP/Gradle).",
        "dagger.hilt" to "Uses Hilt dependency injection (requires annotation processing/Gradle).",
        "hilt-android" to "Uses Hilt dependency injection (requires full Gradle).",
        "externalNativeBuild" to "Uses native CMake/NDK build (requires desktop/BYO Gradle sandbox).",
        "cmake" to "Uses CMake native build (requires full Gradle).",
        "ndk {" to "Uses Android NDK build configuration (requires full Gradle).",
    )

    private val PERMISSION_RULES = listOf(
        Triple(Regex("""\b(HttpURLConnection|OkHttpClient|URLConnection|Retrofit)\b"""), "android.permission.INTERNET", "Network API used without INTERNET permission in AndroidManifest.xml."),
        Triple(Regex("""\b(CameraManager|CameraX|ProcessCameraProvider|camera2)\b"""), "android.permission.CAMERA", "Camera API used without CAMERA permission in AndroidManifest.xml."),
        Triple(Regex("""\b(AudioRecord|MediaRecorder|SpeechRecognizer)\b"""), "android.permission.RECORD_AUDIO", "Audio recording API used without RECORD_AUDIO permission in AndroidManifest.xml."),
        Triple(Regex("""\b(NotificationManagerCompat\.notify|POST_NOTIFICATIONS)\b"""), "android.permission.POST_NOTIFICATIONS", "Notification posting detected without POST_NOTIFICATIONS permission."),
    )

    private val PACKAGE_REGEX = Regex("""^\s*package\s+([A-Za-z0-9_.]+)""", RegexOption.MULTILINE)

    fun audit(
        storage: ForgeWorkspaceStorage,
        workspaceId: String,
        contract: ForgeContract,
    ): StaticAuditReport {
        val diagnostics = mutableListOf<CompilerDiagnostic>()
        val escalationReasons = mutableListOf<String>()

        val allSourceText = StringBuilder()
        var manifestContent: String? = null

        for (fileSpec in contract.files) {
            val relPath = ForgeContract.normalizeRelativePath(fileSpec.path)
            val content = storage.readProjectFile(workspaceId, relPath) ?: continue

            if (relPath.endsWith(".xml", ignoreCase = true)) {
                validateXmlSafe(relPath, content)?.let { diagnostics += it }
                if (relPath.endsWith("AndroidManifest.xml", ignoreCase = true)) {
                    manifestContent = content
                }
            }

            if (relPath.endsWith(".kt", ignoreCase = true) || relPath.endsWith(".java", ignoreCase = true)) {
                allSourceText.appendLine(content)
                checkPackageAlignment(relPath, content)?.let { diagnostics += it }
            }

            if (relPath.endsWith("build.gradle.kts", ignoreCase = true) ||
                relPath.endsWith("build.gradle", ignoreCase = true) ||
                relPath.endsWith(".kt", ignoreCase = true)
            ) {
                for ((marker, reason) in GRADLE_ONLY_MARKERS) {
                    if (content.contains(marker, ignoreCase = true) && reason !in escalationReasons) {
                        escalationReasons += reason
                        diagnostics += CompilerErrorDiagnostic(
                            filePath = relPath,
                            line = findLineNumber(content, marker),
                            severity = "ESCALATION_RECOMMENDED",
                            message = "ESCALATION_RECOMMENDED: $reason",
                            rawLine = marker,
                        )
                    }
                }
            }
        }

        val combinedSource = allSourceText.toString()
        if (manifestContent != null) {
            if (!manifestContent.contains("android.intent.category.LAUNCHER")) {
                diagnostics += CompilerErrorDiagnostic(
                    filePath = "app/src/main/AndroidManifest.xml",
                    line = 1,
                    severity = "error",
                    message = "AndroidManifest.xml is missing a LAUNCHER activity intent-filter.",
                    rawLine = "missing LAUNCHER",
                )
            }
            for ((regex, permission, message) in PERMISSION_RULES) {
                if (regex.containsMatchIn(combinedSource) && !manifestContent.contains(permission)) {
                    diagnostics += CompilerErrorDiagnostic(
                        filePath = "app/src/main/AndroidManifest.xml",
                        line = 1,
                        severity = "warning",
                        message = message,
                        rawLine = permission,
                    )
                }
            }
        } else {
            diagnostics += CompilerErrorDiagnostic(
                filePath = "app/src/main/AndroidManifest.xml",
                line = 1,
                severity = "error",
                message = "Missing app/src/main/AndroidManifest.xml in workspace.",
                rawLine = "missing manifest",
            )
        }

        return StaticAuditReport(
            diagnostics = diagnostics,
            requiresFullGradleEscalation = escalationReasons.isNotEmpty(),
            escalationReasons = escalationReasons,
        )
    }

    private fun validateXmlSafe(relPath: String, content: String): CompilerDiagnostic? {
        return try {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                setFeature("http://xml.org/sax/features/external-general-entities", false)
                setFeature("http://xml.org/sax/features/external-parameter-entities", false)
                isXIncludeAware = false
                isExpandEntityReferences = false
            }
            val builder = factory.newDocumentBuilder()
            builder.parse(InputSource(StringReader(content)))
            null
        } catch (e: Exception) {
            CompilerErrorDiagnostic(
                filePath = relPath,
                line = 1,
                severity = "error",
                message = "Invalid or unsafe XML: ${e.message ?: e.javaClass.simpleName}",
                rawLine = e.message.orEmpty(),
            )
        }
    }

    private fun checkPackageAlignment(relPath: String, content: String): CompilerDiagnostic? {
        val pkgMatch = PACKAGE_REGEX.find(content) ?: return null
        val declaredPkg = pkgMatch.groupValues[1]
        val expectedSuffix = declaredPkg.replace('.', '/')
        val parentDir = relPath.substringBeforeLast('/', missingDelimiterValue = "")
        if (parentDir.isNotEmpty() &&
            (parentDir.contains("src/main/java/") || parentDir.contains("src/main/kotlin/")) &&
            !parentDir.endsWith(expectedSuffix)
        ) {
            return CompilerErrorDiagnostic(
                filePath = relPath,
                line = findLineNumber(content, "package $declaredPkg"),
                severity = "warning",
                message = "Declared package '$declaredPkg' does not match directory '$parentDir'.",
                rawLine = pkgMatch.value.trim(),
            )
        }
        return null
    }

    private fun findLineNumber(content: String, needle: String): Int {
        val idx = content.indexOf(needle, ignoreCase = true)
        if (idx < 0) return 1
        return content.substring(0, idx).count { it == '\n' } + 1
    }
}
