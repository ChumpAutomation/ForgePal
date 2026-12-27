package com.chumpautomation.forgepal.theforge.orchestrator

import com.chumpautomation.forgepal.theforge.CompilerDiagnostic
import com.chumpautomation.forgepal.theforge.CompilerErrorDiagnostic
import com.chumpautomation.forgepal.theforge.ForgeContract
import com.chumpautomation.forgepal.theforge.stableId
import java.io.File

object CompilerDiagnosticParser {
    private val KOTLINC_URI_REGEX = Regex(
        """^([ew]):\s+(?:file://)?([^\s:]+?):(\d+)(?::(\d+))?\s+(.+)$""",
    )
    private val KOTLINC_COLON_REGEX = Regex(
        """^([^\s:][^:]*?\.(?:kt|kts|java)):(\d+)(?::(\d+))?:\s*(error|warning|info):\s*(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val AAPT2_REGEX = Regex(
        """^([^\s:][^:]*?\.xml):(\d+)(?::(\d+))?:\s*(error|warning):\s*(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val ECJ_HEADER_REGEX = Regex(
        """^\d+\.\s+(ERROR|WARNING)\s+in\s+(.+?)\s+\(at line (\d+)\)\s*$""",
        RegexOption.IGNORE_CASE,
    )
    private val D8_REGEX = Regex(
        """^(ERROR|WARNING):\s*(D8:.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val GRADLE_FAILURE_REGEX = Regex(
        """^FAILURE:\s+(.+)$""",
    )

    fun parse(
        rawLog: String,
        workspaceTreeRoot: File? = null,
    ): List<CompilerDiagnostic> {
        val lines = rawLog.lines()
        val seenIds = linkedSetOf<String>()
        val results = mutableListOf<CompilerDiagnostic>()

        fun emit(diag: CompilerDiagnostic) {
            if (seenIds.add(diag.stableId())) {
                results += diag
            }
        }

        var i = 0
        while (i < lines.size) {
            val rawLine = lines[i]
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) {
                i++
                continue
            }

            // ECJ multi-line block:
            // 1. ERROR in /path/R.java (at line 12)
            //    code line
            //    ^
            // Message
            ECJ_HEADER_REGEX.matchEntire(trimmed)?.let { match ->
                val severity = if (match.groupValues[1].equals("WARNING", ignoreCase = true)) "warning" else "error"
                val filePath = normalizeFilePath(match.groupValues[2], workspaceTreeRoot)
                val lineNo = match.groupValues[3].toIntOrNull()
                var msg = "Java compilation $severity"
                var j = i + 1
                var consumed = false
                while (j < lines.size && j <= i + 6) {
                    val candidate = lines[j].trim()
                    if (candidate.isEmpty() || ECJ_HEADER_REGEX.matches(candidate)) break
                    if (candidate.startsWith("^") || candidate.contains("^^^")) {
                        val nextMsg = lines.getOrNull(j + 1)?.trim()
                        if (!nextMsg.isNullOrEmpty() && !ECJ_HEADER_REGEX.matches(nextMsg)) {
                            msg = nextMsg
                            i = j + 1
                            consumed = true
                            break
                        }
                    }
                    j++
                }
                emit(
                    CompilerErrorDiagnostic(
                        filePath = filePath,
                        line = lineNo,
                        column = null,
                        severity = severity,
                        message = msg,
                        rawLine = trimmed,
                    ),
                )
                if (!consumed) i++
                else i++
                continue
            }

            KOTLINC_URI_REGEX.matchEntire(trimmed)?.let { match ->
                val severity = if (match.groupValues[1] == "w") "warning" else "error"
                val filePath = normalizeFilePath(match.groupValues[2], workspaceTreeRoot)
                emit(
                    CompilerErrorDiagnostic(
                        filePath = filePath,
                        line = match.groupValues[3].toIntOrNull(),
                        column = match.groupValues[4].toIntOrNull(),
                        severity = severity,
                        message = match.groupValues[5].trim(),
                        rawLine = trimmed,
                    ),
                )
                i++
                continue
            }

            KOTLINC_COLON_REGEX.matchEntire(trimmed)?.let { match ->
                emit(
                    CompilerErrorDiagnostic(
                        filePath = normalizeFilePath(match.groupValues[1], workspaceTreeRoot),
                        line = match.groupValues[2].toIntOrNull(),
                        column = match.groupValues[3].toIntOrNull(),
                        severity = match.groupValues[4].lowercase(),
                        message = match.groupValues[5].trim(),
                        rawLine = trimmed,
                    ),
                )
                i++
                continue
            }

            AAPT2_REGEX.matchEntire(trimmed)?.let { match ->
                emit(
                    CompilerErrorDiagnostic(
                        filePath = normalizeFilePath(match.groupValues[1], workspaceTreeRoot),
                        line = match.groupValues[2].toIntOrNull(),
                        column = match.groupValues[3].toIntOrNull(),
                        severity = match.groupValues[4].lowercase(),
                        message = match.groupValues[5].trim(),
                        rawLine = trimmed,
                    ),
                )
                i++
                continue
            }

            D8_REGEX.matchEntire(trimmed)?.let { match ->
                emit(
                    CompilerErrorDiagnostic(
                        filePath = "build/dex",
                        line = null,
                        column = null,
                        severity = if (match.groupValues[1].equals("WARNING", ignoreCase = true)) "warning" else "error",
                        message = match.groupValues[2].trim(),
                        rawLine = trimmed,
                    ),
                )
                i++
                continue
            }

            GRADLE_FAILURE_REGEX.matchEntire(trimmed)?.let { match ->
                emit(
                    CompilerErrorDiagnostic(
                        filePath = "build.gradle.kts",
                        line = null,
                        column = null,
                        severity = "error",
                        message = match.groupValues[1].trim(),
                        rawLine = trimmed,
                    ),
                )
                i++
                continue
            }

            i++
        }

        return results
    }

    fun normalizeFilePath(rawPath: String, workspaceTreeRoot: File?): String {
        var cleaned = rawPath.trim().removePrefix("file://").replace('\\', '/')
        if (workspaceTreeRoot != null) {
            val rootPrefix = workspaceTreeRoot.path.replace('\\', '/').trimEnd('/') + "/"
            if (cleaned.startsWith(rootPrefix)) {
                cleaned = cleaned.removePrefix(rootPrefix)
            }
            val canonicalPrefix = runCatching {
                workspaceTreeRoot.canonicalPath.replace('\\', '/').trimEnd('/') + "/"
            }.getOrNull()
            if (canonicalPrefix != null && cleaned.startsWith(canonicalPrefix)) {
                cleaned = cleaned.removePrefix(canonicalPrefix)
            }
        }
        val markerIdx = cleaned.indexOf("/app/src/")
        if (markerIdx >= 0) {
            cleaned = cleaned.substring(markerIdx + 1)
        }
        return ForgeContract.normalizeRelativePath(cleaned)
    }
}
