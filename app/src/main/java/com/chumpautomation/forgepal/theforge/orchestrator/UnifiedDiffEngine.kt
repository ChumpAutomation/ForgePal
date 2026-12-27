package com.chumpautomation.forgepal.theforge.orchestrator

import com.chumpautomation.forgepal.theforge.ForgeContract
import com.chumpautomation.forgepal.theforge.ForgeWorkspacePaths
import com.chumpautomation.forgepal.theforge.data.ForgeWorkspaceStorage

data class DiffHunk(
    val oldStart: Int,
    val oldCount: Int,
    val newStart: Int,
    val newCount: Int,
    val lines: List<String>,
)

data class UnifiedFileDiff(
    val targetPath: String,
    val hunks: List<DiffHunk>,
    val rawDiff: String,
)

sealed interface DiffApplyResult {
    data class Applied(val updatedContent: String, val appliedHunks: Int) : DiffApplyResult
    data class ApplyFailed(val reason: String) : DiffApplyResult
    data class UnsafePath(val path: String) : DiffApplyResult
}

object UnifiedDiffEngine {
    private val HUNK_HEADER_REGEX = Regex("""^@@\s+-(\d+)(?:,(\d+))?\s+\+(\d+)(?:,(\d+))?\s+@@.*$""")

    fun parseDiffs(rawText: String): List<UnifiedFileDiff> {
        val cleaned = stripCodeFences(rawText)
        val lines = cleaned.lines()
        val diffs = mutableListOf<UnifiedFileDiff>()

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("--- ")) {
                val oldPath = normalizeDiffHeaderPath(line.removePrefix("--- ").trim())
                val plusLine = lines.getOrNull(i + 1)
                if (plusLine == null || !plusLine.startsWith("+++ ")) {
                    i++
                    continue
                }
                val newPath = normalizeDiffHeaderPath(plusLine.removePrefix("+++ ").trim())
                val targetPath = if (newPath == "/dev/null" || newPath.isBlank()) oldPath else newPath
                val rawBuffer = mutableListOf(line, plusLine)
                val hunks = mutableListOf<DiffHunk>()
                i += 2

                while (i < lines.size) {
                    val cur = lines[i]
                    if (cur.startsWith("--- ") && lines.getOrNull(i + 1)?.startsWith("+++ ") == true) {
                        break
                    }
                    if (cur.startsWith("diff --git ")) {
                        break
                    }
                    val header = HUNK_HEADER_REGEX.matchEntire(cur)
                    if (header != null) {
                        val oldStart = header.groupValues[1].toInt()
                        val oldCount = header.groupValues[2].toIntOrNull() ?: 1
                        val newStart = header.groupValues[3].toInt()
                        val newCount = header.groupValues[4].toIntOrNull() ?: 1
                        rawBuffer += cur
                        i++
                        val hunkLines = mutableListOf<String>()
                        while (i < lines.size) {
                            val hLine = lines[i]
                            if (hLine.startsWith("@@") ||
                                (hLine.startsWith("--- ") && lines.getOrNull(i + 1)?.startsWith("+++ ") == true) ||
                                hLine.startsWith("diff --git ")
                            ) {
                                break
                            }
                            if (hLine.startsWith(" ") || hLine.startsWith("+") || hLine.startsWith("-")) {
                                hunkLines += hLine
                                rawBuffer += hLine
                            } else if (hLine.startsWith("\\ No newline")) {
                                rawBuffer += hLine
                            } else if (hLine.isEmpty()) {
                                // Treat empty trailing separator conservatively: only include if inside hunk
                                val remainingOld = hunkLines.count { it.startsWith(" ") || it.startsWith("-") }
                                val remainingNew = hunkLines.count { it.startsWith(" ") || it.startsWith("+") }
                                if (remainingOld < oldCount || remainingNew < newCount) {
                                    hunkLines += " "
                                    rawBuffer += hLine
                                } else {
                                    break
                                }
                            } else {
                                break
                            }
                            i++
                        }
                        hunks += DiffHunk(
                            oldStart = oldStart,
                            oldCount = oldCount,
                            newStart = newStart,
                            newCount = newCount,
                            lines = hunkLines,
                        )
                    } else {
                        i++
                    }
                }

                if (hunks.isNotEmpty() && targetPath.isNotBlank()) {
                    diffs += UnifiedFileDiff(
                        targetPath = targetPath,
                        hunks = hunks,
                        rawDiff = rawBuffer.joinToString("\n"),
                    )
                }
            } else {
                i++
            }
        }
        return diffs
    }

    fun applyDiff(
        originalContent: String,
        diff: UnifiedFileDiff,
        maxFuzzLines: Int = 3,
    ): DiffApplyResult {
        if (!ForgeContract.isSafeRelativePath(diff.targetPath)) {
            return DiffApplyResult.UnsafePath(diff.targetPath)
        }
        if (diff.hunks.isEmpty()) {
            return DiffApplyResult.ApplyFailed("Unified diff contains no hunks.")
        }

        val hadTrailingNewline = originalContent.endsWith("\n")
        val working = if (originalContent.isEmpty()) {
            mutableListOf()
        } else {
            val split = originalContent.replace("\r\n", "\n").split("\n").toMutableList()
            if (hadTrailingNewline && split.isNotEmpty() && split.last().isEmpty()) {
                split.removeAt(split.lastIndex)
            }
            split
        }

        var lineDelta = 0
        var appliedCount = 0

        for (hunk in diff.hunks) {
            val expectedOld = hunk.lines
                .filter { it.startsWith(" ") || it.startsWith("-") }
                .map { it.substring(1) }
            val replacementNew = hunk.lines
                .filter { it.startsWith(" ") || it.startsWith("+") }
                .map { it.substring(1) }

            val baseIndex = if (hunk.oldStart == 0) 0 else (hunk.oldStart - 1 + lineDelta)
            val matchIndex = findMatchIndex(working, expectedOld, baseIndex, maxFuzzLines)
                ?: return DiffApplyResult.ApplyFailed(
                    "Context mismatch for hunk @@ -${hunk.oldStart},${hunk.oldCount} +${hunk.newStart},${hunk.newCount} @@ in ${diff.targetPath}",
                )

            repeat(expectedOld.size) {
                working.removeAt(matchIndex)
            }
            working.addAll(matchIndex, replacementNew)
            lineDelta += replacementNew.size - expectedOld.size
            appliedCount++
        }

        val rebuilt = buildString {
            append(working.joinToString("\n"))
            if (hadTrailingNewline && working.isNotEmpty()) {
                append("\n")
            }
        }
        return DiffApplyResult.Applied(updatedContent = rebuilt, appliedHunks = appliedCount)
    }

    fun applyToWorkspace(
        storage: ForgeWorkspaceStorage,
        workspaceId: String,
        diff: UnifiedFileDiff,
        maxFuzzLines: Int = 3,
    ): DiffApplyResult {
        if (!ForgeContract.isSafeRelativePath(diff.targetPath)) {
            return DiffApplyResult.UnsafePath(diff.targetPath)
        }
        val normalized = ForgeContract.normalizeRelativePath(diff.targetPath)
        val treeDir = storage.getTreeDirectory(workspaceId)
        val workspaceDir = treeDir.parentFile ?: return DiffApplyResult.UnsafePath(diff.targetPath)
        if (ForgeWorkspacePaths.resolveTreeFile(workspaceDir, normalized) == null) {
            return DiffApplyResult.UnsafePath(diff.targetPath)
        }

        val original = storage.readProjectFile(workspaceId, normalized).orEmpty()
        val result = applyDiff(original, diff, maxFuzzLines = maxFuzzLines)
        if (result is DiffApplyResult.Applied) {
            storage.writeProjectFile(workspaceId, normalized, result.updatedContent)
        }
        return result
    }

    private fun findMatchIndex(
        lines: List<String>,
        expected: List<String>,
        preferredIndex: Int,
        maxFuzz: Int,
    ): Int? {
        if (expected.isEmpty()) {
            return preferredIndex.coerceIn(0, lines.size)
        }
        val offsets = buildList {
            add(0)
            for (d in 1..maxFuzz.coerceAtLeast(0)) {
                add(-d)
                add(d)
            }
        }
        for (offset in offsets) {
            val idx = preferredIndex + offset
            if (idx < 0 || idx + expected.size > lines.size) continue
            var matches = true
            for (k in expected.indices) {
                if (lines[idx + k] != expected[k]) {
                    matches = false
                    break
                }
            }
            if (matches) return idx
        }
        return null
    }

    private fun normalizeDiffHeaderPath(raw: String): String {
        var cleaned = raw.substringBefore('\t').trim().replace('\\', '/')
        if (cleaned.startsWith("a/") || cleaned.startsWith("b/")) {
            cleaned = cleaned.substring(2)
        }
        return cleaned.removePrefix("./")
    }

    private fun stripCodeFences(rawText: String): String {
        val lines = rawText.trim().lines()
        if (lines.size >= 2 && lines.first().trimStart().startsWith("```")) {
            val endIdx = if (lines.last().trim() == "```") lines.lastIndex else lines.size
            if (endIdx > 1) {
                return lines.subList(1, endIdx).joinToString("\n")
            }
        }
        return rawText
    }
}
